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

import java.time.Duration;
import software.amazon.awssdk.utils.SystemSetting;

/**
 * Reads {@code awssdk.test.shortDurations} (default {@code false}). The {@code dev} Maven profile sets it to {@code true} for
 * every surefire fork; CI never does, so CI always runs the full-length values.
 *
 * <p>Only use this for tests whose duration or volume is the thing under test (load, soak and rate-convergence tests).
 * Tests that are slow because of real sleeps, retry backoff or unnecessary timeouts must be fixed properly instead, so they
 * are fast in CI too. The shortened values must keep the test's assertions meaningful: scale thresholds proportionally and
 * keep every assertion.
 */
public final class TestDurations {
    /**
     * The system property that enables the shortened values. Package-private: a public static field would make this a
     * "pseudo-enum" for the PluralEnumNames checkstyle rule.
     */
    static final String SHORT_DURATIONS_PROPERTY = "awssdk.test.shortDurations";

    private TestDurations() {
    }

    /**
     * @return true if the shortened durations should be used (the property or the {@code AWSSDK_TEST_SHORT_DURATIONS}
     * environment variable is {@code true}).
     */
    public static boolean shortDurations() {
        return ShortDurationsSetting.INSTANCE.getBooleanValueOrThrow();
    }

    /**
     * @return {@code shortened} if {@link #shortDurations()} is true, otherwise {@code fullLength}.
     */
    public static Duration select(Duration fullLength, Duration shortened) {
        return shortDurations() ? shortened : fullLength;
    }

    /**
     * @return {@code shortened} if {@link #shortDurations()} is true, otherwise {@code fullLength}.
     */
    public static int select(int fullLength, int shortened) {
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
