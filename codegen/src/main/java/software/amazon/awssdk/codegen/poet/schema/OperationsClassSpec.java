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
import com.squareup.javapoet.ParameterizedTypeName;
import com.squareup.javapoet.TypeName;
import com.squareup.javapoet.TypeSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Modifier;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.codegen.poet.PoetUtils;
import software.amazon.awssdk.codegen.poet.schema.SchemaFieldOrder.SchemaField;
import software.amazon.awssdk.codegen.schema.SchemaCodegenException;
import software.amazon.awssdk.codegen.schema.SchemaRuntimeType;
import software.amazon.smithy.model.Model;
import software.amazon.smithy.model.knowledge.ServiceIndex;
import software.amazon.smithy.model.loader.Prelude;
import software.amazon.smithy.model.shapes.OperationShape;
import software.amazon.smithy.model.shapes.ServiceShape;
import software.amazon.smithy.model.shapes.ShapeId;

/**
 * Generates {@code <Svc>Operations}, the one class per service that holds every operation's {@code ApiOperation} and
 * the service's Error_Registry, shared by the sync and async clients (design A.18, K4; Requirements 23.1, 23.6, 36.4):
 *
 * <pre>{@code
 * public static final ApiService SERVICE = () -> SqsServiceSchemas.SERVICE;
 * public static final ErrorRegistry ERROR_REGISTRY = ...;            // ErrorRegistrySpec
 * public static final ApiOperation<SerializableStruct, SerializableStruct> GET_QUEUE_URL =
 *     SimpleApiOperation.<SerializableStruct, SerializableStruct>builder()
 *         .schema(SqsServiceSchemas.GET_QUEUE_URL)
 *         .inputSchema(() -> SqsSchemas.GET_QUEUE_URL_REQUEST)
 *         .outputSchema(() -> SqsSchemas.GET_QUEUE_URL_RESULT)
 *         .errorIds(QUEUE_DOES_NOT_EXIST, ...)
 *         .errorRegistry(ERROR_REGISTRY)
 *         .effectiveAuthSchemes(SIGV4)
 *         .service(SERVICE)
 *         .build();
 * }</pre>
 *
 * <ul>
 *     <li>Operation fields have the names of the {@code <Svc>ServiceSchemas} operation fields and are in the same
 *     (ShapeId) order.</li>
 *     <li>Input and output schemas are non-capturing lambdas over the {@code <Svc>Schemas*} fields (OD-8), so
 *     initializing the class initializes no schema partition and no model class. A {@code smithy.api#Unit} input or
 *     output reads {@code PreludeSchemas.UNIT}.</li>
 *     <li>Error IDs are the operation's errors, then the service's errors, resolved through the Error_Registry's
 *     class owners and without duplicates.</li>
 *     <li>Effective auth schemes come from {@code ServiceIndex.getEffectiveAuthSchemes(service, operation,
 *     NO_AUTH_AWARE)}: the operation's {@code @auth}, else the service's, in priority order, with
 *     {@code smithy.api#noAuth} appended for {@code @optionalAuth} and used alone when no scheme applies.</li>
 * </ul>
 *
 * <p>The class is public and {@code @SdkInternalApi}, and lives in the model package because the partition fields it
 * reads are package-private. An operation whose input and output classes have schema serde members
 * ({@link SchemaSerdeModel}, task 3.7) is typed with those classes, {@code ApiOperation<GetQueueUrlRequest,
 * GetQueueUrlResponse>}, and its schemas are their {@code SCHEMA} constants; the supplier initializes the class only
 * when the schema is first requested. Other operations are typed {@code ApiOperation<SerializableStruct,
 * SerializableStruct>} and read the partition fields.
 *
 * <p>The {@linkplain OperationsShape operation shape} (EC2 operation-shape investigation) decides where the operations
 * live; every shape keeps both operation forms, with the same type arguments and schema expressions:
 * <ul>
 *     <li>{@link OperationsShape#CONSTANTS}: the fields above (the default).</li>
 *     <li>{@link OperationsShape#CLASSES}: one {@code <Op>Operation} class per operation
 *     ({@link PerOperationClassSpec}); this class keeps only the shared statics and one {@code AUTH_<SCHEMES>} list per
 *     distinct effective auth list.</li>
 *     <li>{@link OperationsShape#HOLDERS}: one nested holder class per operation, {@code <Svc>Operations.<Op>}, whose
 *     {@code OPERATION} field is built with eager schemas.</li>
 *     <li>{@link OperationsShape#ACCESSORS}: one {@code public static} accessor method per operation that builds it
 *     once, under the class lock, with eager schemas.</li>
 *     <li>{@link OperationsShape#SHARDS}: the constants in shard classes {@code <Svc>Operations1}, …
 *     ({@link OperationsShardSpec}).</li>
 * </ul>
 * For every shape but {@code CONSTANTS}, the shared statics (namespace, error IDs, auth IDs) are package-private, so the
 * nested and same-package classes read them without synthetic accessors, and each operation creates its own operation
 * schema ({@link ServiceSchemasGenerator#operationSchema}).
 */
