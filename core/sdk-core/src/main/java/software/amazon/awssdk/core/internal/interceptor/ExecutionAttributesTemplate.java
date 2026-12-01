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

package software.amazon.awssdk.core.internal.interceptor;

import java.util.Map;
import software.amazon.awssdk.annotations.Immutable;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.core.interceptor.ExecutionAttribute;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;

/**
 * A fixed set of (attribute, value) pairs, captured once from an {@link ExecutionAttributes} and written onto another
 * one with {@link ExecutionAttributes#putAttribute} in a single loop.
 *
 * <p>The pairs are the entries of the source's storage, including attributes put with a {@code null} value, so applying
 * the template has the same effect as repeating the puts that filled the source: every captured attribute is
 * overwritten on the target, and attributes the template does not hold are left alone. The template is meant for
 * attributes with plain storage; an attribute derived from another one is captured as the attribute that holds its
 * value.
 */
@SdkInternalApi
@Immutable
@ThreadSafe
public final class ExecutionAttributesTemplate {
    private final ExecutionAttribute<?>[] attributes;
    private final Object[] values;

    private ExecutionAttributesTemplate(ExecutionAttribute<?>[] attributes, Object[] values) {
        this.attributes = attributes;
        this.values = values;
    }

    /**
     * Returns a template holding the attributes currently stored in {@code source}. Later changes to {@code source} do
     * not affect the template.
     */
    public static ExecutionAttributesTemplate of(ExecutionAttributes source) {
        Map<ExecutionAttribute<?>, Object> entries = source.getAttributes();
        ExecutionAttribute<?>[] attributes = new ExecutionAttribute<?>[entries.size()];
        Object[] values = new Object[entries.size()];
        int i = 0;
        for (Map.Entry<ExecutionAttribute<?>, Object> entry : entries.entrySet()) {
            attributes[i] = entry.getKey();
            values[i] = entry.getValue();
            i++;
        }
        return new ExecutionAttributesTemplate(attributes, values);
    }

    /**
     * Puts every attribute of this template onto {@code target}, replacing any value it already holds for them.
     */
    public void applyTo(ExecutionAttributes target) {
        for (int i = 0; i < attributes.length; i++) {
            put(target, attributes[i], values[i]);
        }
    }

    /**
     * Returns the number of attributes in this template.
     */
    public int size() {
        return attributes.length;
    }

    @SuppressWarnings("unchecked")
    private static <T> void put(ExecutionAttributes target, ExecutionAttribute<T> attribute, Object value) {
        target.putAttribute(attribute, (T) value);
    }
}
