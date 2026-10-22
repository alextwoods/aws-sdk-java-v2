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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import org.junit.Test;
import software.amazon.awssdk.http.nio.netty.internal.http2.PingFailedException;

/**
 * Testing the scenario where the server never acks PING, with the default and an explicit ping period.
 */
public class PingTimeoutTest extends BasePingTimeoutTest {

    @Test
    public void pingHealthCheck_null_shouldThrowExceptionAfter5Sec() {
        Instant a = Instant.now();
        assertThatThrownBy(() -> makeRequest(null).join())
            .hasMessageContaining("An error occurred on the connection")
            .hasCauseInstanceOf(IOException.class)
            .hasRootCauseInstanceOf(PingFailedException.class);
        assertThat(Duration.between(a, Instant.now())).isBetween(Duration.ofSeconds(5), Duration.ofSeconds(7));
    }

    @Test
    public void pingHealthCheck_1sec_shouldThrowExceptionAfter1Sec() {
        Instant a = Instant.now();
        assertThatThrownBy(() -> makeRequest(Duration.ofSeconds(1)).join()).hasCauseInstanceOf(IOException.class)
                                                                           .hasMessageContaining("An error occurred on the connection")
                                                                           .hasRootCauseInstanceOf(PingFailedException.class);
        assertThat(Duration.between(a, Instant.now())).isBetween(Duration.ofSeconds(1), Duration.ofSeconds(3));
    }
}
