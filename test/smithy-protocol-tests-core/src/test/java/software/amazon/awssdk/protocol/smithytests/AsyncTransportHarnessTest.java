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

package software.amazon.awssdk.protocol.smithytests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.client.builder.SdkClientBuilder;
import software.amazon.awssdk.core.exception.SdkServiceException;
import software.amazon.awssdk.protocol.smithytests.EchoClients.EchoAsyncClient;
import software.amazon.awssdk.protocol.smithytests.EchoClients.EchoAsyncClientBuilder;
import software.amazon.awssdk.protocol.smithytests.EchoClients.EchoClient;
import software.amazon.awssdk.protocol.smithytests.EchoClients.EchoClientBuilder;
import software.amazon.awssdk.protocol.smithytests.EchoClients.EchoResponse;

/**
 * Runs the async harness of {@link TransportProtocolTestHarnessFactory#createAsync} against {@link EchoClients}, whose
 * async calls go through the SDK's legacy async request pipeline and the harness's {@code SdkAsyncHttpClient} view.
 */
class AsyncTransportHarnessTest {
    private static final String PROTOCOL = "aws.protocols#restJson1";
    private static final TransportProtocolTestHarnessFactory FACTORY = new TransportProtocolTestHarnessFactory();
    private static final Consumer<SdkClientBuilder<?, ?>> CONFIGURATION =
        b -> b.overrideConfiguration(o -> o.putHeader("X-Configured", "yes"));

    private static AsyncProtocolTestHarness<EchoAsyncClient> harness() {
        return FACTORY.<EchoAsyncClient, EchoAsyncClientBuilder>createAsync(PROTOCOL, EchoAsyncClient::builder,
                                                                            CONFIGURATION);
    }

    @Test
    void captureRequest_returnsTheRequestWithItsWholeBody_withoutWaitingForAResponse() {
        CapturedRequest request = harness().captureRequest(c -> c.echo("hello"), "https://foo.example.com");

        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.host()).isEqualTo("foo.example.com");
        assertThat(request.path()).isEqualTo("/echo");
        assertThat(request.header("X-Configured")).hasValue("yes");
        assertThat(new String(request.body(), StandardCharsets.UTF_8)).isEqualTo("hello");
    }

    @Test
    void captureRequest_fixesTheIdempotencyTokenDuringTheCall() {
        CapturedRequest request = harness().captureRequest(c -> c.echo("x"), "https://example.com");

        assertThat(request.header(EchoClients.TOKEN_HEADER)).hasValue(FixedIdempotencyToken.TOKEN);
    }

    @Test
    void captureRequest_failureBeforeTheSend_propagatesWithoutTheFutureWrappers() {
        assertThatThrownBy(() -> harness().captureRequest(c -> c.echo(null), "https://example.com"))
            .isNotInstanceOf(CompletionException.class)
            .satisfies(e -> assertThat(rootCause(e)).hasMessage("body must not be null"));
    }

    @Test
    void captureRequest_callThatCompletesWithoutSending_failsTheTest() {
        assertThatThrownBy(() -> harness().captureRequest(c -> CompletableFuture.completedFuture(null),
                                                          "https://example.com"))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining(PROTOCOL)
            .hasMessageContaining("without sending a request");
    }

    @Test
    void respondWith_returnsTheValueOfTheFuture() {
        EchoResponse response = harness().respondWith(StubbedResponse.create(200, ProtocolTestValues.mapOf("X-Answer", "42"),
                                                                             "hi".getBytes(StandardCharsets.UTF_8)),
                                                      c -> c.echo("ignored"));

        assertThat(response.body()).isEqualTo("hi".getBytes(StandardCharsets.UTF_8));
        assertThat(response.sdkHttpResponse().firstMatchingHeader("x-answer")).hasValue("42");
    }

    @Test
    void respondWith_failedFuture_throwsTheCauseUnwrapped() {
        StubbedResponse error = StubbedResponse.create(400, Collections.emptyMap(), new byte[0]);

        assertThatThrownBy(() -> harness().respondWith(error, c -> c.echo("x")))
            .isInstanceOfSatisfying(SdkServiceException.class, e -> assertThat(e.statusCode()).isEqualTo(400));
    }

    @Test
    void createAsync_withASyncBuilder_failsOnUse() {
        AsyncProtocolTestHarness<EchoClient> harness =
            FACTORY.<EchoClient, EchoClientBuilder>createAsync(PROTOCOL, EchoClient::builder, CONFIGURATION);

        assertThatThrownBy(() -> harness.captureRequest(c -> CompletableFuture.completedFuture(null), "https://example.com"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("async client builder");
    }

    private static Throwable rootCause(Throwable t) {
        Throwable cause = t;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }
}