@SdkInternalApi
public final class OperationsClassSpec {
    private static final ClassName SERIALIZABLE_STRUCT = SchemaRuntimeType.SERIALIZABLE_STRUCT;

    private final Model model;
    private final ServiceShape service;
    private final SchemasGenerator schemas;
    private final ServiceSchemasGenerator serviceSchemas;
    private final ClassName className;
    private final String namespaceConstant;
    private final ErrorRegistrySpec errorRegistry;
    private final Map<ShapeId, List<ShapeId>> authSchemes;
    private final Map<ShapeId, String> authConstants;
    private final SchemaSerdeModel serde;
    private final OperationsShape shape;
    private final int shardSize;
    private final String modelPackage;
    private final String serviceName;
    private final Map<ShapeId, String> holderNames;
    private final Map<ShapeId, String> accessorNames;
    private final Map<List<ShapeId>, String> authListNames;

    OperationsClassSpec(Model model, ServiceShape service, SchemasGenerator schemas,
                        ServiceSchemasGenerator serviceSchemas, String modelPackage, String serviceName,
                        Function<ShapeId, ShapeId> errorShapeOwner, SchemaSerdeModel serde, OperationsShape shape,
                        int shardSize, Set<String> reservedNames) {
        this.serde = serde;
        this.shape = shape;
        this.shardSize = shardSize;
        this.modelPackage = modelPackage;
        this.serviceName = serviceName;
        this.model = model;
        this.service = service;
        this.schemas = schemas;
        this.serviceSchemas = serviceSchemas;
        this.className = ClassName.get(modelPackage, serviceName + "Operations");

        Names names = new Names();
        names.reserve(ServiceSchemasGenerator.SERVICE_FIELD);
        names.reserve(ErrorRegistrySpec.FIELD);
        for (Map.Entry<ShapeId, String> operation : serviceSchemas.operationFields().entrySet()) {
            if (!names.reserve(operation.getValue())) {
                throw new SchemaCodegenException("The operations field of " + operation.getKey() + ", "
                                                 + operation.getValue() + ", conflicts with another field of "
                                                 + className.simpleName());
            }
        }
        this.namespaceConstant = names.allocate(SchemaFieldOrder.NAMESPACE_CONSTANT);
        this.errorRegistry = new ErrorRegistrySpec(service, schemas, errorShapeOwner, names);

        ServiceIndex serviceIndex = ServiceIndex.of(model);
        Map<ShapeId, List<ShapeId>> auth = new LinkedHashMap<>();
        Map<ShapeId, String> authNames = new LinkedHashMap<>();
        for (ShapeId operation : serviceSchemas.operationFields().keySet()) {
            List<ShapeId> schemes = new ArrayList<>(
                serviceIndex.getEffectiveAuthSchemes(service, operation, ServiceIndex.AuthSchemeMode.NO_AUTH_AWARE)
                            .keySet());
            auth.put(operation, Collections.unmodifiableList(schemes));
        }
        for (List<ShapeId> schemes : auth.values()) {
            for (ShapeId scheme : schemes) {
                if (!authNames.containsKey(scheme)) {
                    authNames.put(scheme, names.allocate(SchemaFieldOrder.toSchemaName(scheme.getName())));
                }
            }
        }
        this.authSchemes = Collections.unmodifiableMap(auth);
        this.authConstants = Collections.unmodifiableMap(authNames);

        Map<List<ShapeId>, String> authLists = new LinkedHashMap<>();
        if (shape == OperationsShape.CLASSES) {
            for (List<ShapeId> schemes : auth.values()) {
                if (!schemes.isEmpty() && !authLists.containsKey(schemes)) {
                    List<String> parts = new ArrayList<>();
                    for (ShapeId scheme : schemes) {
                        parts.add(authNames.get(scheme));
                    }
                    authLists.put(schemes, names.allocate("AUTH_" + String.join("_", parts)));
                }
            }
        }
        this.authListNames = Collections.unmodifiableMap(authLists);

        Map<ShapeId, String> holders = new LinkedHashMap<>();
        Map<ShapeId, String> accessors = new LinkedHashMap<>();
        if (shape == OperationsShape.HOLDERS) {
            Names nested = new Names();
            nested.reserve(className.simpleName());
            for (ShapeId operation : serviceSchemas.operationFields().keySet()) {
                String name = nested.allocate(operation.getName());
                if (reservedNames.contains(name)) {
                    throw new SchemaCodegenException("The holder class of " + operation + ", " + className.simpleName()
                                                     + "." + name + ", has the same name as a generated model class");
                }
                holders.put(operation, name);
            }
        }
        if (shape == OperationsShape.ACCESSORS) {
            Names methods = new Names();
            methods.reserve(ServiceSchemasGenerator.SERVICE_FIELD);
            methods.reserve(ErrorRegistrySpec.FIELD);
            for (ShapeId operation : serviceSchemas.operationFields().keySet()) {
                String name = Character.toLowerCase(operation.getName().charAt(0)) + operation.getName().substring(1);
                if (!SourceVersion.isName(name)) {
                    name = name + "Operation";
                }
                accessors.put(operation, methods.allocate(name));
            }
        }
        this.holderNames = Collections.unmodifiableMap(holders);
        this.accessorNames = Collections.unmodifiableMap(accessors);
    }

