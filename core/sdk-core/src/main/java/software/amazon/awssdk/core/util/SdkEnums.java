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

package software.amazon.awssdk.core.util;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import software.amazon.awssdk.annotations.SdkProtectedApi;
import software.amazon.awssdk.utils.internal.EnumUtils;

/**
 * Code shared by generated service enums instead of being generated into each of them: the construction of the
 * {@code VALUE_MAP} index that the enum's {@code fromValue} reads, and the body of its {@code knownValues}.
 *
 * <p>Each generated enum keeps its own {@code VALUE_MAP} static field and {@code fromValue} body, initialized by
 * {@link #valueMap(Class)}, so {@code fromValue} costs the same as a fully generated one.
 */
@SdkProtectedApi
public final class SdkEnums {
    private SdkEnums() {
    }

    /**
     * The generated {@code knownValues()}: a new, mutable set of every constant except {@code unknown}.
     *
     * @param enumClass the enum class
     * @param unknown the enum's {@code UNKNOWN_TO_SDK_VERSION} constant
     * @param <E> the enum type
     * @return a new {@link EnumSet} of the known constants
     */
    public static <E extends Enum<E>> Set<E> knownValues(Class<E> enumClass, E unknown) {
        Set<E> knownValues = EnumSet.allOf(enumClass);
        knownValues.remove(unknown);
        return knownValues;
    }

    /**
     * The value index a generated enum holds in its {@code VALUE_MAP} field: each constant's {@code toString()} mapped
     * to the constant. Built on every call; the enum keeps the result in its static field.
     *
     * @param enumClass the enum class
     * @param <E> the enum type
     * @return a new map from wire value to constant
     * @throws IllegalArgumentException if two constants have the same {@code toString()}
     */
    @SuppressWarnings("unchecked")
    public static <E extends Enum<E>> Map<String, E> valueMap(Class<E> enumClass) {
        return (Map<String, E>) index(enumClass);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Map<String, ?> index(Class<? extends Enum> type) {
        return EnumUtils.uniqueIndex((Class) type, Object::toString);
    }
}
