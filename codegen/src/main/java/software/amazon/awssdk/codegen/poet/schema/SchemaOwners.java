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

package software.amazon.awssdk.codegen.poet.schema;

import com.squareup.javapoet.ClassName;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.ToIntFunction;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.codegen.poet.schema.SchemaFieldOrder.SchemaField;
import software.amazon.awssdk.codegen.schema.SchemaCodegenException;
import software.amazon.awssdk.utils.Logger;
import software.amazon.smithy.model.loader.Prelude;
import software.amazon.smithy.model.shapes.MemberShape;
import software.amazon.smithy.model.shapes.Shape;
import software.amazon.smithy.model.shapes.ShapeId;
import software.amazon.smithy.model.shapes.ShapeType;
import software.amazon.smithy.model.traits.EnumTrait;

/**
 * Gives each schema field one owner class under {@link SchemaLayout#SHAPE_LOCAL} (design 2.4), in field order, so every
 * target has its owner before its referrers:
 * <ol>
 *     <li>a field in a recursive component goes to an SCC holder, {@code <Svc>SchemaHolders.Scc<n>}, one per
 *     component;</li>
 *     <li>a structure or union whose model class owns its partition field goes to its model class, as {@code SCHEMA};</li>
 *     <li>with {@code schemaClassRefs=eager}, an enum with an enum class goes to its enum class, as {@code SCHEMA}; with
 *     {@code lazy}, to rule 6;</li>
 *     <li>a structure or union without a class goes to a single holder, {@code <Svc>SchemaHolders.H<n>};</li>
 *     <li>a list or map with an anchor goes to the anchor's owner when that owner is a model class or a holder, hosted
 *     there; when it is an enum class, the container gets its own single holder;</li>
 *     <li>everything else goes to a leaf partition, {@code <Svc>Schemas}, {@code <Svc>Schemas1}, …, cut by
 *     {@link SchemaFieldOrder} over the leaf fields only;</li>
 *     <li>if rule 2, 3 or 5 would push the owner's estimated {@code <clinit>} over {@link #budget}, the field gets its
 *     own single holder instead.</li>
 * </ol>
 *
 * <p>A container's anchor is the first of its candidate targets (the list member, or the map value and then the map
 * key, each followed through nested containers to its non-container shapes) whose owner is not a leaf partition.
 *
 * <p>{@link #complete} checks that the owner graph has no cycle (so class initializers never wait on each other), that
 * leaf fields reference only leaf fields and {@code PreludeSchemas}, and that no hosted field takes the name of a static
 * field the model class already declares.
 */
@SdkInternalApi
final class SchemaOwners {
    /**
     * Static-initializer bytes of one enum constant: {@code InstanceType}'s 26,603-byte {@code <clinit>} for 1,406
     * constants, by {@code javap}.
     */
    static final int ENUM_CONSTANT_BYTES = 19;

    /**
     * Static-initializer bytes assumed for any other static field a class already declares.
     */
    static final int STATIC_FIELD_BYTES = 40;

    /**
     * The other static fields of a generated enum class: {@code VALUE_MAP} and {@code $VALUES}.
     */
    private static final int ENUM_OTHER_STATICS = 2;

    private static final Logger log = Logger.loggerFor(SchemaOwners.class);
    private static final ShapeId UNIT = ShapeId.from("smithy.api#Unit");

    private final SchemaSerdeModel serde;
    private final boolean enumsInEnumClasses;
    private final ClassName holdersClass;
    private final ToIntFunction<SchemaField> estimate;
    private final int budget;

    private final Map<ShapeId, SchemaField> fields = new HashMap<>();
    private final Map<SchemaField, Owner> owners = new IdentityHashMap<>();
    private final Map<ClassName, Owner> classOwners = new HashMap<>();
    private final Map<Integer, Owner> sccHolders = new HashMap<>();
    private final List<Owner> holders = new ArrayList<>();
    private final List<SchemaField> leafFields = new ArrayList<>();
    private final List<Owner> leafPartitions = new ArrayList<>();
    private int singleHolders;
    private int moves;

