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

/**
 * The schema layout arms of the EC2 schema cold-start fix (design 2.1), as builder settings: tests set the builder
 * fields and never a system property.
 */
enum LayoutArm {
    /** partitions/eager: today's output. */
    P(SchemaLayout.PARTITIONS, SchemaClassRefs.EAGER),
    /** partitions/switch. */
    S(SchemaLayout.PARTITIONS, SchemaClassRefs.SWITCH),
    /** partitions/lazy. */
    SC(SchemaLayout.PARTITIONS, SchemaClassRefs.LAZY),
    /** shapeLocal/eager. */
    H(SchemaLayout.SHAPE_LOCAL, SchemaClassRefs.EAGER),
    /** shapeLocal/lazy. */
    HL(SchemaLayout.SHAPE_LOCAL, SchemaClassRefs.LAZY);

    private final SchemaLayout layout;
    private final SchemaClassRefs classRefs;

    LayoutArm(SchemaLayout layout, SchemaClassRefs classRefs) {
        this.layout = layout;
        this.classRefs = classRefs;
    }

    SchemaLayout layout() {
        return layout;
    }

    SchemaClassRefs classRefs() {
        return classRefs;
    }

    /**
     * @return the builder with this arm's layout and class references, and the eager index
     */
    SchemaCodegen.Builder configure(SchemaCodegen.Builder builder) {
        return configure(builder, SchemaIndexMode.EAGER);
    }

    /**
     * @return the builder with this arm's layout and class references, and the given index mode
     */
    SchemaCodegen.Builder configure(SchemaCodegen.Builder builder, SchemaIndexMode indexMode) {
        return builder.schemaLayout(layout).schemaClassRefs(classRefs).schemaIndexMode(indexMode);
    }
}
