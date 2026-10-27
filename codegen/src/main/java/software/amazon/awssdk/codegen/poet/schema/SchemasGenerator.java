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
import com.squareup.javapoet.CodeBlock;
import com.squareup.javapoet.FieldSpec;
import com.squareup.javapoet.MethodSpec;
import com.squareup.javapoet.TypeSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.lang.model.element.Modifier;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.codegen.poet.PoetUtils;
import software.amazon.awssdk.codegen.poet.schema.SchemaFieldOrder.SchemaField;
import software.amazon.awssdk.codegen.schema.SchemaCodegenException;
import software.amazon.awssdk.codegen.schema.SchemaRuntimeType;
import software.amazon.smithy.model.Model;
import software.amazon.smithy.model.loader.Prelude;
import software.amazon.smithy.model.shapes.MemberShape;
import software.amazon.smithy.model.shapes.ServiceShape;
import software.amazon.smithy.model.shapes.Shape;
import software.amazon.smithy.model.shapes.ShapeId;
import software.amazon.smithy.model.traits.EnumTrait;
import software.amazon.smithy.model.traits.EnumValueTrait;
import software.amazon.smithy.model.traits.UnitTypeTrait;

/**
 * Generates the {@code <Svc>Schemas}, {@code <Svc>Schemas1}, … partition classes: one package-private
 * {@code static final Schema} field per shape in the service closure, in the order and partitions of
 * {@link SchemaFieldOrder} (design A.17, Requirements 10.1, 10.4, 10.5, 10.6, 10.7, 10.9). Port of smithy-java
 * {@code SchemasGenerator}, rewritten on JavaPoet.
 *
 * <p>For example:
 * <pre>{@code
 * static final Schema GET_QUEUE_URL_REQUEST = Schema.structureBuilder(ShapeId.fromParts(NS, "GetQueueUrlRequest"))
 *     .putMember("QueueName", PreludeSchemas.STRING, RequiredTrait.INSTANCE)
 *     .putMember("QueueOwnerAWSAccountId", PreludeSchemas.STRING)
 *     .build();
 * }</pre>
 *
 * <p>Member traits are emitted on {@code putMember}, apart from the target's traits, which are on the target's schema
 * and merged at runtime. A structure or union whose generated class has schema serde members ({@link SchemaSerdeModel})
 * gets {@code .builderSupplier(X::newShapeBuilder).shapeClass(X.class)}: a method reference to a package-private static
 * method, which initializes neither the class nor a builder until a builder is requested. An enum with a generated enum
 * class passes the class to {@code createEnum}. A member that targets {@code smithy.api#Unit} (a union member) targets
 * {@code Unit.SCHEMA} of the generated {@code Unit} class when that class has schema serde members, else
 * {@code PreludeSchemas.UNIT}.
 */
@SdkInternalApi
public final class SchemasGenerator {
    private static final Map<String, String> PRELUDE_FIELDS = preludeFields();
    private static final ShapeId UNIT = ShapeId.from("smithy.api#Unit");

    private final ServiceShape service;
    private final SchemaTraits traits;
    private final String modelPackage;
    private final String classPrefix;
    private final SchemaFieldOrder order;
    private final SchemaSerdeModel serde;
    private final SchemaClassRefs classRefs;
    private final SchemaOwners owners;

    SchemasGenerator(Model model, ServiceShape service, Set<ShapeId> rootShapes, SchemaTraits traits,
                     String modelPackage, String serviceName, Set<String> reservedNames, int partitionBudget,
                     SchemaSerdeModel serde, SchemaLayout layout, SchemaClassRefs classRefs) {
        this.serde = serde;
        this.classRefs = classRefs;
        this.service = service;
        this.traits = traits;
        this.modelPackage = modelPackage;
        this.classPrefix = serviceName;
        if (layout == SchemaLayout.SHAPE_LOCAL) {
            this.owners = new SchemaOwners(serde, classRefs, holdersClass(), this::estimate,
                                           SchemaCodegen.DEFAULT_PARTITION_BUDGET);
            this.order = SchemaFieldOrder.create(model, service, rootShapes, reservedNames, this::estimate,
                                                 partitionBudget, owners::assign);
            owners.complete(order, this::partitionClass);
        } else {
            this.owners = null;
            this.order = SchemaFieldOrder.create(model, service, rootShapes, reservedNames, this::estimate,
                                                 partitionBudget);
        }
    }

