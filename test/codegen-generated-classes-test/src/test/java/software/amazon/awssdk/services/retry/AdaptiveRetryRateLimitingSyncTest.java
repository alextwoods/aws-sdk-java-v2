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

package software.amazon.awssdk.services.retry;

import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.json.JsonClient;
import software.amazon.awssdk.services.json.JsonClientBuilder;

/**
 * Sync client scenario of {@link BaseAdaptiveRetryRateLimitingTest}.
 */
class AdaptiveRetryRateLimitingSyncTest extends BaseAdaptiveRetryRateLimitingTest {

    @Test
    void staticServerThrottling_sync() throws Exception {
        JsonClientBuilder builder = JsonClient.builder();
        configure(builder);
        JsonClient client = builder.build();

        Callable<Void> c = () -> {
            client.allType(r -> {});
            return null;
        };

        try {
            testStaticServerThrottling(c);
        } finally {
            client.close();
        }
    }
}