    /**
     * @return the operation shape
     */
    public OperationsShape shape() {
        return shape;
    }

    /**
     * @param operation a routed operation of the service
     * @return the expression the client passes to {@code withOperation}: {@code <Svc>Operations.OP} (A),
     *     {@code <Op>Operation.INSTANCE} (B), {@code <Svc>Operations.<Op>.OPERATION} (C), {@code <Svc>Operations.op()}
     *     (D) or {@code <Svc>Operations<k>.OP} (E)
     */
    public CodeBlock operationReference(ShapeId operation) {
        String field = serviceSchemas.operationFields().get(operation);
        if (field == null) {
            throw new IllegalArgumentException("Not an operation of " + service.getId() + ": " + operation);
        }
        switch (shape) {
            case CONSTANTS:
                return CodeBlock.of("$T.$L", className, field);
            case CLASSES:
                return CodeBlock.of("$T.INSTANCE", PerOperationClassSpec.className(modelPackage, operation));
            case HOLDERS:
                return CodeBlock.of("$T.OPERATION", className.nestedClass(holderNames.get(operation)));
            case ACCESSORS:
                return CodeBlock.of("$T.$L()", className, accessorNames.get(operation));
            case SHARDS:
                return CodeBlock.of("$T.$L", OperationsShardSpec.className(modelPackage, serviceName,
                                                                           shardIndex(operation)), field);
            default:
                throw new IllegalStateException(shape.toString());
        }
    }

    /**
     * @return the number of operations per shard of {@link OperationsShape#SHARDS}
     */
    int shardSize() {
        return shardSize;
    }

    /**
     * @return the 1-based shard of an operation: shards hold {@link #shardSize()} operations each, in ShapeId order
     */
    int shardIndex(ShapeId operation) {
        int i = 0;
        for (ShapeId id : serviceSchemas.operationFields().keySet()) {
            if (id.equals(operation)) {
                return i / shardSize + 1;
            }
            i++;
        }
        throw new IllegalArgumentException("Not an operation of " + service.getId() + ": " + operation);
    }