    /**
     * @return the field order and partitions; under {@link SchemaLayout#SHAPE_LOCAL} the partitions are the leaf
     *     partitions
     */
    public SchemaFieldOrder order() {
        return order;
    }

    /**
     * @return whether the layout is {@link SchemaLayout#SHAPE_LOCAL}
     */
    boolean isShapeLocal() {
        return owners != null;
    }

    /**
     * @return the owners of the schema fields under {@link SchemaLayout#SHAPE_LOCAL}, else null
     */
    SchemaOwners owners() {
        return owners;
    }

    /**
     * @return {@code <Svc>SchemaHolders}, which nests the SCC and single holders under
     *     {@link SchemaLayout#SHAPE_LOCAL}
     */
    public ClassName holdersClass() {
        return ClassName.get(modelPackage, classPrefix + "SchemaHolders");
    }

    /**
     * @param partition a partition index
     * @return the partition's class name: {@code <Svc>Schemas} for the first, then {@code <Svc>Schemas1}, …
     */
    public ClassName partitionClass(int partition) {
        return ClassName.get(modelPackage, classPrefix + "Schemas" + (partition == 0 ? "" : String.valueOf(partition)));
    }

    /**
     * @param field a schema field
     * @return an expression that reads the field from another class
     */
    public CodeBlock fieldReference(SchemaField field) {
        return CodeBlock.of("$T.$L", ownerClass(field), ownerFieldName(field));
    }

    /**
     * @return the class that holds the field: its partition, or under {@link SchemaLayout#SHAPE_LOCAL} its owner
     */
    private ClassName ownerClass(SchemaField field) {
        return owners == null ? partitionClass(field.partition()) : owners.owner(field).className();
    }

    /**
     * @return the field's name in its class: {@code SCHEMA} for a model or enum class's own shape, else
     *     {@link SchemaField#fieldName()}
     */
    private String ownerFieldName(SchemaField field) {
        return owners != null && owners.owner(field).selfField() == field ? "SCHEMA" : field.fieldName();
    }

    /**
     * @param field a schema field
     * @param className the model or enum class that declares {@code SCHEMA} for the field's shape
     * @return the initializer of that {@code SCHEMA}: the full schema if the class owns the field
     *     ({@link SchemaLayout#SHAPE_LOCAL}), else a reference to the field
     */
    CodeBlock classSchema(SchemaField field, ClassName className) {
        if (owners != null && owners.owner(field).selfField() == field) {
            if (!owners.owner(field).className().equals(className)) {
                throw new IllegalStateException(field + " is owned by " + owners.owner(field) + ", not " + className);
            }
            return initializer(field, className, null, false);
        }
        return fieldReference(field);
    }

    /**
     * @param className a model class
     * @return the package-private schema fields it hosts besides {@code SCHEMA}, in initialization order; none outside
     *     {@link SchemaLayout#SHAPE_LOCAL}
     */
    List<FieldSpec> hostedFields(ClassName className) {
        SchemaOwners.Owner owner = owners == null ? null : owners.classOwner(className);
        if (owner == null) {
            return Collections.emptyList();
        }
        List<FieldSpec> result = new ArrayList<>();
        for (SchemaField field : owner.fields()) {
            if (field != owner.selfField()) {
                result.add(FieldSpec.builder(SchemaRuntimeType.SCHEMA, field.fieldName(), Modifier.STATIC,
                                             Modifier.FINAL)
                                    .initializer(initializer(field, className, null, false))
                                    .build());
            }
        }
        return result;
    }

