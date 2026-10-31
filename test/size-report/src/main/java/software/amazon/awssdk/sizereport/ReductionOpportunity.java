/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 * You may not use this file except in compliance with the License.
 * A copy of the License is located at
 *
 *  http://aws.amazon.com/apache2.0
 *
 * or in the "license" file accompanying this file. This file is distributed
 * on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

package software.amazon.awssdk.sizereport;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import software.amazon.awssdk.annotations.SdkInternalApi;

/**
 * A further size-reduction opportunity found during the prototype (Requirement 36.5), measured on a feature build
 * service JAR.
 *
 * <p>Each opportunity selects the code it would remove: whole classes, or members of classes. Whole classes are
 * measured exactly: their class-file bytes and the bytes their entries take in the JAR (compressed data plus local
 * and central headers). Members are carved out with {@link MemberCarver}; their compressed bytes are estimated as the
 * carved class-file bytes times the compression ratio of the class's own JAR entry. The opportunities select
 * disjoint code, so their estimates can be added. An {@linkplain Status#APPLIED applied} opportunity selects only
 * the code its lever removes, so it finds nothing in a feature build that applies it everywhere; what it still finds
 * is code the lever leaves in place (a fallback the generator keeps for some shapes), which the report shows as the
 * row's remainder. A {@linkplain Status#NOT_APPLIED measured, not applied} one was implemented and measured, and then
 * decided against; it still measures the code it selects, with the reason in its description.
 */