    /**
     * @param serde the model classes, which own their structures' schemas
     * @param classRefs {@link SchemaClassRefs#EAGER} (H) puts enums in their enum classes, {@link SchemaClassRefs#LAZY}
     *     (HL) in leaf partitions
     * @param holdersClass {@code <Svc>SchemaHolders}
     * @param estimate the static-initializer bytecode of a field, as for partitions
     * @param budget the static-initializer budget of a class that hosts fields
     */
    SchemaOwners(SchemaSerdeModel serde, SchemaClassRefs classRefs, ClassName holdersClass,
                 ToIntFunction<SchemaField> estimate, int budget) {
        if (classRefs == SchemaClassRefs.SWITCH) {
            throw new IllegalArgumentException("schemaClassRefs=switch has no shape-local layout");
        }
        this.serde = serde;
        this.enumsInEnumClasses = classRefs == SchemaClassRefs.EAGER;
        this.holdersClass = holdersClass;
        this.estimate = estimate;
        this.budget = budget;
    }

    /**
     * Assigns every field an owner, by the rules of the class description, and returns the leaf fields, which
     * {@link SchemaFieldOrder} partitions.
     *
     * @param ordered every field, in initialization order
     * @return the leaf fields, in initialization order
     */
    List<SchemaField> assign(List<SchemaField> ordered) {
        for (SchemaField field : ordered) {
            fields.put(field.shape().getId(), field);
        }
        for (SchemaField field : ordered) {
            assign(field);
        }
        if (moves > 0) {
            int count = moves;
            log.info(() -> count + " schema(s) moved to their own holder because their owner was over budget");
        }
        return Collections.unmodifiableList(leafFields);
    }

    private void assign(SchemaField field) {
        Shape shape = field.shape();
        ShapeId id = shape.getId();
        if (field.isRecursive()) {
            Owner holder = sccHolders.get(field.unit());
            if (holder == null) {
                holder = new Owner(Kind.SCC_HOLDER, holdersClass.nestedClass("Scc" + sccHolders.size()), 0);
                sccHolders.put(field.unit(), holder);
                holders.add(holder);
            }
            holder.add(field, estimate.applyAsInt(field));
            owners.put(field, holder);
            return;
        }
        switch (shape.getType()) {
            case STRUCTURE:
            case UNION:
                ClassName modelClass = serde.builderClass(id);
                if (modelClass == null) {
                    ownHolder(field);
                } else {
                    host(classOwner(Kind.MODEL_CLASS, modelClass, id), field, true);
                }
                return;
            case LIST:
            case SET:
            case MAP:
                Owner anchor = anchorOwner(shape);
                if (anchor == null) {
                    leaf(field);
                } else if (anchor.kind == Kind.ENUM_CLASS) {
                    // Enum classes host only their own SCHEMA.
                    ownHolder(field);
                } else {
                    host(anchor, field, false);
                }
                return;
            default:
                ClassName enumClass = isEnum(shape) ? serde.enumClass(id) : null;
                if (enumClass != null && enumsInEnumClasses) {
                    host(classOwner(Kind.ENUM_CLASS, enumClass, id), field, true);
                } else {
                    leaf(field);
                }
        }
    }

    private Owner classOwner(Kind kind, ClassName className, ShapeId shapeId) {
        Owner owner = classOwners.get(className);
        if (owner == null) {
            long existing;
            Set<String> statics = new HashSet<>();
            if (kind == Kind.MODEL_CLASS) {
                List<String> names = serde.modelClassStaticFields(shapeId);
                statics.addAll(names);
                // SCHEMA is the field being added, and serialVersionUID is a constant without initializer code.
                existing = (long) STATIC_FIELD_BYTES * (names.size() - 2);
            } else {
                statics.add("SCHEMA");
                existing = (long) ENUM_CONSTANT_BYTES * enumConstants(fields.get(shapeId).shape())
                           + (long) STATIC_FIELD_BYTES * ENUM_OTHER_STATICS;
            }
            owner = new Owner(kind, className, existing);
            owner.staticNames.addAll(statics);
            classOwners.put(className, owner);
        }
        return owner;
    }

    /**
     * Hosts a field in a model class, enum class or holder (rules 2, 3 and 5), or in its own single holder if that
     * would push the owner over budget (rule 7).
     */
    private void host(Owner owner, SchemaField field, boolean self) {
        int size = estimate.applyAsInt(field);
        if (owner.size + size > budget) {
            Owner holder = ownHolder(field);
            moves++;
            long over = owner.size + size - budget;
            log.info(() -> "Schema of " + field.shape().getId() + " moved to " + holder + ": " + over
                           + " bytes over budget");
            return;
        }
        owner.add(field, size);
        if (self) {
            owner.selfField = field;
        }
        owners.put(field, owner);
    }