    /**
     * @return {@code <Svc>SchemaHolders} with its SCC and single holder classes, or nothing if there are none (or the
     *     layout is not {@link SchemaLayout#SHAPE_LOCAL})
     */
    public Optional<TypeSpec> holdersSpec() {
        if (owners == null || owners.holders().isEmpty()) {
            return Optional.empty();
        }
        TypeSpec.Builder type = TypeSpec.classBuilder(holdersClass())
                                        .addAnnotation(PoetUtils.generatedAnnotation())
                                        .addAnnotation(SdkInternalApi.class)
                                        .addModifiers(Modifier.FINAL)
                                        .addJavadoc("Holders of the schemas of the $L service that no model or enum "
                                                    + "class owns: recursive components and single shapes.\n",
                                                    service.getId());
        type.addMethod(MethodSpec.constructorBuilder().addModifiers(Modifier.PRIVATE).build());
        for (SchemaOwners.Owner holder : owners.holders()) {
            TypeSpec.Builder nested = TypeSpec.classBuilder(holder.className())
                                              .addModifiers(Modifier.STATIC, Modifier.FINAL);
            addSchemaFields(nested, holder.className(), holder.fields(), null);
            type.addType(nested.build());
        }
        return Optional.of(type.build());
    }

    /**
     * @return the partition classes, in order
     */
    public List<TypeSpec> partitionSpecs() {
        List<TypeSpec> result = new ArrayList<>();
        List<List<SchemaField>> partitions = order.partitions();
        for (int i = 0; i < partitions.size(); i++) {
            result.add(partitionSpec(i, partitions.get(i), partitions.size()));
        }
        return result;
    }

    private TypeSpec partitionSpec(int index, List<SchemaField> fields, int count) {
        ClassName name = partitionClass(index);
        TypeSpec.Builder type = TypeSpec.classBuilder(name)
                                        .addAnnotation(PoetUtils.generatedAnnotation())
                                        .addAnnotation(SdkInternalApi.class)
                                        .addModifiers(Modifier.FINAL)
                                        .addJavadoc("Schemas of the shapes of the $L service$L.\n", service.getId(),
                                                    count == 1 ? "" : " (part " + (index + 1) + " of " + count + ")");
        addSchemaFields(type, name, fields, shapesFor(name, fields));
        return type.build();
    }

    /**
     * Adds the {@code NS} constant if needed, the builder and schema fields in order, a private constructor and the
     * {@code Shapes} classes of a partition or holder class.
     */
    private void addSchemaFields(TypeSpec.Builder type, ClassName name, List<SchemaField> fields,
                                 ShapesClassSpec shapes) {
        if (usesServiceNamespace(fields)) {
            type.addField(FieldSpec.builder(String.class, SchemaFieldOrder.NAMESPACE_CONSTANT, Modifier.PRIVATE,
                                            Modifier.STATIC, Modifier.FINAL)
                                   .initializer("$S", service.getId().getNamespace())
                                   .build());
        }
        int unit = -1;
        for (int i = 0; i < fields.size(); i++) {
            SchemaField field = fields.get(i);
            if (field.unit() != unit) {
                unit = field.unit();
                for (int j = i; j < fields.size() && fields.get(j).unit() == unit; j++) {
                    if (fields.get(j).hasBuilder()) {
                        type.addField(builderField(fields.get(j)));
                    }
                }
            }
            type.addField(FieldSpec.builder(SchemaRuntimeType.SCHEMA, field.fieldName(), Modifier.STATIC,
                                            Modifier.FINAL)
                                   .initializer(initializer(field, name, shapes, true))
                                   .build());
        }
        type.addMethod(MethodSpec.constructorBuilder().addModifiers(Modifier.PRIVATE).build());
        if (shapes != null) {
            for (TypeSpec nested : shapes.specs()) {
                type.addType(nested);
            }
        }
    }

    /**
     * The {@code Shapes} entries of a schema class under {@code switch} and {@code lazy}, in field order: structures
     * and unions with a model class, and under {@code lazy} also enums with an enum class. Null under {@code eager}.
     */
    private ShapesClassSpec shapesFor(ClassName owner, List<SchemaField> fields) {
        if (classRefs == SchemaClassRefs.EAGER) {
            return null;
        }
        ShapesClassSpec shapes = new ShapesClassSpec(owner, classRefs == SchemaClassRefs.LAZY);
        for (SchemaField field : fields) {
            ShapeId id = field.shape().getId();
            ClassName builderClass = isAggregate(field.shape()) ? serde.builderClass(id) : null;
            if (builderClass != null) {
                shapes.addStructure(id, builderClass);
            } else if (classRefs == SchemaClassRefs.LAZY && SchemaOwners.isEnum(field.shape())
                       && serde.enumClass(id) != null) {
                shapes.addEnum(id, serde.enumClass(id));
            }
        }
        return shapes;
    }

