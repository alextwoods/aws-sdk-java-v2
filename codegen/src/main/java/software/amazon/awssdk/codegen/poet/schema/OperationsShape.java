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

import java.util.Arrays;
import java.util.Locale;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.codegen.schema.SchemaCodegenException;

/**
 * How {@code <Svc>Operations} holds a service's operations. Investigation-scoped (EC2 operation-shape investigation):
 * the default, {@link #CONSTANTS}, is the shape of design A.18; the others are prototypes selected with the
 * {@code aws.codegen.operationsShape} system property, which only {@link SchemaCodegen#builderFor} reads.
 */
@SdkInternalApi
public enum OperationsShape {
    /**
     * A: one {@code public static final ApiOperation} field per operation on {@code <Svc>Operations}, with lazy schema
     * suppliers, and the operation schemas in {@code <Svc>ServiceSchemas}.
     */
    CONSTANTS,

    /**
     * B: one top-level {@code <Op>Operation implements ApiOperation} class per operation in the model package, with a
     * singleton {@code INSTANCE}.
     */
    CLASSES,

    /**
     * C: one nested holder class per operation in {@code <Svc>Operations}, with an {@code OPERATION} field built with
     * eager schemas.
     */
    HOLDERS,

    /**
     * D: one lazy accessor method per operation on {@code <Svc>Operations}, with double-checked locking.
     */
    ACCESSORS,

    /**
     * E: A's constants split into top-level shard classes {@code <Svc>Operations1}, {@code <Svc>Operations2}, … of a
     * fixed number of operations each.
     */
    SHARDS;

    /**
     * The system property that selects the shape.
     */
    public static final String PROPERTY = "aws.codegen.operationsShape";

    /**
     * The system property that sets the number of operations per shard of {@link #SHARDS}.
     */
    public static final String SHARD_SIZE_PROPERTY = "aws.codegen.operationsShardSize";

    /**
     * The default number of operations per shard.
     */
    public static final int DEFAULT_SHARD_SIZE = 64;

    static final int MAX_SHARD_SIZE = 1024;

    /**
     * @return the shape named by {@link #PROPERTY} (case-insensitive), or {@link #CONSTANTS} when it is absent or empty
     * @throws SchemaCodegenException if the property names no shape
     */
    public static OperationsShape configured() {
        // CHECKSTYLE:OFF - a codegen-time investigation switch read once by SchemaCodegen.builderFor, not an SDK setting.
        String value = System.getProperty(PROPERTY);
        // CHECKSTYLE:ON
        if (value == null || value.trim().isEmpty()) {
            return CONSTANTS;
        }
        for (OperationsShape shape : values()) {
            if (shape.name().equalsIgnoreCase(value.trim())) {
                return shape;
            }
        }
        throw new SchemaCodegenException("Invalid value of " + PROPERTY + ": \"" + value + "\". Allowed values: "
                                         + Arrays.toString(propertyValues()));
    }

    /**
     * @return the shard size named by {@link #SHARD_SIZE_PROPERTY}, or {@link #DEFAULT_SHARD_SIZE} when it is absent
     * @throws SchemaCodegenException if the property is not an integer from 1 to 1,024
     */
    public static int configuredShardSize() {
        // CHECKSTYLE:OFF - a codegen-time investigation switch read once by SchemaCodegen.builderFor, not an SDK setting.
        String value = System.getProperty(SHARD_SIZE_PROPERTY);
        // CHECKSTYLE:ON
        if (value == null || value.trim().isEmpty()) {
            return DEFAULT_SHARD_SIZE;
        }
        try {
            int size = Integer.parseInt(value.trim());
            if (size >= 1 && size <= MAX_SHARD_SIZE) {
                return size;
            }
        } catch (NumberFormatException e) {
            // reported below
        }
        throw new SchemaCodegenException("Invalid value of " + SHARD_SIZE_PROPERTY + ": \"" + value
                                         + "\". Allowed values: integers from 1 to " + MAX_SHARD_SIZE);
    }

    /**
     * @return the property value of this shape, such as {@code constants}
     */
    public String propertyValue() {
        return name().toLowerCase(Locale.ROOT);
    }

    private static String[] propertyValues() {
        OperationsShape[] shapes = values();
        String[] names = new String[shapes.length];
        for (int i = 0; i < shapes.length; i++) {
            names[i] = shapes[i].propertyValue();
        }
        return names;
    }
}