@SdkInternalApi
enum ReductionOpportunity {
    GENERIC_COLLECTION_SERDE(
        "Generic list and map serde instead of a `<Prefix>SharedSerde$<Shape>Serde` class per collection shape (a list "
        + "or map serde parameterized by its member Schema and element reader/writer). Measured, not applied: both a "
        + "generic serde for every collection and a hybrid that kept per-shape classes for collections of structures "
        + "were slower on list-heavy cases (awsQuery `PutMetricDataRequest_L` +43% to +52%), because one shared "
        + "element loop per value kind gets a worse JIT profile than one generated loop per shape (FU-1, racecar E2.3)",
        SizeCategory.OTHER, Estimate.FULL, Status.NOT_APPLIED) {
        @Override
        boolean selectsClass(ClassAttributor.Location location, ClassNode node) {
            return location.nested() && location.outer().equals(location.prefix() + "SharedSerde");
        }
    },
    RUNTIME_SCHEMA_INDEX(
        "Build the `<Prefix>SchemaIndex` map at first use by walking the operation and error Schemas, instead of one "
        + "generated `put` per shape",
        SizeCategory.SCHEMAS, Estimate.FULL) {
        @Override
        boolean selectsClass(ClassAttributor.Location location, ClassNode node) {
            return location.outer().equals(location.prefix() + "SchemaIndex");
        }
    },
    INNER_DESERIALIZER_IN_BUILDER(
        "Let `BuilderImpl` implement `StructMemberConsumer` itself instead of a nested `InnerDeserializer` class per "
        + "structure (the class overhead goes; the `accept` methods, bridge included, move into the builder)",
        SizeCategory.GENERATED_MODEL_CLASS, Estimate.FULL, Status.APPLIED) {
        @Override
        boolean selectsClass(ClassAttributor.Location location, ClassNode node) {
            return "model".equals(location.sub()) && node.name.endsWith("$BuilderImpl$InnerDeserializer");
        }

        @Override
        Set<String> keptMethods(ClassNode node) {
            Set<String> accept = new LinkedHashSet<>();
            for (MethodNode method : node.methods) {
                if ("accept".equals(method.name)) {
                    accept.add(method.name + method.desc);
                }
            }
            return accept;
        }
    },
    NO_SHAPE_BUILDER_BRIDGES(
        "Declare `BuilderImpl.deserialize` and `deserializeMember` with the `ShapeBuilder<T>` return type, so javac "
        + "emits no covariant bridge methods for them",
        SizeCategory.GENERATED_MODEL_CLASS, Estimate.FULL, Status.APPLIED) {
        @Override
        boolean selectsMethod(ClassNode node, MethodNode method) {
            return isBridge(method) && ("deserialize".equals(method.name) || "deserializeMember".equals(method.name));
        }
    },
    PACKAGE_PRIVATE_MEMBER_SCHEMAS(
        "Make the member Schema constants (`M<index>`) package-private, so the nested builder reads them without "
        + "synthetic `access$NNN()` accessors (Java 8 has no nestmates)",
        SizeCategory.GENERATED_MODEL_CLASS, Estimate.FULL, Status.APPLIED) {
        @Override
        boolean selectsMethod(ClassNode node, MethodNode method) {
            return (method.access & Opcodes.ACC_SYNTHETIC) != 0 && (method.access & Opcodes.ACC_STATIC) != 0
                   && method.name.startsWith("access$") && SCHEMA_GETTER.equals(method.desc);
        }
    },
    INHERITED_SDK_FIELDS(
        "Derive `sdkFields()` and `sdkFieldNameToField()` from `sdkSchema()` in one inherited default instead of an "
        + "override in every builder. Model classes keep one-line `public final` overrides that delegate to the same "
        + "default, because removing a public method from a released class is a japicmp `METHOD_REMOVED` break",
        SizeCategory.GENERATED_MODEL_CLASS, Estimate.FULL, Status.APPLIED) {
        @Override
        boolean selectsMethod(ClassNode node, MethodNode method) {
            return isSchemaShape(node) && node.name.endsWith("$BuilderImpl") && !isBridge(method)
                   && (SDK_FIELDS.equals(method.name + method.desc)
                       || SDK_FIELD_NAME_TO_FIELD.equals(method.name + method.desc));
        }
    },
    GENERIC_EQUALS_HASHCODE(
        "Schema-driven `hashCode` and `equalsBySdkFields` through `SchemaEquality` instead of per-member generated "
        + "methods (the default; `generatedEqualsAndHashCode` in `customization.config` opts a service out; slower "
        + "than generated code). `equals` stays generated, since Java has no interface default for it",
        SizeCategory.GENERATED_MODEL_CLASS, Estimate.FULL, Status.APPLIED) {
        @Override
        boolean selectsMethod(ClassNode node, MethodNode method) {
            String key = method.name + method.desc;
            return node.interfaces.contains(SERIALIZABLE_STRUCT) && !isBridge(method)
                   && ("hashCode()I".equals(key) || "equalsBySdkFields(Ljava/lang/Object;)Z".equals(key))
                   && !invokes(method, SCHEMA_EQUALITY);
        }
    },
    ENUM_HELPER(
        "Build the enum `VALUE_MAP` through the shared `SdkEnums.valueMap` and let `knownValues` delegate to "
        + "`SdkEnums.knownValues`. `fromValue` and `VALUE_MAP` stay in each enum: a lookup keyed by the enum class "
        + "(`ClassValue`) was measured and made `fromValue` 2x slower, so it is not applied",
        SizeCategory.GENERATED_MODEL_CLASS, Estimate.FULL, Status.APPLIED) {
        @Override
        boolean selectsMethod(ClassNode node, MethodNode method) {
            return isEnum(node) && (method.access & Opcodes.ACC_STATIC) != 0
                   && "knownValues".equals(method.name) && "()Ljava/util/Set;".equals(method.desc)
                   && !invokes(method, SDK_ENUMS);
        }
    },
    SCHEMA_COPIER(
        "Replace the generated `*Copier` classes of collection shapes with a schema-driven copier",
        SizeCategory.OTHER, Estimate.FULL) {
        @Override
        boolean selectsClass(ClassAttributor.Location location, ClassNode node) {
            return "model".equals(location.sub()) && location.outer().endsWith("Copier");
        }
    },
    GENERIC_PAGINATOR(
        "Generic schema-driven page fetcher (`SchemaPageFetcher`) for `@paginated` operations instead of a nested "
        + "`*ResponseFetcher` class in every `*Iterable`/`*Publisher`. A paginator keeps the generated fetcher when a "
        + "token path is nested, a token is an enum, the input and output token counts differ, or the operation has "
        + "the `LastPageHasPreviousToken` customization",
        SizeCategory.CLIENT, Estimate.FULL, Status.APPLIED) {
        @Override
        boolean selectsClass(ClassAttributor.Location location, ClassNode node) {
            return "paginators".equals(location.sub()) && location.nested();
        }
    },
    /**
     * Measured from the attribution (classes in the marshaller category and exception-mapping carves); see
     * {@link #measureAll}.
     */
    LEGACY_PATH_REMAINDER(
        "Move the operations still on the legacy path to the schema path: the marshallers, unmarshallers and "
        + "exception-mapping code the feature build keeps",
        SizeCategory.MARSHALLER, Estimate.FULL);