    private static boolean isAggregate(Shape shape) {
        switch (shape.getType()) {
            case STRUCTURE:
            case UNION:
            case LIST:
            case SET:
            case MAP:
                return true;
            default:
                return false;
        }
    }

    private boolean usesServiceNamespace(List<SchemaField> fields) {
        for (SchemaField field : fields) {
            if (field.emittedId().getNamespace().equals(service.getId().getNamespace())) {
                return true;
            }
        }
        return false;
    }

    private FieldSpec builderField(SchemaField field) {
        return FieldSpec.builder(SchemaRuntimeType.SCHEMA_BUILDER, field.builderName(), Modifier.PRIVATE,
                                 Modifier.STATIC, Modifier.FINAL)
                        .initializer("$T.$L($L$L)", SchemaRuntimeType.SCHEMA, builderMethod(field.shape()),
                                     shapeId(field.emittedId()), SchemaTraits.arguments(rootTraits(field)))
                        .build();
    }

    /**
     * @param self the class that declares the field
     * @param shapes the {@code Shapes} entries of that class, or null for method references and class literals
     * @param namespaceConstant whether shape IDs in the service namespace use the class's {@code NS} constant; model
     *     and enum classes have none
     */
    private CodeBlock initializer(SchemaField field, ClassName self, ShapesClassSpec shapes,
                                  boolean namespaceConstant) {
        Shape shape = field.shape();
        CodeBlock id = namespaceConstant ? shapeId(field.emittedId()) : qualifiedShapeId(field.emittedId());
        CodeBlock traitArgs = SchemaTraits.arguments(rootTraits(field));
        switch (shape.getType()) {
            case STRUCTURE:
            case UNION:
            case LIST:
            case SET:
            case MAP:
                return aggregate(field, self, id, traitArgs, shapes);
            case ENUM:
                return enumSchema(shape, id, stringSet(enumValues(shape)), traitArgs, shapes);
            case INT_ENUM:
                return CodeBlock.of("$T.createIntEnum($L, $L$L)", SchemaRuntimeType.SCHEMA, id,
                                    intSet(intEnumValues(shape)), traitArgs);
            case STRING:
                Optional<EnumTrait> legacyEnum = shape.getTrait(EnumTrait.class);
                if (legacyEnum.isPresent()) {
                    return enumSchema(shape, id, stringSet(legacyEnum.get().getEnumDefinitionValues()), traitArgs,
                                      shapes);
                }
                return CodeBlock.of("$T.createString($L$L)", SchemaRuntimeType.SCHEMA, id, traitArgs);
            default:
                return CodeBlock.of("$T.$L($L$L)", SchemaRuntimeType.SCHEMA, simpleFactory(shape), id, traitArgs);
        }
    }

    /**
     * {@code Schema.createEnum(id, values[, X.class], traits)}, or under {@code lazy} in a class with {@code Shapes},
     * for an enum with an enum class, {@code Schema.createEnumWithClassSupplier(id, values, new Shapes(j), traits)}.
     */
    private CodeBlock enumSchema(Shape shape, CodeBlock id, CodeBlock values, CodeBlock traitArgs,
                                 ShapesClassSpec shapes) {
        if (shapes != null && classRefs == SchemaClassRefs.LAZY && serde.enumClass(shape.getId()) != null) {
            return CodeBlock.of("$T.createEnumWithClassSupplier($L, $L, $L$L)", SchemaRuntimeType.SCHEMA, id, values,
                                shapes.reference(shape.getId()), traitArgs);
        }
        return CodeBlock.of("$T.createEnum($L, $L$L$L)", SchemaRuntimeType.SCHEMA, id, values, enumClassArgument(shape),
                            traitArgs);
    }