    private Owner ownHolder(SchemaField field) {
        Owner holder = new Owner(Kind.SINGLE_HOLDER, holdersClass.nestedClass("H" + singleHolders++), 0);
        holders.add(holder);
        holder.add(field, estimate.applyAsInt(field));
        owners.put(field, holder);
        return holder;
    }

    private void leaf(SchemaField field) {
        leafFields.add(field);
        owners.put(field, Owner.LEAF);
    }

    /**
     * The owner of the first candidate target of a container that is not owned by a leaf partition, or null.
     */
    private Owner anchorOwner(Shape container) {
        List<ShapeId> candidates = new ArrayList<>();
        addCandidates(container, candidates);
        for (ShapeId candidate : candidates) {
            SchemaField target = fields.get(candidate);
            if (target == null) {
                // A prelude shape: PreludeSchemas, like a leaf.
                continue;
            }
            Owner owner = owners.get(target);
            if (owner == null) {
                throw new IllegalStateException("Shape " + candidate + " has no owner before its container "
                                                + container.getId());
            }
            if (owner.kind != Kind.LEAF_PARTITION) {
                return owner;
            }
        }
        return null;
    }

    private void addCandidates(Shape container, List<ShapeId> candidates) {
        List<ShapeId> targets = new ArrayList<>();
        if (container.getType() == ShapeType.MAP) {
            targets.add(member(container, "value").getTarget());
            targets.add(member(container, "key").getTarget());
        } else {
            targets.add(member(container, "member").getTarget());
        }
        for (ShapeId target : targets) {
            SchemaField field = fields.get(target);
            if (field != null && isContainer(field.shape())) {
                addCandidates(field.shape(), candidates);
            } else {
                candidates.add(target);
            }
        }
    }

    private static MemberShape member(Shape container, String name) {
        return container.getMember(name).orElseThrow(
            () -> new IllegalStateException("Container " + container.getId() + " has no " + name + " member"));
    }

    /**
     * Gives the leaf fields their partitions' owners, then checks the owner graph, the leaf fields and the hosted field
     * names.
     *
     * @param order the field order, with the leaf fields partitioned
     * @param partitionClass the class name of a leaf partition
     * @throws SchemaCodegenException if the owner graph has a cycle, a leaf field references a non-leaf field, or a
     *     hosted field takes the name of a static field of its model class
     */
    void complete(SchemaFieldOrder order, IntFunction<ClassName> partitionClass) {
        for (int i = 0; i < order.partitions().size(); i++) {
            Owner partition = new Owner(Kind.LEAF_PARTITION, partitionClass.apply(i), 0);
            for (SchemaField field : order.partitions().get(i)) {
                partition.add(field, 0);
                owners.put(field, partition);
            }
            leafPartitions.add(partition);
        }
        checkLeafPurity();
        checkHostedNames();
        Map<Owner, Set<Owner>> graph = new LinkedHashMap<>();
        for (SchemaField field : order.fields()) {
            Owner from = owner(field);
            Set<Owner> targets = graph.computeIfAbsent(from, o -> new LinkedHashSet<>());
            for (SchemaField target : targets(field)) {
                if (owner(target) != from) {
                    targets.add(owner(target));
                }
            }
        }
        checkAcyclic(graph, Owner::toString);
    }

    /**
     * @param field a schema field
     * @return its owner
     */
    Owner owner(SchemaField field) {
        Owner owner = owners.get(field);
        if (owner == null || owner == Owner.LEAF) {
            throw new IllegalStateException("Field " + field + " has no owner");
        }
        return owner;
    }

    /**
     * @return the SCC and single holders, in the order they were created
     */
    List<Owner> holders() {
        return Collections.unmodifiableList(holders);
    }

    /**
     * @param className a model or enum class
     * @return the owner that class is, or null if it hosts no schema
     */
    Owner classOwner(ClassName className) {
        return classOwners.get(className);
    }

    /**
     * @return the number of fields that rule 7 moved to their own holder
     */
    int moves() {
        return moves;
    }

    private List<SchemaField> targets(SchemaField field) {
        List<SchemaField> result = new ArrayList<>();
        for (MemberShape member : SchemaFieldOrder.edges(field.shape())) {
            ShapeId target = member.getTarget();
            if (!UNIT.equals(target) && !Prelude.isPreludeShape(target)) {
                result.add(fields.get(target));
            }
        }
        return result;
    }