    static final String SERIALIZABLE_STRUCT = "software/amazon/awssdk/schema/SerializableStruct";
    static final String SHAPE_BUILDER = "software/amazon/awssdk/schema/ShapeBuilder";
    static final String SCHEMA_EQUALITY = "software/amazon/awssdk/core/schema/SchemaEquality";
    static final String SDK_ENUMS = "software/amazon/awssdk/core/util/SdkEnums";
    private static final String SCHEMA_GETTER = "()Lsoftware/amazon/awssdk/schema/Schema;";
    private static final String SDK_FIELDS = "sdkFields()Ljava/util/List;";
    private static final String SDK_FIELD_NAME_TO_FIELD = "sdkFieldNameToField()Ljava/util/Map;";

    private final String description;
    private final SizeCategory category;
    private final Estimate estimate;
    private final Status status;

    ReductionOpportunity(String description, SizeCategory category, Estimate estimate) {
        this(description, category, estimate, Status.OPEN);
    }

    ReductionOpportunity(String description, SizeCategory category, Estimate estimate, Status status) {
        this.description = description;
        this.category = category;
        this.estimate = estimate;
        this.status = status;
    }

    String description() {
        return description;
    }

    /**
     * The Requirement 36.2 category whose bytes the opportunity removes.
     */
    SizeCategory category() {
        return category;
    }

    Estimate estimate() {
        return estimate;
    }

    /**
     * Whether the opportunity is open, applied (size lever 1 applies row 3; the round-2 size levers apply rows 4 to 8
     * and 10) or measured and not applied (row 1, size lever 2).
     */
    Status status() {
        return status;
    }

    /**
     * Whether the feature build applies the opportunity: its effect is part of the measured JAR sizes, and any code it
     * still selects is the lever's remainder.
     */
    boolean applied() {
        return status == Status.APPLIED;
    }

    /**
     * Whether the opportunity removes this whole class (the default: no).
     */
    boolean selectsClass(ClassAttributor.Location location, ClassNode node) {
        return false;
    }

    /**
     * For a selected class, the methods that would move elsewhere instead of going away; their bytes are not counted.
     */
    Set<String> keptMethods(ClassNode node) {
        return Collections.emptySet();
    }

    /**
     * Whether the opportunity removes this method of a class it does not select whole (the default: no).
     */
    boolean selectsMethod(ClassNode node, MethodNode method) {
        return false;
    }

    /**
     * Whether the opportunity removes this static field and its {@code <clinit>} segment (the default: no).
     */
    boolean selectsStaticField(ClassNode node, FieldNode field) {
        return false;
    }

    /**
     * Measure every opportunity on one feature build service JAR, in declaration order. A class that an opportunity
     * removes whole is not measured again for member opportunities, and member opportunities apply only to the
     * {@code model} package, so the measurements do not overlap.
     */
    static Map<ReductionOpportunity, Measurement> measureAll(JarContents jar, ServiceSizes sizes) {
        Map<ReductionOpportunity, Measurement> result = new EnumMap<>(ReductionOpportunity.class);
        for (ReductionOpportunity opportunity : values()) {
            result.put(opportunity, new Measurement());
        }
        ClassAttributor attributor = ClassAttributor.forClasses(jar.classes().keySet());
        for (ClassAttribution attribution : sizes.classes()) {
            String className = attribution.className();
            byte[] classBytes = jar.classes().get(className);
            JarContents.EntrySize entry = jar.classEntrySize(className);
            if (attribution.category() == SizeCategory.MARSHALLER) {
                result.get(LEGACY_PATH_REMAINDER).addClass(classBytes.length, entry.total());
                continue;
            }
            for (ClassAttribution.Carve carve : attribution.carves()) {
                if (carve.category() == SizeCategory.EXCEPTION_MAPPING) {
                    result.get(LEGACY_PATH_REMAINDER).addMembers(carve.bytes(), classBytes.length, entry.data());
                }
            }
            ClassAttributor.Location location = attributor.locate(className);
            if (location == null) {
                continue;
            }
            ClassNode node = MemberCarver.read(classBytes);
            ReductionOpportunity whole = null;
            for (ReductionOpportunity opportunity : values()) {
                if (opportunity.selectsClass(location, node)) {
                    whole = opportunity;
                    break;
                }
            }
            if (whole != null) {
                whole.measureClass(classBytes, entry, node, result.get(whole));
            } else if ("model".equals(location.sub())) {
                for (ReductionOpportunity opportunity : values()) {
                    opportunity.measureMembers(classBytes, entry, node, result.get(opportunity));
                }
            }
        }
        return result;
    }