    private CodeBlock aggregate(SchemaField field, ClassName self, CodeBlock id, CodeBlock traitArgs,
                                ShapesClassSpec shapes) {
        CodeBlock.Builder code = CodeBlock.builder();
        if (field.hasBuilder()) {
            code.add("$L", field.builderName());
        } else {
            code.add("$T.$L($L$L)", SchemaRuntimeType.SCHEMA, builderMethod(field.shape()), id, traitArgs);
        }
        code.add("$>");
        for (MemberShape member : SchemaFieldOrder.edges(field.shape())) {
            code.add("\n.putMember($S, $L$L)", member.getMemberName(), target(field, member, self),
                     SchemaTraits.arguments(traits.forShape(member)));
        }
        ClassName shapeClass = serde.builderClass(field.shape().getId());
        if (shapeClass != null) {
            switch (shapes == null ? SchemaClassRefs.EAGER : classRefs) {
                case SWITCH:
                    code.add("\n.builderSupplier($L)", shapes.reference(field.shape().getId()))
                        .add("\n.shapeClass($T.class)", shapeClass);
                    break;
                case LAZY:
                    // The Shapes instance is also the schema's ShapeClassSupplier (SchemaBuilder.build()).
                    code.add("\n.builderSupplier($L)", shapes.reference(field.shape().getId()));
                    break;
                default:
                    code.add("\n.builderSupplier($T::newShapeBuilder)", shapeClass)
                        .add("\n.shapeClass($T.class)", shapeClass);
                    break;
            }
        }
        code.add("\n.build()");
        if (field.hasDeferredMember()) {
            code.add("\n.resolve()");
        }
        code.add("$<");
        return code.build();
    }

    /**
     * Renders a copy of a structure's schema for a class outside the partitions: the same ShapeId, traits and members
     * as the structure's partition field, with the class's builder supplier and class. Member targets are read from
     * the partition fields, which are complete once their partition class is initialized.
     *
     * @param shapeId a structure or union of the closure. A member may target it only if a model class owns its
     *     partition field ({@link SchemaSerdeModel#builderClass}); the copy's member then references that field
     * @param shapeClass the class that holds the copy
     * @return the initializer expression
     */
    CodeBlock classSchemaInitializer(ShapeId shapeId, ClassName shapeClass) {
        SchemaField field = order.field(shapeId);
        if (field == null) {
            throw new IllegalStateException("Shape " + shapeId + " has no schema");
        }
        Shape shape = field.shape();
        CodeBlock.Builder code = CodeBlock.builder()
                                          .add("$T.$L($L$L)", SchemaRuntimeType.SCHEMA, builderMethod(shape),
                                               qualifiedShapeId(field.emittedId()),
                                               SchemaTraits.arguments(rootTraits(field)))
                                          .add("$>");
        for (MemberShape member : SchemaFieldOrder.edges(shape)) {
            if (member.getTarget().equals(shapeId) && serde.builderClass(shapeId) == null) {
                throw new IllegalStateException("Shape " + shapeId + " targets itself through " + member.getId());
            }
            code.add("\n.putMember($S, $L$L)", member.getMemberName(), qualifiedTarget(member),
                     SchemaTraits.arguments(traits.forShape(member)));
        }
        return code.add("\n.builderSupplier($T::newShapeBuilder)", shapeClass)
                   .add("\n.shapeClass($T.class)", shapeClass)
                   .add("\n.build()$<")
                   .build();
    }

    private CodeBlock qualifiedTarget(MemberShape member) {
        ShapeId targetId = member.getTarget();
        if (UNIT.equals(targetId) && serde.unitSchemaReference() != null) {
            return serde.unitSchemaReference();
        }
        if (Prelude.isPreludeShape(targetId)) {
            return CodeBlock.of("$T.$L", SchemaRuntimeType.PRELUDE_SCHEMAS, preludeField(targetId));
        }
        return fieldReference(order.field(targetId));
    }

    /**
     * {@code , X.class} for an enum with a generated enum class, else nothing.
     */
    private CodeBlock enumClassArgument(Shape shape) {
        ClassName enumClass = serde.enumClass(shape.getId());
        return enumClass == null ? CodeBlock.of("") : CodeBlock.of(", $T.class", enumClass);
    }

