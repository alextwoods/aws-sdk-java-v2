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
 * How {@code <Svc>SchemaIndex} fills its map. Investigation-scoped (EC2 schema cold-start fix): the default,
 * {@link #EAGER}, is the form of design A.17; {@link #WALK} is a prototype selected with the
 * {@code aws.codegen.schemaIndex} system property, which only {@link SchemaCodegen#builderFor} reads.
 */
@SdkInternalApi
public enum SchemaIndexMode {
    /**
     * One {@code put} per schema field, in static initializer methods.
     */
    EAGER("eager"),

    /**
     * The map is built on first use by walking the schemas from the closure roots.
     */
    WALK("walk");

    /**
     * The system property that selects the index mode.
     */
    public static final String PROPERTY = "aws.codegen.schemaIndex";

    private final String propertyValue;

    SchemaIndexMode(String propertyValue) {
        this.propertyValue = propertyValue;
    }

    /**
     * @return the mode named by {@link #PROPERTY} (trimmed, case-insensitive), or {@link #EAGER} when it is absent or
     *     empty
     * @throws SchemaCodegenException if the property names no mode
     */
    public static SchemaIndexMode configured() {
        // CHECKSTYLE:OFF - a codegen-time investigation switch read once by SchemaCodegen.builderFor, not an SDK setting.
        String value = System.getProperty(PROPERTY);
        // CHECKSTYLE:ON
        return CodegenOptions.parse(PROPERTY, value, values(), EAGER, SchemaIndexMode::propertyValue);
    }

    /**
     * @return the property value of this mode, such as {@code walk}
     */
    public String propertyValue() {
        return propertyValue;
    }
}
