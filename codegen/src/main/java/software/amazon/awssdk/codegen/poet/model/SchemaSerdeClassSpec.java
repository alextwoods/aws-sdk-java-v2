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

package software.amazon.awssdk.codegen.poet.model;

import static javax.lang.model.element.Modifier.FINAL;
import static javax.lang.model.element.Modifier.PUBLIC;
import static javax.lang.model.element.Modifier.STATIC;

import com.squareup.javapoet.AnnotationSpec;
import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.CodeBlock;
import com.squareup.javapoet.FieldSpec;
import com.squareup.javapoet.MethodSpec;
import com.squareup.javapoet.ParameterizedTypeName;
import com.squareup.javapoet.TypeName;
import com.squareup.javapoet.TypeVariableName;
import com.squareup.javapoet.WildcardTypeName;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.model.intermediate.MemberModel;
import software.amazon.awssdk.codegen.model.intermediate.ShapeModel;
import software.amazon.awssdk.codegen.model.intermediate.ShapeType;
import software.amazon.awssdk.codegen.poet.schema.SchemaSerdeModel;
import software.amazon.awssdk.codegen.poet.schema.SchemaSerdeModel.Entry;
import software.amazon.awssdk.codegen.poet.schema.SchemaSerdeModel.MemberBinding;
import software.amazon.awssdk.codegen.poet.schema.SharedSerdeSpec;
import software.amazon.awssdk.codegen.poet.schema.ValueKind;
import software.amazon.awssdk.codegen.schema.SchemaRuntimeType;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.core.util.SdkAutoConstructList;
import software.amazon.awssdk.core.util.SdkAutoConstructMap;
import software.amazon.smithy.model.Model;
import software.amazon.smithy.model.neighbor.Walker;
import software.amazon.smithy.model.shapes.Shape;

/**
 * The schema serde members of a generated model class and its builder: the {@code SCHEMA} and
 * member schema constants, {@code sdkSchema()}, {@code serializeMembers}, {@code getMemberValue},
 * {@code newShapeBuilder()} and {@code toString()}, and on the builder {@code sdkSchema()}, {@code deserialize},
 * {@code deserializeMember}, {@code setMemberValue} and {@code StructMemberConsumer.accept}. {@code sdkFields()} and
 * {@code sdkFieldNameToField()} of the builder are inherited from {@code SdkPojo}, except on a request with greedy URI
 * labels and on an event ({@link #builderOverridesSdkFields()}). The model class always keeps its {@code public final}
 * overrides,
 * because they are public API: removing them is binary compatible, but japicmp reports each one as
 * {@code METHOD_REMOVED}.
 *
 * <p>Members are handled in member index order with {@code switch} statements on {@code Schema.memberIndex()}. The
 * builder is its own {@code StructMemberConsumer}: {@code deserialize} calls {@code readStruct(SCHEMA, this, this)}, so
 * no class per structure is generated for it. That {@code accept} method is not public API: every schema serde builder
 * is the package-private {@code BuilderImpl}, except an event's, which is protected so that the event's
 * {@code Default*} subclasses (in the event stream's subpackage) extend it, as they extend the event class.
 * Builder fields are package-private so that the class constructor reads them without synthetic accessors;
 * {@code accept} assigns deserialized values, including the unmodifiable collections of {@code <Svc>SharedSerde},
 * directly to the fields, except for unions, whose fluent setters track the set member, and for the message of an
 * exception.
 */
final class SchemaSerdeClassSpec {
    static final String SCHEMA_FIELD = "SCHEMA";
    private static final String GREEDY_SDK_FIELDS = SchemaSerdeModel.GREEDY_SDK_FIELDS;

    private static final ClassName STRUCT_MEMBER_CONSUMER =
        SchemaRuntimeType.SHAPE_DESERIALIZER.nestedClass("StructMemberConsumer");
    private static final String SERIALIZER = "serializer";
    private static final String DESERIALIZER = "deserializer";
    private static final String MEMBER = "member";
    private static final String STATE = "state";

    private final Entry entry;
    private final SchemaSerdeModel serde;
    private final SharedSerdeSpec sharedSerde;
    private final TypeProvider typeProvider;
    private final ShapeModel shape;
    private final ClassName className;
    private final ClassName builderImpl;
    private final Model smithy;