    private void measureClass(byte[] classBytes, JarContents.EntrySize entry, ClassNode node,
                              Measurement measurement) {
        Set<String> kept = keptMethods(node);
        long keptBytes = 0;
        if (!kept.isEmpty()) {
            ClassAttribution.Carve carve = MemberCarver.carve(classBytes, category, kept, Collections.emptySet(),
                                                              Collections.emptySet());
            keptBytes = carve == null ? 0 : carve.bytes();
        }
        measurement.addClass(classBytes.length - keptBytes,
                             entry.total() - scale(keptBytes, classBytes.length, entry.data()));
    }

    private void measureMembers(byte[] classBytes, JarContents.EntrySize entry, ClassNode node,
                                Measurement measurement) {
        Set<String> methods = new LinkedHashSet<>();
        for (MethodNode method : node.methods) {
            if (selectsMethod(node, method)) {
                methods.add(method.name + method.desc);
            }
        }
        Set<String> fields = new LinkedHashSet<>();
        for (FieldNode field : node.fields) {
            if (MemberCarver.isStatic(field) && selectsStaticField(node, field)) {
                fields.add(field.name);
            }
        }
        if (methods.isEmpty() && fields.isEmpty()) {
            return;
        }
        ClassAttribution.Carve carve = MemberCarver.carve(classBytes, category, methods, fields,
                                                          Collections.emptySet());
        if (carve != null) {
            measurement.addMembers(carve.bytes(), classBytes.length, entry.data());
        }
    }

    private static long scale(long bytes, long classBytes, long entryData) {
        return classBytes == 0 ? 0 : Math.round((double) bytes * entryData / classBytes);
    }

    private static boolean isBridge(MethodNode method) {
        return (method.access & Opcodes.ACC_BRIDGE) != 0;
    }

    /**
     * Whether the method's code calls a method of {@code owner}.
     */
    private static boolean invokes(MethodNode method, String owner) {
        for (AbstractInsnNode instruction : method.instructions) {
            if (instruction instanceof MethodInsnNode && owner.equals(((MethodInsnNode) instruction).owner)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isEnum(ClassNode node) {
        return "java/lang/Enum".equals(node.superName);
    }

    private static boolean isSchemaShape(ClassNode node) {
        return node.interfaces.contains(SERIALIZABLE_STRUCT) || node.interfaces.contains(SHAPE_BUILDER);
    }

    /**
     * Whether an opportunity is still possible.
     */
    enum Status {
        /** Not applied yet: the row measures the code it would remove, and counts in the sums. */
        OPEN,
        /**
         * Implemented, measured and decided against (the reason is in the description): the row still measures the code
         * it selects, but is left out of the sums.
         */
        NOT_APPLIED,
        /**
         * Applied: the effect is part of the measured JAR sizes. Code the row still selects is what the lever leaves in
         * place; the report shows it as the row's remainder and leaves it out of the sums.
         */
        APPLIED
    }

    /**
     * How the estimate in compressed JAR bytes follows from the measured bytes.
     */
    enum Estimate {
        /** The selected code goes away: the estimate is minus the measured compressed bytes. */
        FULL(100, 100);

        private final int lowPercent;
        private final int highPercent;

        Estimate(int lowPercent, int highPercent) {
            this.lowPercent = lowPercent;
            this.highPercent = highPercent;
        }

        /**
         * The smallest estimated reduction, in compressed JAR bytes (a positive number).
         */
        long low(Measurement measurement) {
            return measurement.jarBytes() * lowPercent / 100;
        }

        /**
         * The largest estimated reduction, in compressed JAR bytes (a positive number).
         */
        long high(Measurement measurement) {
            return measurement.jarBytes() * highPercent / 100;
        }
    }

    /**
     * The code one opportunity selects in one service JAR.
     */
    static final class Measurement {
        private int classes;
        private long classBytes;
        private long jarBytes;

        void addClass(long removedClassBytes, long removedJarBytes) {
            classes++;
            classBytes += removedClassBytes;
            jarBytes += removedJarBytes;
        }

        void addMembers(long carvedBytes, long classFileBytes, long entryData) {
            classes++;
            classBytes += carvedBytes;
            jarBytes += scale(carvedBytes, classFileBytes, entryData);
        }

        /**
         * The number of classes the opportunity removes or changes.
         */
        int classes() {
            return classes;
        }

        /**
         * The uncompressed class-file bytes of the selected code.
         */
        long classBytes() {
            return classBytes;
        }

        /**
         * The compressed JAR bytes of the selected code: exact for whole classes, estimated for members.
         */
        long jarBytes() {
            return jarBytes;
        }
    }
}
