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

package software.amazon.awssdk.utils.async;

import java.time.Duration;
import software.amazon.awssdk.utils.SystemSetting;

/**
 * Package-private copy of {@code software.amazon.awssdk.testutils.TestDurations} in test-utils, which utils cannot depend on
 * (test-utils depends on utils). Keep the two in sync.
 *
 * <p>Reads {@code awssdk.test.shortDurations} (default {@code false}). The {@code dev} Maven profile sets it to {@code true};
 * CI never does. Only use it for tests whose duration or volume is the thing under test, and keep the assertions meaningful
 * with the shortened values.
 */
final class TestDurations {
    static final String SHORT_DURATIONS_PROPERTY = "awssdk.test.shortDurations";

    private TestDurations() {
    }

    static boolean shortDurations() {
        return ShortDurationsSetting.INSTANCE.getBooleanValueOrThrow();
    }

    static Duration select(Duration fullLength, Duration shortened) {
        return shortDurations() ? shortened : fullLength;
    }

    static int select(int fullLength, int shortened) {
        return shortDurations() ? shortened : fullLength;
    }

    private enum ShortDurationsSetting implements SystemSetting {
        INSTANCE;

        @Override
        public String property() {
            return SHORT_DURATIONS_PROPERTY;
        }

        @Override
        public String environmentVariable() {
            return "AWSSDK_TEST_SHORT_DURATIONS";
        }

        @Override
        public String defaultValue() {
            return "false";
        }
    }
}