    /**
     * Whether {@code hashCode} and {@code equalsBySdkFields} may delegate to {@code SchemaEquality} instead of comparing
     * every member in generated code (size-report row 7). On unless the service's {@code customization.config} sets
     * {@code generatedEqualsAndHashCode}. The schema-driven methods are smaller and slower.
     */
    private final boolean genericEquality;

    SchemaSerdeClassSpec(IntermediateModel model, SchemaSerdeModel serde, Entry entry) {
        this.entry = entry;
        this.smithy = model.smithyModel();
        this.genericEquality = !model.getCustomizationConfig().isGeneratedEqualsAndHashCode();
        this.serde = serde;
        this.sharedSerde = new SharedSerdeSpec(serde, model);
        this.typeProvider = new TypeProvider(model);
        this.shape = entry.shape();
        this.className = entry.className();
        this.builderImpl = className.nestedClass("BuilderImpl");
    }

    /**
     * @return the generated class's schema serde description if it has one, else null
     */
    static SchemaSerdeClassSpec forShape(IntermediateModel model, SchemaSerdeModel serde, ShapeModel shape) {
        if (serde == null || !serde.isEnabled()) {
            return null;
        }
        Entry entry = serde.entry(shape.getShapeName());
        return entry == null ? null : new SchemaSerdeClassSpec(model, serde, entry);
    }

    TypeName serializableStruct() {
        return SchemaRuntimeType.SERIALIZABLE_STRUCT;
    }

    TypeName shapeBuilder() {
        return ParameterizedTypeName.get(SchemaRuntimeType.SHAPE_BUILDER, className);
    }

    /**
     * The {@code SCHEMA} constant, the schema fields the class hosts under the shape-local schema layout, and the member
     * schema constants. The member constants (and {@code GREEDY_SDK_FIELDS}) are package-private, so that the builder
     * reads them without synthetic {@code access$NNN} accessors. Member constants are named by member index
     * ({@code M<index>}); their Javadoc names the member.
     */
    List<FieldSpec> staticFields() {
        List<FieldSpec> fields = new ArrayList<>();
        fields.add(FieldSpec.builder(SchemaRuntimeType.SCHEMA, SCHEMA_FIELD, PUBLIC, STATIC, FINAL)
                            .addJavadoc("The schema of this shape.\n")
                            .initializer(schemaInitializer())
                            .build());
        fields.addAll(serde.hostedFields(className));
        for (MemberBinding member : entry.members()) {
            fields.add(FieldSpec.builder(SchemaRuntimeType.SCHEMA, member.constantName(), STATIC, FINAL)
                                .addJavadoc("Member {@code $L}.\n", member.memberName())
                                .initializer("$N.member($S)", SCHEMA_FIELD, member.memberName())
                                .build());
        }
        List<String> greedyLabels = greedyLabels();
        if (!greedyLabels.isEmpty()) {
            CodeBlock names = greedyLabels.stream().map(n -> CodeBlock.of("$S", n)).collect(CodeBlock.joining(", "));
            fields.add(FieldSpec.builder(SchemaRuntimeType.SDK_FIELDS_FROM_SCHEMA, GREEDY_SDK_FIELDS, STATIC, FINAL)
                                .addJavadoc("The request {@code sdkFields()} settings, with the members bound to a "
                                            + "greedy URI label.\n")
                                .initializer("$T.settingsFor($T.class).toBuilder().greedyLabels($T.asList($L)).build()",
                                             SchemaRuntimeType.SDK_FIELDS_FROM_SCHEMA, className, Arrays.class, names)
                                .build());
        }
        return fields;
    }

    /**
     * See {@link SchemaSerdeModel#greedyLabels}.
     */
    private List<String> greedyLabels() {
        return serde.greedyLabels(entry);
    }