    private void checkLeafPurity() {
        for (Owner partition : leafPartitions) {
            for (SchemaField field : partition.fields) {
                for (SchemaField target : targets(field)) {
                    if (owner(target).kind != Kind.LEAF_PARTITION) {
                        throw new SchemaCodegenException("Leaf schema field " + field.fieldName() + " ("
                                                         + field.shape().getId() + ") references the non-leaf field "
                                                         + target.fieldName() + " (" + target.shape().getId()
                                                         + ") of " + owner(target));
                    }
                }
            }
        }
    }

    private void checkHostedNames() {
        for (Owner owner : classOwners.values()) {
            for (SchemaField field : owner.fields) {
                if (field != owner.selfField && owner.staticNames.contains(field.fieldName())) {
                    throw new SchemaCodegenException("The schema of " + field.shape().getId() + " cannot be hosted in "
                                                     + owner.className + " as " + field.fieldName()
                                                     + ": the class already declares a static field of that name");
                }
            }
        }
    }

    /**
     * Throws if a directed graph has a cycle, naming it.
     *
     * @param graph each node's successors
     * @param name a node's name
     * @throws SchemaCodegenException {@code Schema owner cycle: A -> B -> A}
     */
    static <T> void checkAcyclic(Map<T, ? extends Collection<T>> graph, Function<T, String> name) {
        Map<T, Boolean> state = new HashMap<>();
        for (T node : graph.keySet()) {
            if (!state.containsKey(node)) {
                visit(node, graph, state, new ArrayList<>(), name);
            }
        }
    }

    private static <T> void visit(T node, Map<T, ? extends Collection<T>> graph, Map<T, Boolean> state, List<T> path,
                                  Function<T, String> name) {
        state.put(node, Boolean.FALSE);
        path.add(node);
        Collection<T> successors = graph.get(node);
        if (successors != null) {
            for (T next : successors) {
                Boolean done = state.get(next);
                if (done == null) {
                    visit(next, graph, state, path, name);
                } else if (!done) {
                    StringBuilder cycle = new StringBuilder();
                    for (T member : path.subList(path.indexOf(next), path.size())) {
                        cycle.append(name.apply(member)).append(" -> ");
                    }
                    throw new SchemaCodegenException("Schema owner cycle: " + cycle + name.apply(next));
                }
            }
        }
        path.remove(path.size() - 1);
        state.put(node, Boolean.TRUE);
    }

    private static boolean isContainer(Shape shape) {
        return shape.getType() == ShapeType.LIST || shape.getType() == ShapeType.SET
               || shape.getType() == ShapeType.MAP;
    }

    /**
     * @return whether the shape's schema is a string enum schema, the only kind that names an enum class
     */
    static boolean isEnum(Shape shape) {
        return shape.getType() == ShapeType.ENUM
               || shape.getType() == ShapeType.STRING && shape.hasTrait(EnumTrait.class);
    }

    private static int enumConstants(Shape shape) {
        if (shape.getType() == ShapeType.ENUM) {
            return shape.members().size();
        }
        return shape.getTrait(EnumTrait.class).map(t -> t.getEnumDefinitionValues().size()).orElse(0);
    }

    /**
     * The kinds of owner.
     */
    enum Kind {
        MODEL_CLASS,
        ENUM_CLASS,
        SCC_HOLDER,
        SINGLE_HOLDER,
        LEAF_PARTITION
    }

    /**
     * A class that holds schema fields.
     */
    static final class Owner {
        /** Marks a leaf field until its partition is known. */
        private static final Owner LEAF = new Owner(Kind.LEAF_PARTITION, null, 0);

        private final Kind kind;
        private final ClassName className;
        private final List<SchemaField> fields = new ArrayList<>();
        private final Set<String> staticNames = new HashSet<>();
        private long size;
        private SchemaField selfField;

        private Owner(Kind kind, ClassName className, long size) {
            this.kind = kind;
            this.className = className;
            this.size = size;
        }

        private void add(SchemaField field, int fieldSize) {
            fields.add(field);
            size += fieldSize;
        }

        Kind kind() {
            return kind;
        }

        ClassName className() {
            return className;
        }

        /**
         * @return the fields, in initialization order
         */
        List<SchemaField> fields() {
            return Collections.unmodifiableList(fields);
        }

        /**
         * @return the model or enum class's own shape, whose field is the class's {@code SCHEMA}, or null
         */
        SchemaField selfField() {
            return selfField;
        }

        /**
         * @return the estimated static-initializer bytes, with the class's existing static fields
         */
        long estimatedSize() {
            return size;
        }

        @Override
        public String toString() {
            return className == null ? "leaf partition" : String.join(".", className.simpleNames());
        }
    }
}