    private CodeBlock target(SchemaField from, MemberShape member, ClassName self) {
        ShapeId targetId = member.getTarget();
        if (UNIT.equals(targetId) && serde.unitSchemaReference() != null) {
            // The generated Unit class's schema, which has the builder that PreludeSchemas.UNIT lacks.
            return serde.unitSchemaReference();
        }
        if (Prelude.isPreludeShape(targetId)) {
            return CodeBlock.of("$T.$L", SchemaRuntimeType.PRELUDE_SCHEMAS, preludeField(targetId));
        }
        SchemaField target = order.field(targetId);
        if (from.isDeferred(member)) {
            return CodeBlock.of("$L", target.builderName());
        }
        if (ownerClass(target).equals(self)) {
            return CodeBlock.of("$L", ownerFieldName(target));
        }
        return fieldReference(target);
    }

    /**
     * The shape's own included traits, plus {@code unitType} for a shape synthesized from {@code smithy.api#Unit}.
     */
    private List<CodeBlock> rootTraits(SchemaField field) {
        List<CodeBlock> rendered = traits.forShape(field.shape());
        if (field.isSyntheticUnit() && !field.shape().hasTrait(UnitTypeTrait.class)) {
            List<CodeBlock> withUnit = new ArrayList<>(rendered);
            withUnit.add(CodeBlock.of("$T.INSTANCE", SchemaRuntimeType.UNIT_TYPE_TRAIT));
            return withUnit;
        }
        return rendered;
    }

    private CodeBlock shapeId(ShapeId id) {
        if (id.getNamespace().equals(service.getId().getNamespace())) {
            return CodeBlock.of("$T.fromParts($L, $S)", SchemaRuntimeType.SHAPE_ID, SchemaFieldOrder.NAMESPACE_CONSTANT,
                                id.getName());
        }
        return qualifiedShapeId(id);
    }

    private static CodeBlock qualifiedShapeId(ShapeId id) {
        return CodeBlock.of("$T.fromParts($S, $S)", SchemaRuntimeType.SHAPE_ID, id.getNamespace(), id.getName());
    }

    /**
     * Estimates a field's static-initializer bytecode, including its builder field.
     */
    int estimate(SchemaField field) {
        Shape shape = field.shape();
        int rootTraits = BytecodeEstimate.traitArray(rootTraits(field));
        int head = BytecodeEstimate.SHAPE_ID + rootTraits + BytecodeEstimate.INSTRUCTION;
        int size;
        switch (shape.getType()) {
            case STRUCTURE:
            case UNION:
            case LIST:
            case SET:
            case MAP:
                size = field.hasBuilder() ? BytecodeEstimate.INSTRUCTION : head;
                for (MemberShape member : SchemaFieldOrder.edges(shape)) {
                    size += 3 * BytecodeEstimate.INSTRUCTION + BytecodeEstimate.traitArray(traits.forShape(member));
                }
                size += BytecodeEstimate.INSTRUCTION;
                if (serde.builderClass(shape.getId()) != null) {
                    size += 4 * BytecodeEstimate.INSTRUCTION;
                }
                if (field.hasDeferredMember()) {
                    size += BytecodeEstimate.INSTRUCTION;
                }
                if (field.hasBuilder()) {
                    size += head + BytecodeEstimate.INSTRUCTION;
                }
                break;
            case ENUM:
            case INT_ENUM:
            case STRING:
                size = head + setSize(shape);
                if (serde.enumClass(shape.getId()) != null) {
                    size += BytecodeEstimate.INSTRUCTION;
                }
                break;
            default:
                size = head;
                break;
        }
        return size + BytecodeEstimate.INSTRUCTION;
    }

    private int setSize(Shape shape) {
        int count;
        int perElement;
        switch (shape.getType()) {
            case ENUM:
                count = enumValues(shape).size();
                perElement = BytecodeEstimate.ARRAY_ELEMENT + BytecodeEstimate.INSTRUCTION;
                break;
            case INT_ENUM:
                count = intEnumValues(shape).size();
                perElement = BytecodeEstimate.ARRAY_ELEMENT + 2 * BytecodeEstimate.INSTRUCTION;
                break;
            default:
                Optional<EnumTrait> legacyEnum = shape.getTrait(EnumTrait.class);
                if (!legacyEnum.isPresent()) {
                    return 0;
                }
                count = legacyEnum.get().getEnumDefinitionValues().size();
                perElement = BytecodeEstimate.ARRAY_ELEMENT + BytecodeEstimate.INSTRUCTION;
                break;
        }
        return BytecodeEstimate.NEW + BytecodeEstimate.ARRAY + count * perElement + 2 * BytecodeEstimate.INSTRUCTION;
    }