    /**
     * The partition field of the class's Root_Schema; for a class of a shared shape a copy of the structure's schema
     * with the class's builder; for another class that holds its own schema a member-less structure schema with the
     * {@code unitType} trait: {@code smithy.api#Unit} for the {@code Unit} class, else the class name in the service
     * namespace.
     */
    private CodeBlock schemaInitializer() {
        if (!entry.hasOwnSchema()) {
            return serde.schemaReference(entry);
        }
        if (entry.isSharedShape()) {
            return serde.sharedShapeSchemaInitializer(entry);
        }
        String namespace = entry.isUnit() ? entry.shapeId().getNamespace() : serde.serviceNamespace();
        String name = entry.isUnit() ? entry.shapeId().getName() : className.simpleName();
        return CodeBlock.builder()
                        .add("$T.structureBuilder($T.fromParts($S, $S), $T.INSTANCE)", SchemaRuntimeType.SCHEMA,
                             SchemaRuntimeType.SHAPE_ID, namespace, name, SchemaRuntimeType.UNIT_TYPE_TRAIT)
                        .add(".builderSupplier($T::newShapeBuilder).shapeClass($T.class).build()", className, className)
                        .build();
    }

    /**
     * The methods of the class: {@code sdkSchema}, {@code serializeMembers}, {@code getMemberValue} and
     * {@code newShapeBuilder}.
     */
    List<MethodSpec> classMethods() {
        List<MethodSpec> methods = new ArrayList<>();
        methods.add(sdkSchemaMethod());
        methods.add(serializeMembersMethod());
        methods.add(getMemberValueMethod());
        methods.add(MethodSpec.methodBuilder("newShapeBuilder")
                              .addModifiers(STATIC)
                              .returns(shapeBuilder())
                              .addStatement("return new $T()", builderImpl)
                              .build());
        return methods;
    }

    private MethodSpec sdkSchemaMethod() {
        return MethodSpec.methodBuilder("sdkSchema")
                         .addAnnotation(Override.class)
                         .addModifiers(PUBLIC)
                         .returns(SchemaRuntimeType.SCHEMA)
                         .addStatement("return $N", SCHEMA_FIELD)
                         .build();
    }

    private MethodSpec serializeMembersMethod() {
        MethodSpec.Builder method = MethodSpec.methodBuilder("serializeMembers")
                                              .addAnnotation(Override.class)
                                              .addModifiers(PUBLIC)
                                              .addParameter(SchemaRuntimeType.SHAPE_SERIALIZER, SERIALIZER);
        for (MemberBinding binding : entry.members()) {
            if (binding.isStreaming()) {
                // The client method takes the stream; the request pipeline binds it.
                continue;
            }
            CodeBlock schema = CodeBlock.of("$N", binding.constantName());
            MemberModel member = binding.member();
            if (member == null) {
                method.beginControlFlow("if (rawMessage() != null)")
                      .addStatement("$N.writeString($L, rawMessage())", SERIALIZER, schema)
                      .endControlFlow();
                continue;
            }
            ValueKind kind = ValueKind.of(member);
            CodeBlock value = CodeBlock.of("this.$N", member.getVariable().getVariableName());
            if (kind == ValueKind.LIST || kind == ValueKind.MAP) {
                method.beginControlFlow("if ($L != null && !($L instanceof $T))", value, value,
                                        kind == ValueKind.LIST ? SdkAutoConstructList.class : SdkAutoConstructMap.class);
            } else {
                method.beginControlFlow("if ($L != null)", value);
            }
            method.addStatement("$L", kind.write(SERIALIZER, schema, value, sharedSerde.writerOf(kind, member)))
                  .endControlFlow();
        }
        return method.build();
    }

    private MethodSpec getMemberValueMethod() {
        TypeVariableName t = TypeVariableName.get("T");
        MethodSpec.Builder method = MethodSpec.methodBuilder("getMemberValue")
                                              .addAnnotation(Override.class)
                                              .addAnnotation(unchecked())
                                              .addModifiers(PUBLIC)
                                              .addTypeVariable(t)
                                              .returns(t)
                                              .addParameter(SchemaRuntimeType.SCHEMA, MEMBER);
        if (entry.members().isEmpty()) {
            return method.addStatement("throw $T.notAMember($N, $N)", SchemaRuntimeType.SCHEMA_UTILS, SCHEMA_FIELD, MEMBER)
                         .build();
        }
        method.addStatement("$T.validateMemberOf($N, $N)", SchemaRuntimeType.SCHEMA_UTILS, SCHEMA_FIELD, MEMBER);
        method.beginControlFlow("switch ($N.memberIndex())", MEMBER);
        for (MemberBinding binding : entry.members()) {
            CodeBlock value = binding.isStreaming()
                              ? CodeBlock.of("null")
                              : binding.member() == null
                              ? CodeBlock.of("rawMessage()")
                              : CodeBlock.of("this.$N", binding.member().getVariable().getVariableName());
            method.addCode("case $L:\n", binding.index())
                  .addStatement("$>return ($T) $L$<", t, value);
        }
        method.addCode("default:\n")
              .addStatement("$>throw $T.notAMember($N, $N)$<", SchemaRuntimeType.SCHEMA_UTILS, SCHEMA_FIELD, MEMBER)
              .endControlFlow();
        return method.build();
    }

