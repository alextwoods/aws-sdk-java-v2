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

package software.amazon.awssdk.http.nio.netty.fault;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.Test;

/**
 * Testing the scenario where the server never acks PING, with the ping health check disabled.
 */
public class PingTimeoutDisabledTest extends BasePingTimeoutTest {

    @Test
    public void pingHealthCheck_0_disabled_shouldNotThrowException() throws Exception {
        expected.expect(TimeoutException.class);
        CompletableFuture<Void> requestFuture = makeRequest(Duration.ofMillis(0));
        try {
            // Longer than the 5 s default ping period, which would fail the request if "disabled" were ignored.
            requestFuture.get(6, TimeUnit.SECONDS);
        } finally {
            assertThat(requestFuture.isDone()).isFalse();
        }
    }
}