    /**
     * @return the top-level classes this shape adds next to {@code <Svc>Operations}: B's {@code <Op>Operation} classes
     *     or E's shards; none for the other shapes
     */
    public List<TypeSpec> additionalSpecs() {
        List<TypeSpec> specs = new ArrayList<>();
        if (shape == OperationsShape.CLASSES) {
            for (ShapeId operation : serviceSchemas.operationFields().keySet()) {
                specs.add(new PerOperationClassSpec(this, model.expectShape(operation, OperationShape.class)).spec());
            }
        } else if (shape == OperationsShape.SHARDS) {
            specs.addAll(new OperationsShardSpec(this).specs());
        }
        return specs;
    }

    /**
     * @return the generated class name
     */
    public ClassName className() {
        return className;
    }

    /**
     * @return the model ShapeIds of the error shapes in the Error_Registry, in ShapeId order
     */
    public Set<ShapeId> registeredErrors() {
        return errorRegistry.registeredShapes();
    }

    /**
     * @return the {@code awsQueryError} codes of the Error_Registry's code index and the model ShapeId each resolves
     *     to, in emission order
     */
    public Map<String, ShapeId> errorCodes() {
        return errorRegistry.codes();
    }

    /**
     * @return the operation field names by operation ShapeId, in ShapeId order (the {@code <Svc>ServiceSchemas} names)
     */
    public Map<ShapeId, String> operationFields() {
        return serviceSchemas.operationFields();
    }

    /**
     * @return the effective auth scheme IDs of each operation, in priority order
     */
    public Map<ShapeId, List<ShapeId>> effectiveAuthSchemes() {
        return authSchemes;
    }