    /**
     * Whether the builder overrides {@code sdkFields()} and {@code sdkFieldNameToField()}. The builder of a request with
     * greedy URI labels does, because its settings differ from the package's, and so does the builder of an event,
     * because the builders of the event's {@code Default*} subclasses extend it from a subpackage without
     * {@code SdkFieldsSettings}. Every other builder (the package-private {@code BuilderImpl}, not public API) inherits
     * {@code SdkPojo}'s defaults, which derive the fields with the settings of the model package's
     * {@code SdkFieldsSettings} and the class's role.
     */
    boolean builderOverridesSdkFields() {
        return !greedyLabels().isEmpty() || shape.isEvent();
    }

    /**
     * {@code sdkFields()} of the class or its builder, derived from the schema: with {@code GREEDY_SDK_FIELDS} for a
     * request with greedy URI labels, with the settings of the event class for an event (whose {@code Default*}
     * subclasses inherit the method from another package), else as {@code SdkPojo}'s default derives it.
     */
    MethodSpec sdkFieldsMethod() {
        ParameterizedTypeName sdkField = ParameterizedTypeName.get(ClassName.get(SdkField.class),
                                                                   WildcardTypeName.subtypeOf(Object.class));
        return MethodSpec.methodBuilder("sdkFields")
                         .addModifiers(PUBLIC)
                         .addAnnotation(Override.class)
                         .returns(ParameterizedTypeName.get(ClassName.get(List.class), sdkField))
                         .addCode(sdkFieldsBody("fields", "inheritedFields"))
                         .build();
    }

    /**
     * {@code sdkFieldNameToField()} of the class or its builder, derived from the schema as {@link #sdkFieldsMethod()}.
     */
    MethodSpec sdkFieldNameToFieldMethod() {
        ParameterizedTypeName sdkField = ParameterizedTypeName.get(ClassName.get(SdkField.class),
                                                                   WildcardTypeName.subtypeOf(Object.class));
        return MethodSpec.methodBuilder("sdkFieldNameToField")
                         .addModifiers(PUBLIC)
                         .addAnnotation(Override.class)
                         .returns(ParameterizedTypeName.get(ClassName.get(Map.class), ClassName.get(String.class),
                                                            sdkField))
                         .addCode(sdkFieldsBody("fieldsByName", "inheritedFieldsByName"))
                         .build();
    }

    private CodeBlock sdkFieldsBody(String settingsMethod, String inheritedMethod) {
        if (!greedyLabels().isEmpty()) {
            return CodeBlock.of("return $N.$N($N);\n", GREEDY_SDK_FIELDS, settingsMethod, SCHEMA_FIELD);
        }
        if (shape.isEvent()) {
            return CodeBlock.of("return $T.settingsFor($T.class).$N($N);\n", SchemaRuntimeType.SDK_FIELDS_FROM_SCHEMA,
                                className, settingsMethod, SCHEMA_FIELD);
        }
        return CodeBlock.of("return $T.$N(this);\n", SchemaRuntimeType.SDK_FIELDS_FROM_SCHEMA, inheritedMethod);
    }

