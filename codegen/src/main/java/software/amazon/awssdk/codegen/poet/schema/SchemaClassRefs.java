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

// CHECKSTYLE:OFF - PluralEnumNames: named after its system property, aws.codegen.schemaClassRefs (design 2.1).
/**
 * How schema partitions reference the generated model and enum classes. Investigation-scoped (EC2 schema cold-start
 * fix): the default, {@link #EAGER}, is the form of design A.17; the others are prototypes selected with the
 * {@code aws.codegen.schemaClassRefs} system property, which only {@link SchemaCodegen#builderFor} reads.
 */
@SdkInternalApi
public enum SchemaClassRefs {
    // CHECKSTYLE:ON
    /**
     * {@code .builderSupplier(X::newShapeBuilder).shapeClass(X.class)}, and {@code X.class} for enums.
     */
    EAGER("eager"),

    /**
     * {@code .builderSupplier(new Shapes(i)).shapeClass(X.class)}: a switch-based builder supplier per partition, so
     * initializing a partition links no model class. Enums keep {@code X.class}.
     */
    SWITCH("switch"),

    /**
     * {@code .builderSupplier(new Shapes(i))} with no class literal, and
     * {@code Schema.createEnumWithClassSupplier(…, new Shapes(j), …)} for enums: the {@code Shapes} class also supplies
     * the class on first request, so initializing a partition loads no model class.
     */
    LAZY("lazy");

    /**
     * The system property that selects the class references.
     */
    public static final String PROPERTY = "aws.codegen.schemaClassRefs";

    private final String propertyValue;

    SchemaClassRefs(String propertyValue) {
        this.propertyValue = propertyValue;
    }

    /**
     * @return the option named by {@link #PROPERTY} (trimmed, case-insensitive), or {@link #EAGER} when it is absent or
     *     empty
     * @throws SchemaCodegenException if the property names no option
     */
    public static SchemaClassRefs configured() {
        // CHECKSTYLE:OFF - a codegen-time investigation switch read once by SchemaCodegen.builderFor, not an SDK setting.
        String value = System.getProperty(PROPERTY);
        // CHECKSTYLE:ON
        return CodegenOptions.parse(PROPERTY, value, values(), EAGER, SchemaClassRefs::propertyValue);
    }

    /**
     * @return the property value of this option, such as {@code switch}
     */
    public String propertyValue() {
        return propertyValue;
    }
}
