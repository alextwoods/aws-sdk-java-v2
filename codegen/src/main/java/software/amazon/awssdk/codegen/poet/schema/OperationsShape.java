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

import java.util.Locale;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.codegen.schema.SchemaCodegenException;

/**
 * How {@code <Svc>Operations} holds a service's operations. The default is {@link #ACCESSORS} (the cold-start fix);
 * {@link #CONSTANTS}, the shape of design A.18, is the rollback, selected with the {@code aws.codegen.operationsShape}
 * system property, which only {@link SchemaCodegen#builderFor} reads.
 */
@SdkInternalApi
public enum OperationsShape {
    /**
     * A: one {@code public static final ApiOperation} field per operation on {@code <Svc>Operations}, with lazy schema
     * suppliers, and the operation schemas in {@code <Svc>ServiceSchemas}.
     */
    CONSTANTS,

    /**
     * D: one lazy accessor method per operation on {@code <Svc>Operations}, with double-checked locking.
     */
    ACCESSORS;

    /**
     * The system property that selects the shape.
     */
    public static final String PROPERTY = "aws.codegen.operationsShape";

    /**
     * @return the shape named by {@link #PROPERTY} (trimmed, case-insensitive), or {@link #ACCESSORS} when it is absent
     *     or empty
     * @throws SchemaCodegenException if the property names no shape
     */
    public static OperationsShape configured() {
        // CHECKSTYLE:OFF - a codegen-time rollback switch read once by SchemaCodegen.builderFor, not an SDK setting.
        String value = System.getProperty(PROPERTY);
        // CHECKSTYLE:ON
        return CodegenOptions.parse(PROPERTY, value, values(), ACCESSORS, OperationsShape::propertyValue);
    }

    /**
     * @return the property value of this shape, such as {@code constants}
     */
    public String propertyValue() {
        return name().toLowerCase(Locale.ROOT);
    }
}