    private static List<String> enumValues(Shape shape) {
        List<String> values = new ArrayList<>();
        for (MemberShape member : shape.members()) {
            values.add(member.expectTrait(EnumValueTrait.class).expectStringValue());
        }
        return values;
    }

    private static List<Integer> intEnumValues(Shape shape) {
        List<Integer> values = new ArrayList<>();
        for (MemberShape member : shape.members()) {
            values.add(member.expectTrait(EnumValueTrait.class).expectIntValue());
        }
        return values;
    }

    /**
     * Renders a {@code Set<String>} that keeps declaration order: {@code Collections.singleton(v)} or
     * {@code new LinkedHashSet<>(Arrays.asList(...))}.
     */
    private static CodeBlock stringSet(List<String> values) {
        List<CodeBlock> elements = new ArrayList<>(values.size());
        for (String value : new LinkedHashSet<>(values)) {
            elements.add(CodeBlock.of("$S", value));
        }
        return set(elements);
    }

    private static CodeBlock intSet(List<Integer> values) {
        List<CodeBlock> elements = new ArrayList<>(values.size());
        for (Integer value : new LinkedHashSet<>(values)) {
            elements.add(CodeBlock.of("$L", value));
        }
        return set(elements);
    }

    private static CodeBlock set(List<CodeBlock> elements) {
        if (elements.size() == 1) {
            return CodeBlock.of("$T.singleton($L)", Collections.class, elements.get(0));
        }
        return CodeBlock.of("new $T<>($T.asList($L))", LinkedHashSet.class, Arrays.class,
                            CodeBlock.join(elements, ", "));
    }

    private static String builderMethod(Shape shape) {
        switch (shape.getType()) {
            case STRUCTURE:
                return "structureBuilder";
            case UNION:
                return "unionBuilder";
            case LIST:
            case SET:
                return "listBuilder";
            case MAP:
                return "mapBuilder";
            default:
                throw new IllegalStateException("Shape " + shape.getId() + " of type " + shape.getType()
                                                + " has no members");
        }
    }

    private static String simpleFactory(Shape shape) {
        switch (shape.getType()) {
            case BLOB:
                return "createBlob";
            case BOOLEAN:
                return "createBoolean";
            case TIMESTAMP:
                return "createTimestamp";
            case BYTE:
                return "createByte";
            case SHORT:
                return "createShort";
            case INTEGER:
                return "createInteger";
            case LONG:
                return "createLong";
            case FLOAT:
                return "createFloat";
            case DOUBLE:
                return "createDouble";
            case BIG_INTEGER:
                return "createBigInteger";
            case BIG_DECIMAL:
                return "createBigDecimal";
            case DOCUMENT:
                return "createDocument";
            default:
                throw new SchemaCodegenException("Shape " + shape.getId() + " of type " + shape.getType()
                                                 + " has no schema");
        }
    }

    private static String preludeField(ShapeId id) {
        String field = PRELUDE_FIELDS.get(id.getName());
        if (field == null) {
            throw new SchemaCodegenException("Prelude shape " + id + " has no PreludeSchemas constant");
        }
        return field;
    }

    private static Map<String, String> preludeFields() {
        Map<String, String> fields = new HashMap<>();
        for (String name : Arrays.asList("Blob", "Boolean", "String", "Timestamp", "Byte", "Short", "Integer", "Long",
                                         "Float", "Double", "BigInteger", "BigDecimal", "Document", "PrimitiveBoolean",
                                         "PrimitiveByte", "PrimitiveShort", "PrimitiveInteger", "PrimitiveLong",
                                         "PrimitiveFloat", "PrimitiveDouble", "Unit")) {
            fields.put(name, SchemaFieldOrder.toSchemaName(name));
        }
        return Collections.unmodifiableMap(fields);
    }
}
