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

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.codegen.schema.SchemaCodegenException;

/**
 * Parses the values of the schema layout system properties ({@link SchemaLayout}, {@link SchemaClassRefs},
 * {@link SchemaIndexMode}).
 */
@SdkInternalApi
final class CodegenOptions {
    private CodegenOptions() {
    }

    /**
     * @param property the system property name, for the error message
     * @param value the property value, or null
     * @param options the allowed options
     * @param defaultOption the option of an absent or empty value
     * @param propertyValue the property value of an option
     * @return the option whose property value equals the trimmed value, ignoring case
     * @throws SchemaCodegenException naming the property, the value and the allowed values if no option matches
     */
    static <T> T parse(String property, String value, T[] options, T defaultOption, Function<T, String> propertyValue) {
        if (value == null || value.trim().isEmpty()) {
            return defaultOption;
        }
        List<String> allowed = new ArrayList<>(options.length);
        for (T option : options) {
            if (propertyValue.apply(option).equalsIgnoreCase(value.trim())) {
                return option;
            }
            allowed.add(propertyValue.apply(option));
        }
        throw new SchemaCodegenException("Invalid value of " + property + ": \"" + value + "\". Allowed values: "
                                         + allowed);
    }
}
