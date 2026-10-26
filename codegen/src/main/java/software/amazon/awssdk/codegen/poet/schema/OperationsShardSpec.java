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
import com.squareup.javapoet.MethodSpec;
import com.squareup.javapoet.TypeSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.lang.model.element.Modifier;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.codegen.poet.PoetUtils;
import software.amazon.smithy.model.shapes.OperationShape;
import software.amazon.smithy.model.shapes.ShapeId;

/**
 * E ({@link OperationsShape#SHARDS}, EC2 operation-shape investigation): A's operation constants split into top-level
 * shard classes {@code <Svc>Operations1}, {@code <Svc>Operations2}, … in the model package, each holding
 * {@link OperationsClassSpec#shardSize()} operations in ShapeId order. A shard's fields keep A's lazy schema suppliers,
 * create their operation schemas inline, and read the shared statics (error registry, service, auth and error IDs)
 * from {@code <Svc>Operations}. Initializing a shard builds only its own operations.
 */
@SdkInternalApi
final class OperationsShardSpec {
    private final OperationsClassSpec operations;

    OperationsShardSpec(OperationsClassSpec operations) {
        this.operations = operations;
    }

    /**
     * @return the class name of shard {@code k} (1-based), {@code <model package>.<Svc>Operations<k>}
     */
    static ClassName className(String modelPackage, String serviceName, int k) {
        return ClassName.get(modelPackage, serviceName + "Operations" + k);
    }

    List<TypeSpec> specs() {
        List<TypeSpec> shards = new ArrayList<>();
        TypeSpec.Builder shard = null;
        int current = 0;
        for (Map.Entry<ShapeId, String> entry : operations.operationFields().entrySet()) {
            int k = operations.shardIndex(entry.getKey());
            if (k != current) {
                if (shard != null) {
                    shards.add(finish(shard));
                }
                shard = TypeSpec.classBuilder(className(operations.modelPackage(), operations.serviceName(), k))
                                .addAnnotation(PoetUtils.generatedAnnotation())
                                .addAnnotation(SdkInternalApi.class)
                                .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                                .addJavadoc("Operations shard $L of the $L service: up to $L operations in shape ID "
                                            + "order, built when the shard is first used.\n", k,
                                            operations.service().getId(), operations.shardSize());
                current = k;
            }
            OperationShape operation = operations.model().expectShape(entry.getKey(), OperationShape.class);
            shard.addField(operations.operationField(operation, entry.getValue(), true));
        }
        if (shard != null) {
            shards.add(finish(shard));
        }
        return shards;
    }

    private static TypeSpec finish(TypeSpec.Builder shard) {
        return shard.addMethod(MethodSpec.constructorBuilder().addModifiers(Modifier.PRIVATE).build()).build();
    }
}