    /**
     * Whether {@code hashCode} and {@code equalsBySdkFields} delegate to {@code SchemaEquality}: unless the
     * {@code generatedEqualsAndHashCode} customization is set, for a class other than an exception (which has no
     * generated {@code equals}) or an event, whose schema members are exactly its non-streaming members in the same
     * order, so that the schema walk compares and folds the same values in the same order as the generated methods.
     * Events keep the generated {@code instanceof} check: they are the only non-final model classes, and their
     * {@code Default*} subclasses must stay equal to an event built with the event class's own builder, which
     * {@code SchemaEquality}'s exact-class check would reject.
     */
    boolean usesGenericEquality() {
        if (!genericEquality || shape.getShapeType() == ShapeType.Exception || shape.isEvent()) {
            return false;
        }
        List<MemberModel> members = shape.getNonStreamingMembers();
        List<MemberBinding> bindings = entry.members();
        if (bindings.size() != members.size()) {
            return false;
        }
        for (int i = 0; i < bindings.size(); i++) {
            MemberBinding binding = bindings.get(i);
            if (binding.isStreaming() || binding.member() != members.get(i)) {
                return false;
            }
        }
        return true;
    }

    /**
     * {@code toString()} through {@code ToStringSerializer}, which writes the format of the previous generated
     * {@code toString} methods.
     */
    CodeBlock toStringBody() {
        return CodeBlock.of("return $T.serialize(this);\n", SchemaRuntimeType.TO_STRING_SERIALIZER);
    }

    /**
     * Whether {@code toString()} delegates to {@code ToStringSerializer}. Not for a class with a sensitive list or map
     * member: the previous generated {@code toString} wrote the redaction placeholder for such a member even when it
     * was never set, while {@code serializeMembers} does not write an unset collection, so the class keeps the
     * previous {@code toString} to keep its output identical. Nor for a class that reaches a {@code document}, directly
     * or through lists, maps and structures: the previous {@code toString} wrote a Legacy_Document number with its
     * {@code SdkNumber} string ({@code 1.50}), while {@code ToStringSerializer} writes the schema document's value
     * ({@code 1.5}).
     */
    boolean usesToStringSerializer() {
        if (entry.shapeId() != null && new Walker(smithy).walkShapes(smithy.expectShape(entry.shapeId()))
                                                            .stream().anyMatch(Shape::isDocumentShape)) {
            return false;
        }
        for (MemberModel member : shape.getNonStreamingMembers()) {
            if (member.isSensitive() && member.getAutoConstructClassIfExists().isPresent()) {
                return false;
            }
        }
        return true;
    }

    /**
     * The builder methods: {@code sdkSchema}, {@code deserialize}, {@code deserializeMember} and
     * {@code setMemberValue}. {@code deserialize} and {@code deserializeMember} return {@code ShapeBuilder<X>}, the
     * interface's own return type, so javac emits no covariant bridge methods for them.
     */
    List<MethodSpec> builderMethods() {
        List<MethodSpec> methods = new ArrayList<>();
        methods.add(sdkSchemaMethod());
        methods.add(MethodSpec.methodBuilder("deserialize")
                              .addAnnotation(Override.class)
                              .addModifiers(PUBLIC)
                              .returns(shapeBuilder())
                              .addParameter(SchemaRuntimeType.SHAPE_DESERIALIZER, DESERIALIZER)
                              .addStatement("$N.readStruct($N, this, this)", DESERIALIZER, SCHEMA_FIELD)
                              .addStatement("return this")
                              .build());
        methods.add(MethodSpec.methodBuilder("deserializeMember")
                              .addAnnotation(Override.class)
                              .addModifiers(PUBLIC)
                              .returns(shapeBuilder())
                              .addParameter(SchemaRuntimeType.SHAPE_DESERIALIZER, DESERIALIZER)
                              .addParameter(SchemaRuntimeType.SCHEMA, "schema")
                              .addStatement("$N.readStruct(schema.assertMemberTargetIs($N), this, this)", DESERIALIZER,
                                            SCHEMA_FIELD)
                              .addStatement("return this")
                              .build());
        methods.add(setMemberValueMethod());
        return methods;
    }

