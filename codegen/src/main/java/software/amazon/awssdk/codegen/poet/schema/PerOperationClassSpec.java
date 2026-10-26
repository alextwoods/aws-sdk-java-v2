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

import com.squareup.javapoet.AnnotationSpec;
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
import java.util.List;
import javax.lang.model.element.Modifier;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.codegen.poet.PoetUtils;
import software.amazon.awssdk.codegen.schema.SchemaRuntimeType;
import software.amazon.smithy.model.shapes.OperationShape;
import software.amazon.smithy.model.shapes.ShapeId;

/**
 * B ({@link OperationsShape#CLASSES}, EC2 operation-shape investigation): one top-level class per operation in the
 * model package, like smithy-java's {@code OperationGenerator}, adapted to {@code ApiOperation}'s 9 abstract methods:
 *
 * <pre>{@code
 * public final class DescribeInstancesOperation
 *         implements ApiOperation<DescribeInstancesRequest, DescribeInstancesResponse> {
 *     public static final DescribeInstancesOperation INSTANCE = new DescribeInstancesOperation();
 *     private static final Schema SCHEMA = Schema.createOperation(...);
 *     ...
 *     public TypeRegistry errorRegistry() { return Ec2Operations.ERROR_REGISTRY; }
 *     public List<ShapeId> effectiveAuthSchemes() { return Ec2Operations.AUTH_SIGV4; }
 *     public ApiService service() { return Ec2Operations.SERVICE; }
 * }
 * }</pre>
 *
 * <p>The class loads when the client first reads {@code INSTANCE}. {@code errorSchemas()} builds its list per call, as
 * smithy-java builds {@code List.of(...)} per call.
 */
@SdkInternalApi
final class PerOperationClassSpec {
    private static final ClassName LIST = ClassName.get(List.class);

    private final OperationsClassSpec operations;
    private final OperationShape operation;

    PerOperationClassSpec(OperationsClassSpec operations, OperationShape operation) {
        this.operations = operations;
        this.operation = operation;
    }

    /**
     * @return the class name of an operation's class, {@code <model package>.<Op>Operation}
     */
    static ClassName className(String modelPackage, ShapeId operation) {
        return ClassName.get(modelPackage, operation.getName() + "Operation");
    }

    TypeSpec spec() {
        ClassName className = className(operations.modelPackage(), operation.getId());
        OperationsClassSpec.OperationTypes types = operations.operationTypes(operation);
        TypeName input = types.input();
        TypeName output = types.output();
        AnnotationSpec unchecked = AnnotationSpec.builder(SuppressWarnings.class)
                                                 .addMember("value", "$S", "unchecked")
                                                 .build();
        TypeSpec.Builder type =
            TypeSpec.classBuilder(className)
                    .addAnnotation(PoetUtils.generatedAnnotation())
                    .addAnnotation(SdkInternalApi.class)
                    .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                    .addSuperinterface(types.apiOperationType())
                    .addJavadoc("The $L operation of the $L service.\n", operation.getId().getName(),
                                operations.service().getId());
        type.addField(FieldSpec.builder(className, "INSTANCE", Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                               .addJavadoc("The operation.\n")
                               .initializer("new $T()", className)
                               .build());
        type.addField(FieldSpec.builder(SchemaRuntimeType.SCHEMA, "SCHEMA", Modifier.PRIVATE, Modifier.STATIC,
                                        Modifier.FINAL)
                               .initializer(operations.serviceSchemas().operationSchema(operation.getId()))
                               .build());
        type.addMethod(MethodSpec.constructorBuilder().addModifiers(Modifier.PRIVATE).build());
        type.addMethod(override("inputBuilder", ParameterizedTypeName.get(SchemaRuntimeType.SHAPE_BUILDER, input))
                           .addAnnotation(unchecked)
                           .addStatement("return ($T) $L.shapeBuilder()",
                                         ParameterizedTypeName.get(SchemaRuntimeType.SHAPE_BUILDER, input),
                                         types.inputSchema())
                           .build());
        type.addMethod(override("outputBuilder", ParameterizedTypeName.get(SchemaRuntimeType.SHAPE_BUILDER, output))
                           .addAnnotation(unchecked)
                           .addStatement("return ($T) $L.shapeBuilder()",
                                         ParameterizedTypeName.get(SchemaRuntimeType.SHAPE_BUILDER, output),
                                         types.outputSchema())
                           .build());
        type.addMethod(override("schema", SchemaRuntimeType.SCHEMA).addStatement("return SCHEMA").build());
        type.addMethod(override("inputSchema", SchemaRuntimeType.SCHEMA)
                           .addStatement("return $L", types.inputSchema()).build());
        type.addMethod(override("outputSchema", SchemaRuntimeType.SCHEMA)
                           .addStatement("return $L", types.outputSchema()).build());
        type.addMethod(override("errorRegistry", SchemaRuntimeType.TYPE_REGISTRY)
                           .addStatement("return $L", operations.sharedReference(ErrorRegistrySpec.FIELD, true))
                           .build());
        type.addMethod(errorSchemas());
        String authList = operations.authListName(operation.getId());
        type.addMethod(override("effectiveAuthSchemes", ParameterizedTypeName.get(LIST, SchemaRuntimeType.SHAPE_ID))
                           .addStatement("return $L", authList == null
                                                      ? CodeBlock.of("$T.emptyList()", Collections.class)
                                                      : operations.sharedReference(authList, true))
                           .build());
        type.addMethod(override("service", SchemaRuntimeType.API_SERVICE)
                           .addStatement("return $L",
                                         operations.sharedReference(ServiceSchemasGenerator.SERVICE_FIELD, true))
                           .build());
        return type.build();
    }

    private MethodSpec errorSchemas() {
        MethodSpec.Builder method = override("errorSchemas", ParameterizedTypeName.get(LIST, SchemaRuntimeType.SCHEMA));
        List<String> errors = operations.errorIdConstants(operation);
        if (errors.isEmpty()) {
            return method.addStatement("return $T.emptyList()", Collections.class).build();
        }
        CodeBlock registry = operations.sharedReference(ErrorRegistrySpec.FIELD, true);
        List<CodeBlock> lookups = new ArrayList<>();
        for (String error : errors) {
            lookups.add(CodeBlock.of("$L.getSchema($L)", registry, operations.sharedReference(error, true)));
        }
        return method.addStatement("return $T.unmodifiableList($T.asList($L))", Collections.class, Arrays.class,
                                   CodeBlock.join(lookups, ", "))
                     .build();
    }

    private static MethodSpec.Builder override(String name, TypeName returns) {
        return MethodSpec.methodBuilder(name)
                         .addAnnotation(Override.class)
                         .addModifiers(Modifier.PUBLIC)
                         .returns(returns);
    }
}
