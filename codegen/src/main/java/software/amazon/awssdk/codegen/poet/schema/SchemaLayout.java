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

import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.codegen.schema.SchemaCodegenException;

/**
 * Where a service's schema fields live, and so how they reference the generated classes. The default is
 * {@link #SHAPE_LOCAL} (the cold-start fix); {@link #PARTITIONS}, the layout of design A.17, is the rollback, selected
 * with the {@code aws.codegen.schemaLayout} system property, which only {@link SchemaCodegen#builderFor} reads.
 * Types-only generation ({@link SchemaCodegen.Builder#typesOnly}) always uses {@link #PARTITIONS}, because it has no
 * model classes to host schemas.
 */
@SdkInternalApi
public enum SchemaLayout {
    /**
     * Every schema field in the {@code <Svc>Schemas}, {@code <Svc>Schemas1}, … partition classes, with eager method
     * references and class literals to the model and enum classes.
     */
    PARTITIONS("partitions"),

    /**
     * Each structure's schema in its model class, containers hosted by their anchor's owner, recursive components and
     * class-less structures in {@code <Svc>SchemaHolders}, and the rest in leaf partitions, whose enums resolve their
     * enum classes on first use ({@link SchemaOwners}).
     */
    SHAPE_LOCAL("shapeLocal");

    /**
     * The system property that selects the layout.
     */
    public static final String PROPERTY = "aws.codegen.schemaLayout";

    private final String propertyValue;

    SchemaLayout(String propertyValue) {
        this.propertyValue = propertyValue;
    }

    /**
     * @return the layout named by {@link #PROPERTY} (trimmed, case-insensitive), or {@link #SHAPE_LOCAL} when it is
     *     absent or empty
     * @throws SchemaCodegenException if the property names no layout
     */
    public static SchemaLayout configured() {
        // CHECKSTYLE:OFF - a codegen-time rollback switch read once by SchemaCodegen.builderFor, not an SDK setting.
        String value = System.getProperty(PROPERTY);
        // CHECKSTYLE:ON
        return CodegenOptions.parse(PROPERTY, value, values(), SHAPE_LOCAL, SchemaLayout::propertyValue);
    }

    /**
     * @return the property value of this layout, such as {@code shapeLocal}
     */
    public String propertyValue() {
        return propertyValue;
    }
}