    private MethodSpec setMemberValueMethod() {
        MethodSpec.Builder method = MethodSpec.methodBuilder("setMemberValue")
                                              .addAnnotation(Override.class)
                                              .addModifiers(PUBLIC)
                                              .addParameter(SchemaRuntimeType.SCHEMA, MEMBER)
                                              .addParameter(Object.class, "value");
        if (entry.members().isEmpty()) {
            return method.addStatement("throw $T.notAMember($N, $N)", SchemaRuntimeType.SCHEMA_UTILS, SCHEMA_FIELD, MEMBER)
                         .build();
        }
        boolean unchecked = false;
        method.addStatement("$T.validateMemberOf($N, $N)", SchemaRuntimeType.SCHEMA_UTILS, SCHEMA_FIELD, MEMBER);
        method.beginControlFlow("switch ($N.memberIndex())", MEMBER);
        for (MemberBinding binding : entry.members()) {
            if (binding.isStreaming()) {
                // The class does not hold the stream: the member is checked and the value ignored.
                method.addCode("case $L:\n", binding.index())
                      .addStatement("$>break$<");
                continue;
            }
            MemberModel member = binding.member();
            String setter = member == null ? "message" : member.getFluentSetterMethodName();
            TypeName type = member == null ? ClassName.get(String.class) : typeProvider.parameterType(member);
            unchecked |= type instanceof ParameterizedTypeName;
            method.addCode("case $L:\n", binding.index())
                  .addStatement("$>$N(($T) value)", setter, type)
                  .addStatement("break$<");
        }
        method.addCode("default:\n")
              .addStatement("$>throw $T.notAMember($N, $N)$<", SchemaRuntimeType.SCHEMA_UTILS, SCHEMA_FIELD, MEMBER)
              .endControlFlow();
        if (unchecked) {
            method.addAnnotation(unchecked());
        }
        return method.build();
    }

    /**
     * The {@code StructMemberConsumer} interface the builder implements, so that it is the member consumer of its own
     * {@code readStruct} calls. Its state type is {@code Object}, the erasure of the interface's type variable, so
     * javac emits no bridge method for {@code accept}.
     */
    TypeName structMemberConsumer() {
        return ParameterizedTypeName.get(STRUCT_MEMBER_CONSUMER, ClassName.OBJECT);
    }

    /**
     * The builder's {@code StructMemberConsumer.accept}: sets the member a deserializer reads, selected by member index,
     * on this builder. The state is ignored: every {@code readStruct} call of the builder passes the builder itself.
     */
    MethodSpec builderAcceptMethod() {
        MethodSpec.Builder accept = MethodSpec.methodBuilder("accept")
                                              .addAnnotation(Override.class)
                                              .addModifiers(PUBLIC)
                                              .addParameter(Object.class, STATE)
                                              .addParameter(SchemaRuntimeType.SCHEMA, MEMBER)
                                              .addParameter(SchemaRuntimeType.SHAPE_DESERIALIZER, DESERIALIZER);
        if (!entry.members().isEmpty()) {
            accept.beginControlFlow("switch ($N.memberIndex())", MEMBER);
            for (MemberBinding binding : entry.members()) {
                accept.addCode("case $L:\n", binding.index())
                      .addStatement("$>$L", assignment(binding))
                      .addStatement("break$<");
            }
            accept.addCode("default:\n")
                  .addStatement("$>break$<")
                  .endControlFlow();
        }
        return accept.build();
    }

    private CodeBlock assignment(MemberBinding binding) {
        if (binding.isStreaming()) {
            // HTTP binding protocols never read a streaming payload into the builder; a codec that reads one is
            // consumed and discarded.
            return CodeBlock.of("$N.readBlob($N)", DESERIALIZER, MEMBER);
        }
        MemberModel member = binding.member();
        CodeBlock schema = CodeBlock.of("$N", MEMBER);
        if (member == null) {
            return CodeBlock.of("this.message($N.readString($L))", DESERIALIZER, schema);
        }
        ValueKind kind = ValueKind.of(member);
        CodeBlock value = kind.read(DESERIALIZER, schema,
                                    kind == ValueKind.STRUCTURE ? typeProvider.fieldType(member) : null,
                                    sharedSerde.readerOf(kind, member));
        if (shape.isUnion()) {
            return CodeBlock.of("this.$N($L)", member.getFluentSetterMethodName(), value);
        }
        return CodeBlock.of("this.$N = $L", member.getVariable().getVariableName(), value);
    }

    private static AnnotationSpec unchecked() {
        return AnnotationSpec.builder(SuppressWarnings.class).addMember("value", "$S", "unchecked").build();
    }
}
