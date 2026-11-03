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

import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import software.amazon.awssdk.core.client.builder.SdkAsyncClientBuilder;
import software.amazon.awssdk.core.client.builder.SdkClientBuilder;
import software.amazon.awssdk.core.client.builder.SdkDefaultClientBuilder;
import software.amazon.awssdk.utils.Validate;

/**
 * The {@link ProtocolTestHarnessFactory} that generated protocol tests run on: request tests capture the request with a
 * {@link CapturingClientTransport}, response tests are answered by a {@link FixedResponseTransport}. No network
 * connection is opened.
 *
 * <p>For each call the harness builds a fresh client from the generated test's builder and configuration, then sets the
 * endpoint and installs the transport as the client's HTTP client, through an adapter that hands each request to the
 * transport ({@link TransportHttpClients}). The request reaches the transport exactly as the client serialized and
 * signed it.
 *
 * <p>{@code captureRequest} also fixes the idempotency token for the duration of the call
 * ({@link FixedIdempotencyToken}). Clients must be built by an {@link SdkDefaultClientBuilder}, as every generated client
 * is.
 *
 * <p>{@link #createAsync} builds the same harness for async clients: each call waits for the future the client method
 * returns. Its {@code captureRequest} returns once the transport has the request with its whole body, which for an event
 * stream means once the finite event publisher of the test has completed.
 *
 * <p>Register it for a test class path in
 * {@code META-INF/services/software.amazon.awssdk.protocol.smithytests.ProtocolTestHarnessFactory}.
 */
public final class TransportProtocolTestHarnessFactory implements ProtocolTestHarnessFactory {
    /**
     * The endpoint of clients built by {@code respondWith}. Response test cases do not depend on it.
     */
    static final String RESPONSE_ENDPOINT = "https://example.com";

    private static final Duration ASYNC_SEND_TIMEOUT = Duration.ofSeconds(10);

    /**
     * How long the async harness waits for a call: for its request, or for its whole response (every event of an event
     * stream).
     */
    private static final Duration ASYNC_COMPLETION_TIMEOUT = Duration.ofSeconds(10);

    @Override
    public <C, B extends SdkClientBuilder<B, C>> ProtocolTestHarness<C> create(String protocol,
                                                                              Supplier<B> clientBuilder,
                                                                              Consumer<? super B> configuration) {
        return new Harness<>(protocol, clientBuilder, configuration);
    }

    @Override
    public <C, B extends SdkClientBuilder<B, C>> AsyncProtocolTestHarness<C> createAsync(String protocol,
                                                                                        Supplier<B> clientBuilder,
                                                                                        Consumer<? super B> configuration) {
        return new AsyncHarness<>(protocol, clientBuilder, configuration);
    }

    private static final class Harness<C, B extends SdkClientBuilder<B, C>> implements ProtocolTestHarness<C> {
        private final String protocol;
        private final Supplier<B> clientBuilder;
        private final Consumer<? super B> configuration;

        private Harness(String protocol, Supplier<B> clientBuilder, Consumer<? super B> configuration) {
            this.protocol = Validate.paramNotBlank(protocol, "protocol");
            this.clientBuilder = Validate.paramNotNull(clientBuilder, "clientBuilder");
            this.configuration = Validate.paramNotNull(configuration, "configuration");
        }

        @Override
        public CapturedRequest captureRequest(Consumer<? super C> call, String endpoint) {
            Validate.paramNotNull(call, "call");
            Validate.paramNotBlank(endpoint, "endpoint");
            CapturingClientTransport transport = CapturingClientTransport.create();
            try (FixedIdempotencyToken token = FixedIdempotencyToken.install()) {
                B builder = configuredBuilder(endpoint, transport);
                boolean async = builder instanceof SdkAsyncClientBuilder;
                return withClient(builder.build(), client -> {
                    try {
                        call.accept(client);
                    } catch (RuntimeException e) {
                        // RequestCaptured, or the SDK exception wrapping it. Anything thrown before the send propagates.
                        if (!transport.firstRequest().isPresent()) {
                            throw e;
                        }
                    }
                    if (async) {
                        // An async call may send on another thread after it returns its future; wait before the client
                        // is closed.
                        return transport.awaitFirstRequest(ASYNC_SEND_TIMEOUT);
                    }
                    return transport.firstRequest()
                                    .orElseThrow(() -> new AssertionError("The " + protocol + " client sent no request"));
                });
            }
        }

        @Override
        public <T> T respondWith(StubbedResponse response, Function<? super C, ? extends T> call) {
            Validate.paramNotNull(response, "response");
            Validate.paramNotNull(call, "call");
            FixedResponseTransport transport = FixedResponseTransport.create(response);
            return withClient(configuredBuilder(RESPONSE_ENDPOINT, transport).build(), call);
        }

        private B configuredBuilder(String endpoint, ProtocolTestTransport transport) {
            return TransportProtocolTestHarnessFactory.configuredBuilder(clientBuilder, configuration, endpoint, transport);
        }
    }

    private static final class AsyncHarness<C, B extends SdkClientBuilder<B, C>> implements AsyncProtocolTestHarness<C> {
        private final String protocol;
        private final Supplier<B> clientBuilder;
        private final Consumer<? super B> configuration;