    /**
     * @return the class
     */
    public TypeSpec spec() {
        TypeSpec.Builder type = TypeSpec.classBuilder(className)
                                        .addAnnotation(PoetUtils.generatedAnnotation())
                                        .addAnnotation(SdkInternalApi.class)
                                        .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                                        .addJavadoc("The operations of the $L service and its error registry, shared by "
                                                    + "the sync and async clients.\n", service.getId());
        if (usesServiceNamespace()) {
            type.addField(shared(FieldSpec.builder(String.class, namespaceConstant, Modifier.PRIVATE, Modifier.STATIC,
                                                   Modifier.FINAL)
                                          .initializer("$S", service.getId().getNamespace())
                                          .build()));
        }
        for (FieldSpec id : errorRegistry.idFields(namespaceConstant)) {
            type.addField(shared(id));
        }
        for (Map.Entry<ShapeId, String> scheme : authConstants.entrySet()) {
            type.addField(shared(FieldSpec.builder(SchemaRuntimeType.SHAPE_ID, scheme.getValue(), Modifier.PRIVATE,
                                                   Modifier.STATIC, Modifier.FINAL)
                                          .initializer(shapeId(scheme.getKey(), service, namespaceConstant))
                                          .build()));
        }
        type.addField(FieldSpec.builder(SchemaRuntimeType.API_SERVICE, ServiceSchemasGenerator.SERVICE_FIELD,
                                        Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                               .addJavadoc("The $L service.\n", service.getId().getName())
                               .initializer("() -> $T.$L", serviceSchemas.className(),
                                            ServiceSchemasGenerator.SERVICE_FIELD)
                               .build());
        type.addField(errorRegistry.registryField());
        for (Map.Entry<List<ShapeId>, String> list : authListNames.entrySet()) {
            type.addField(authListField(list.getKey(), list.getValue()));
        }
        for (Map.Entry<ShapeId, String> operation : serviceSchemas.operationFields().entrySet()) {
            OperationShape operationShape = model.expectShape(operation.getKey(), OperationShape.class);
            switch (shape) {
                case CONSTANTS:
                    type.addField(operationField(operationShape, operation.getValue()));
                    break;
                case HOLDERS:
                    type.addType(holder(operationShape, holderNames.get(operation.getKey())));
                    break;
                case ACCESSORS:
                    type.addField(accessorField(operationShape, operation.getValue()));
                    type.addMethod(accessor(operationShape, operation.getValue(),
                                            accessorNames.get(operation.getKey())));
                    break;
                default:
                    // CLASSES and SHARDS: the operations are in other top-level classes (additionalSpecs()).
                    break;
            }
        }
        type.addMethod(MethodSpec.constructorBuilder().addModifiers(Modifier.PRIVATE).build());
        return type.build();
    }

    /**
     * Makes a shared static package-private for every shape but {@code CONSTANTS}, so nested and same-package classes
     * read it directly (a private field read from a nested class needs a synthetic accessor on Java 8).
     */
    private FieldSpec shared(FieldSpec field) {
        if (shape == OperationsShape.CONSTANTS) {
            return field;
        }
        FieldSpec.Builder builder = FieldSpec.builder(field.type, field.name, Modifier.STATIC, Modifier.FINAL)
                                             .addJavadoc(field.javadoc)
                                             .addAnnotations(field.annotations);
        if (field.initializer != null && !field.initializer.isEmpty()) {
            builder.initializer(field.initializer);
        }
        return builder.build();
    }

    private FieldSpec authListField(List<ShapeId> schemes, String name) {
        List<String> constants = new ArrayList<>();
        for (ShapeId scheme : schemes) {
            constants.add(authConstants.get(scheme));
        }
        return FieldSpec.builder(ParameterizedTypeName.get(ClassName.get(List.class), SchemaRuntimeType.SHAPE_ID), name,
                                 Modifier.STATIC, Modifier.FINAL)
                        .initializer("$T.unmodifiableList($T.asList($L))", Collections.class, Arrays.class,
                                     String.join(", ", constants))
                        .build();
    }

    /**
     * C: {@code public static final class <Op>} with the operation in {@code OPERATION}.
     */
    private TypeSpec holder(OperationShape operation, String name) {
        OperationTypes types = operationTypes(operation);
        FieldSpec field = FieldSpec.builder(types.apiOperationType(), "OPERATION", Modifier.PUBLIC, Modifier.STATIC,
                                            Modifier.FINAL)
                                   .addJavadoc("The $L operation.\n", operation.getId().getName())
                                   .initializer(simpleOperation(operation, types,
                                                                serviceSchemas.operationSchema(operation.getId()),
                                                                true, false))
                                   .build();
        return TypeSpec.classBuilder(name)
                       .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                       .addJavadoc("Holds the $L operation, built when the holder is first used.\n",
                                   operation.getId().getName())
                       .addField(field)
                       .addMethod(MethodSpec.constructorBuilder().addModifiers(Modifier.PRIVATE).build())
                       .build();
    }

    /**
     * D: the {@code private static volatile} field that caches an accessor's operation.
     */
    private FieldSpec accessorField(OperationShape operation, String fieldName) {
        return FieldSpec.builder(operationTypes(operation).apiOperationType(), fieldName, Modifier.PRIVATE,
                                 Modifier.STATIC, Modifier.VOLATILE)
                        .build();
    }

    /**
     * D: the accessor, which builds the operation exactly once with double-checked locking on the class object.
     */
    private MethodSpec accessor(OperationShape operation, String fieldName, String methodName) {
        OperationTypes types = operationTypes(operation);
        TypeName type = types.apiOperationType();
        return MethodSpec.methodBuilder(methodName)
                         .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                         .returns(type)
                         .addJavadoc("@return the $L operation, built on first use\n", operation.getId().getName())
                         .addStatement("$T op = $L", type, fieldName)
                         .beginControlFlow("if (op == null)")
                         .beginControlFlow("synchronized ($T.class)", className)
                         .addStatement("op = $L", fieldName)
                         .beginControlFlow("if (op == null)")
                         .addStatement("op = $L", simpleOperation(operation, types,
                                                                  serviceSchemas.operationSchema(operation.getId()),
                                                                  true, false))
                         .addStatement("$L = op", fieldName)
                         .endControlFlow()
                         .endControlFlow()
                         .endControlFlow()
                         .addStatement("return op")
                         .build();
    }

    private boolean usesServiceNamespace() {
        if (errorRegistry.usesServiceNamespace()) {
            return true;
        }
        for (ShapeId scheme : authConstants.keySet()) {
            if (scheme.getNamespace().equals(service.getId().getNamespace())) {
                return true;
            }
        }
        return false;
    }

    private FieldSpec operationField(OperationShape operation, String fieldName) {
        return operationField(operation, fieldName, false);
    }

    /**
     * A and E: a {@code public static final} operation field with lazy schema suppliers. A reads the operation schema
     * from {@code <Svc>ServiceSchemas}; E (a shard, {@code qualified}) creates it inline and reads the shared statics
     * through {@code <Svc>Operations}.
     */
    FieldSpec operationField(OperationShape operation, String fieldName, boolean qualified) {
        OperationTypes types = operationTypes(operation);
        CodeBlock schema = shape == OperationsShape.CONSTANTS
                           ? CodeBlock.of("$T.$L", serviceSchemas.className(), fieldName)
                           : serviceSchemas.operationSchema(operation.getId());
        return FieldSpec.builder(types.apiOperationType(), fieldName, Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                        .addJavadoc("The $L operation.\n", operation.getId().getName())
                        .initializer(simpleOperation(operation, types, schema, false, qualified))
                        .build();
    }

    /**
     * The {@code SimpleApiOperation} builder chain of an operation.
     *
     * @param eager whether the input and output schemas are set directly (C and D) instead of as suppliers
     * @param qualified whether the shared statics are read as {@code <Svc>Operations.X} (E's shards)
     */
    private CodeBlock simpleOperation(OperationShape operation, OperationTypes types, CodeBlock schema, boolean eager,
                                      boolean qualified) {
        String schemaFormat = eager ? "$L" : "() -> $L";
        CodeBlock.Builder init = CodeBlock.builder()
                                          .add("$T.<$T, $T>builder()$>", SchemaRuntimeType.SIMPLE_API_OPERATION,
                                               types.input(), types.output())
                                          .add("\n.schema($L)", schema)
                                          .add("\n.inputSchema(" + schemaFormat + ")", types.inputSchema())
                                          .add("\n.outputSchema(" + schemaFormat + ")", types.outputSchema());
        List<String> errorIds = errorIdConstants(operation);
        if (!errorIds.isEmpty()) {
            init.add("\n.errorIds($L)", sharedReferences(errorIds, qualified));
        }
        init.add("\n.errorRegistry($L)", sharedReference(ErrorRegistrySpec.FIELD, qualified));
        List<String> auth = new ArrayList<>();
        for (ShapeId scheme : authSchemes.get(operation.getId())) {
            auth.add(authConstants.get(scheme));
        }
        if (!auth.isEmpty()) {
            init.add("\n.effectiveAuthSchemes($L)", sharedReferences(auth, qualified));
        }
        init.add("\n.service($L)", sharedReference(ServiceSchemasGenerator.SERVICE_FIELD, qualified))
            .add("\n.build()$<");
        return init.build();
    }

    /**
     * A shared static of this class, read by its simple name or as {@code <Svc>Operations.NAME}.
     */
    CodeBlock sharedReference(String name, boolean qualified) {
        return qualified ? CodeBlock.of("$T.$L", className, name) : CodeBlock.of("$L", name);
    }

    private CodeBlock sharedReferences(List<String> names, boolean qualified) {
        if (!qualified) {
            return CodeBlock.of("$L", String.join(", ", names));
        }
        List<CodeBlock> blocks = new ArrayList<>();
        for (String name : names) {
            blocks.add(sharedReference(name, true));
        }
        return CodeBlock.join(blocks, ", ");
    }

    /**
     * The ShapeId constants of the errors an operation can return: its own, then the service's, resolved to the
     * registered class owners without duplicates.
     */
    List<String> errorIdConstants(OperationShape operation) {
        List<ShapeId> errors = new ArrayList<>(operation.getErrors());
        errors.addAll(service.getErrors());
        return errorRegistry.errorConstants(errors);
    }

    /**
     * @return B's shared auth list constant for an operation, or null when the operation has no auth scheme
     */
    String authListName(ShapeId operation) {
        return authListNames.get(authSchemes.get(operation));
    }

    /**
     * @return the service schemas generator, whose {@code operationSchema} the shapes other than A use
     */
    ServiceSchemasGenerator serviceSchemas() {
        return serviceSchemas;
    }

    Model model() {
        return model;
    }

    ServiceShape service() {
        return service;
    }

    String modelPackage() {
        return modelPackage;
    }

    String serviceName() {
        return serviceName;
    }

    /**
     * The type arguments and the input and output schema expressions of an operation: its model classes and their
     * {@code SCHEMA} constants when they have schema serde members, else {@code SerializableStruct} and the partition
     * fields.
     */
    OperationTypes operationTypes(OperationShape operation) {
        SchemaSerdeModel.OperationClasses classes = serde.operation(operation.getId());
        if (classes != null) {
            TypeName input = classes.input().className();
            TypeName output = classes.output().className();
            return new OperationTypes(input, output, CodeBlock.of("$T.SCHEMA", input), CodeBlock.of("$T.SCHEMA", output));
        }
        return new OperationTypes(SERIALIZABLE_STRUCT, SERIALIZABLE_STRUCT, structureSchema(operation.getInputShape()),
                                  structureSchema(operation.getOutputShape()));
    }

    /**
     * See {@link #operationTypes(OperationShape)}.
     */
    static final class OperationTypes {
        private final TypeName input;
        private final TypeName output;
        private final CodeBlock inputSchema;
        private final CodeBlock outputSchema;

        OperationTypes(TypeName input, TypeName output, CodeBlock inputSchema, CodeBlock outputSchema) {
            this.input = input;
            this.output = output;
            this.inputSchema = inputSchema;
            this.outputSchema = outputSchema;
        }

        TypeName input() {
            return input;
        }

        TypeName output() {
            return output;
        }

        CodeBlock inputSchema() {
            return inputSchema;
        }

        CodeBlock outputSchema() {
            return outputSchema;
        }

        TypeName apiOperationType() {
            return ParameterizedTypeName.get(SchemaRuntimeType.API_OPERATION, input, output);
        }
    }

    /**
     * An expression that reads the schema of an operation's input or output structure.
     */
    private CodeBlock structureSchema(ShapeId id) {
        if (Prelude.isPreludeShape(id)) {
            if (!"Unit".equals(id.getName())) {
                throw new SchemaCodegenException("Operation input or output " + id + " is not a structure");
            }
            return CodeBlock.of("$T.UNIT", SchemaRuntimeType.PRELUDE_SCHEMAS);
        }
        SchemaField field = schemas.order().field(id);
        if (field == null) {
            throw new SchemaCodegenException("Operation input or output " + id + " has no schema");
        }
        return schemas.fieldReference(field);
    }

    /**
     * Renders a {@code ShapeId} with the namespace constant for the service namespace, as the partitions do.
     */
    static CodeBlock shapeId(ShapeId id, ServiceShape service, String namespaceConstant) {
        if (id.getNamespace().equals(service.getId().getNamespace())) {
            return CodeBlock.of("$T.fromParts($L, $S)", SchemaRuntimeType.SHAPE_ID, namespaceConstant, id.getName());
        }
        return CodeBlock.of("$T.fromParts($S, $S)", SchemaRuntimeType.SHAPE_ID, id.getNamespace(), id.getName());
    }

    /**
     * Unique field names of the generated class.
     */
    static final class Names {
        private final Set<String> used = new HashSet<>();

        /**
         * @return whether the name was free
         */
        boolean reserve(String name) {
            return used.add(name);
        }

        /**
         * @return the name, or the name with the first free {@code _2}, {@code _3}, … suffix
         */
        String allocate(String name) {
            String candidate = name;
            for (int i = 2; used.contains(candidate); i++) {
                candidate = name + "_" + i;
            }
            used.add(candidate);
            return candidate;
        }
    }
}
