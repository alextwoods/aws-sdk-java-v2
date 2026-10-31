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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.utils.internal.EnumUtils;

class SdkEnumsTest {
    @Test
    void valueMap_matchesTheIndexGeneratedEnumsBuiltThemselves() {
        Map<String, Color> valueMap = SdkEnums.valueMap(Color.class);
        assertThat(valueMap).isEqualTo(EnumUtils.uniqueIndex(Color.class, Object::toString));
        assertThat(valueMap).containsOnlyKeys("red", "dark-blue", "null");
        assertThat(valueMap.get("dark-blue")).isSameAs(Color.BLUE);
        assertThat(valueMap.get("null")).isSameAs(Color.UNKNOWN_TO_SDK_VERSION);
    }

    @Test
    void valueMap_rejectsTwoConstantsWithTheSameValue() {
        assertThatThrownBy(() -> SdkEnums.valueMap(Duplicate.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("red");
    }

    @Test
    void knownValues_returnsANewMutableEnumSetWithoutUnknown() {
        Set<Color> known = SdkEnums.knownValues(Color.class, Color.UNKNOWN_TO_SDK_VERSION);
        assertThat(known).isInstanceOf(EnumSet.class).containsExactly(Color.RED, Color.BLUE);
        known.remove(Color.RED);
        assertThat(SdkEnums.knownValues(Color.class, Color.UNKNOWN_TO_SDK_VERSION))
            .containsExactly(Color.RED, Color.BLUE);
    }

    /**
     * Shaped like a generated enum.
     */
    private enum Color {
        RED("red"),
        BLUE("dark-blue"),
        UNKNOWN_TO_SDK_VERSION(null);

        private final String value;

        Color(String value) {
            this.value = value;
        }

        @Override
        public String toString() {
            return String.valueOf(value);
        }
    }

    private enum Duplicate {
        RED("red"),
        CRIMSON("red");

        private final String value;

        Duplicate(String value) {
            this.value = value;
        }

        @Override
        public String toString() {
            return value;
        }
    }
}