        private AsyncHarness(String protocol, Supplier<B> clientBuilder, Consumer<? super B> configuration) {
            this.protocol = Validate.paramNotBlank(protocol, "protocol");
            this.clientBuilder = Validate.paramNotNull(clientBuilder, "clientBuilder");
            this.configuration = Validate.paramNotNull(configuration, "configuration");
        }

        @Override
        public CapturedRequest captureRequest(Function<? super C, ? extends CompletableFuture<?>> call, String endpoint) {
            Validate.paramNotNull(call, "call");
            Validate.paramNotBlank(endpoint, "endpoint");
            CapturingClientTransport transport = CapturingClientTransport.create();
            try (FixedIdempotencyToken token = FixedIdempotencyToken.install()) {
                return withClient(asyncBuilder(endpoint, transport).build(), client -> {
                    CompletableFuture<?> result = Validate.notNull(call.apply(client), "The call returned no future");
                    try {
                        await(CompletableFuture.anyOf(transport.whenFirstRequestSent(), result), "send a request");
                    } catch (RuntimeException e) {
                        // RequestCaptured, or the SDK exception wrapping it. A failure before the send propagates.
                        if (!transport.firstRequest().isPresent()) {
                            throw e;
                        }
                    }
                    Optional<CapturedRequest> request = transport.firstRequest();
                    if (request.isPresent()) {
                        return request.get();
                    }
                    // The call's future completed normally without a send.
                    throw new AssertionError("The " + protocol + " client completed the call without sending a request");
                });
            }
        }

        @Override
        public <T> T respondWith(StubbedResponse response,
                                 Function<? super C, ? extends CompletableFuture<? extends T>> call) {
            Validate.paramNotNull(response, "response");
            Validate.paramNotNull(call, "call");
            FixedResponseTransport transport = FixedResponseTransport.create(response);
            return withClient(asyncBuilder(RESPONSE_ENDPOINT, transport).build(),
                              client -> await(Validate.notNull(call.apply(client), "The call returned no future"),
                                              "complete the call"));
        }

        private B asyncBuilder(String endpoint, ProtocolTestTransport transport) {
            B builder = configuredBuilder(clientBuilder, configuration, endpoint, transport);
            if (!(builder instanceof SdkAsyncClientBuilder)) {
                throw new IllegalArgumentException("The async protocol test harness needs an async client builder, but got "
                                                   + builder.getClass().getName());
            }
            return builder;
        }
    }

    private static <C, B extends SdkClientBuilder<B, C>> B configuredBuilder(Supplier<B> clientBuilder,
                                                                            Consumer<? super B> configuration,
                                                                            String endpoint,
                                                                            ProtocolTestTransport transport) {
        B builder = Validate.notNull(clientBuilder.get(), "The client builder supplier returned null");
        configuration.accept(builder);
        builder.endpointOverride(URI.create(endpoint));
        SdkDefaultClientBuilder<?, ?> sdkBuilder = defaultBuilder(builder);
        if (builder instanceof SdkAsyncClientBuilder) {
            sdkBuilder.httpClient(TransportHttpClients.async(transport));
        } else {
            sdkBuilder.httpClient(TransportHttpClients.sync(transport));
        }
        return builder;
    }

    /**
     * Waits for {@code future} and returns its value. A failure is rethrown as its cause, without the
     * {@link CompletionException} and {@link ExecutionException} wrappers; a checked cause stays wrapped in a
     * {@link CompletionException}.
     *
     * @throws AssertionError if the future does not complete within {@link #ASYNC_COMPLETION_TIMEOUT}
     */
    private static <T> T await(CompletableFuture<? extends T> future, String what) {
        try {
            return future.get(ASYNC_COMPLETION_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new AssertionError("The client did not " + what + " within " + ASYNC_COMPLETION_TIMEOUT, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting for the client to " + what, e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            while ((cause instanceof CompletionException || cause instanceof ExecutionException)
                   && cause.getCause() != null) {
                cause = cause.getCause();
            }
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            throw new CompletionException(cause);
        }
    }

    /**
     * Runs {@code body} with {@code client} and closes the client afterwards, keeping a failure of {@code body} as the
     * primary exception.
     */
    private static <C, T> T withClient(C client, Function<? super C, ? extends T> body) {
        Throwable primary = null;
        try {
            return body.apply(client);
        } catch (Throwable t) {
            primary = t;
            throw t;
        } finally {
            close(client, primary);
        }
    }

    private static void close(Object client, Throwable primary) {
        if (!(client instanceof AutoCloseable)) {
            return;
        }
        try {
            ((AutoCloseable) client).close();
        } catch (Exception e) {
            if (primary != null) {
                primary.addSuppressed(e);
            } else {
                throw new IllegalStateException("Unable to close the protocol test client", e);
            }
        }
    }

    private static SdkDefaultClientBuilder<?, ?> defaultBuilder(Object builder) {
        if (!(builder instanceof SdkDefaultClientBuilder)) {
            throw new IllegalArgumentException("The protocol test harness needs a client builder that extends "
                                               + SdkDefaultClientBuilder.class.getName() + ", but got "
                                               + builder.getClass().getName());
        }
        return (SdkDefaultClientBuilder<?, ?>) builder;
    }
}
