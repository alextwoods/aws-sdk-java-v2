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

package software.amazon.awssdk.testutils;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TestDurationsTest {
    private static final Duration FULL = Duration.ofSeconds(5);
    private static final Duration SHORT = Duration.ofMillis(500);

    private String originalValue;

    @BeforeEach
    void saveProperty() {
        originalValue = System.getProperty(TestDurations.SHORT_DURATIONS_PROPERTY);
    }

    @AfterEach
    void restoreProperty() {
        if (originalValue == null) {
            System.clearProperty(TestDurations.SHORT_DURATIONS_PROPERTY);
        } else {
            System.setProperty(TestDurations.SHORT_DURATIONS_PROPERTY, originalValue);
        }
    }

    @Test
    void propertyUnset_usesFullLength() {
        System.clearProperty(TestDurations.SHORT_DURATIONS_PROPERTY);

        assertThat(TestDurations.shortDurations()).isFalse();
        assertThat(TestDurations.select(FULL, SHORT)).isEqualTo(FULL);
        assertThat(TestDurations.select(250, 100)).isEqualTo(250);
    }

    @Test
    void propertyFalse_usesFullLength() {
        System.setProperty(TestDurations.SHORT_DURATIONS_PROPERTY, "false");

        assertThat(TestDurations.shortDurations()).isFalse();
        assertThat(TestDurations.select(FULL, SHORT)).isEqualTo(FULL);
        assertThat(TestDurations.select(250, 100)).isEqualTo(250);
    }

    @Test
    void propertyTrue_usesShortened() {
        System.setProperty(TestDurations.SHORT_DURATIONS_PROPERTY, "true");

        assertThat(TestDurations.shortDurations()).isTrue();
        assertThat(TestDurations.select(FULL, SHORT)).isEqualTo(SHORT);
        assertThat(TestDurations.select(250, 100)).isEqualTo(100);
    }
}
