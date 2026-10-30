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

package software.amazon.awssdk.testutils.mock;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.core.SdkPlugin;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.SdkServiceClientConfiguration;
import software.amazon.awssdk.core.async.SdkPublisher;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.client.protocol.ClientProtocol;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;
import software.amazon.awssdk.http.ExecutableHttpRequest;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.async.AsyncExecuteRequest;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.schema.ApiOperation;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.SerializableStruct;
import software.amazon.awssdk.schema.ShapeId;
import software.amazon.awssdk.schema.TraitKey;
import software.amazon.awssdk.testutils.mock.internal.ClientConfigurationAccess;
import software.amazon.awssdk.utils.CompletableFutureUtils;
import software.amazon.awssdk.utils.FunctionalUtils;
import software.amazon.awssdk.utils.IoUtils;
import software.amazon.awssdk.utils.Validate;

/**
 * Mocks a generated client or a dynamic client: calls return queued results instead of sending requests.
 *
 * <p>The plugin replaces the client's HTTP clients ({@code SdkClientOption.SYNC_HTTP_CLIENT} and
 * {@code ASYNC_HTTP_CLIENT}) with placeholders that never open a connection, and adds an execution interceptor after
 * the client's other interceptors. The request pipeline runs unchanged: the client's protocol serializes and the
 * pipeline signs each request, the interceptor picks the mocked result at {@code beforeTransmission}, the placeholder
 * HTTP client returns it as the attempt's response, and the protocol deserializes it. The other interceptors see the
 * mocked response as they would see a real one. The HTTP client configured on the client builder is never called, so no
 * network request is sent.
 *
 * <p>For each attempt the interceptor asks the matchers, in the order they were added, for a {@link MockedResult}; a
 * {@link MockQueue} added with {@link Builder#addQueue} is a matcher that polls the queue. The first non-null result is
 * used:
 * <ul>
 *     <li>an output value, schema-backed Document or modeled exception ({@link MockedResult.Output}) is turned into a
 *     response with the {@link ResponseGenerator} of the client's protocol. Its schema must be the operation's output
 *     or one of its errors; otherwise the call fails with an {@link IllegalStateException} naming the expected and the
 *     queued shape IDs, and the result is still consumed;</li>
 *     <li>a raw response ({@link MockedResult.Response}) is returned unchanged;</li>
 *     <li>an {@link MockedResult.Error} is thrown from {@code beforeTransmission}, before the request would be
 *     sent.</li>
 * </ul>
 * When no matcher returns a result, for example because the queues are empty, the call fails with an
 * {@link IllegalStateException} whose message starts with {@code "Mock queue exhausted"}.
 *
 * <p>A retried attempt consumes another result, as it would send another request. Every attempt's request is recorded,
 * unless {@link Builder#trackRequests(boolean)} turns that off, and can be read with {@link #getRequests()}.
 *
 * <p>Usage:
 * <pre>{@code
 * MockQueue queue = new MockQueue().enqueue(DescribeAlarmsResponse.builder().build());
 * MockPlugin mock = MockPlugin.builder().addQueue(queue).build();
 * CloudWatchClient client = CloudWatchClient.builder().addPlugin(mock).build();
 * client.describeAlarms(); // returns the queued response
 * }</pre>
 *
 * <p>The plugin works only with clients generated with schema-based serialization and with the dynamic client: the
 * interceptor reads the call's {@link SdkExecutionAttribute#API_OPERATION} and
 * {@link SdkExecutionAttribute#CLIENT_PROTOCOL}. A dynamic client runs its plugins once for its synchronous and once
 * for its asynchronous configuration; both serve calls from the same matchers and queues, so synchronous and
 * asynchronous calls consume one queue in call order. Dynamic outputs are documents: enqueue them with
 * {@link MockQueue#enqueueDocument}, and a queued modeled error, such as a {@code DocumentException}, with
 * {@link MockQueue#enqueueError}:
 * <pre>{@code
 * MockQueue queue = new MockQueue();
 * DynamicClient client = DynamicClient.builder().model(model).addPlugin(MockPlugin.builder().addQueue(queue).build())
 *                                     .build();
 * queue.enqueueDocument(client.createStruct(ShapeId.from("ns#GetThingOutput"), Document.of(members)));
 * client.call("GetThing", input); // returns the queued document
 * }</pre>
 *
 * <p>Port of smithy-java {@code MockPlugin}. It does not wrap the client's protocol; the call's input and request are
 * read by the execution interceptor that the plugin adds.
 */
@SdkPublicApi
@ThreadSafe
public final class MockPlugin implements SdkPlugin {
    private static final String INVOCATION_ID_HEADER = "amz-sdk-invocation-id";
    private static final String ATTEMPT_HEADER = "amz-sdk-request";

    private final List<Function<MatcherRequest, MockedResult>> matchers;
    private final List<MockedRequest> requests = Collections.synchronizedList(new ArrayList<>());
    /**
     * The responses the interceptor picked, by attempt, until the placeholder HTTP client returns them.
     */
    private final Map<String, SdkHttpFullResponse> mockedResponses = new ConcurrentHashMap<>();
    private final boolean trackRequests;

    private MockPlugin(Builder builder) {
        this.matchers = Collections.unmodifiableList(new ArrayList<>(builder.matchers));
        this.trackRequests = builder.trackRequests;
    }

    /**
     * Creates a builder.
     *
     * @return the builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Replaces the client's HTTP clients with placeholders, and adds the interceptor that answers each attempt.
     *
     * @param config the configuration of a generated or dynamic client
     * @throws IllegalStateException if {@code config} is not the configuration builder of a generated or dynamic
     *     client
     */
    @Override
    public void configureClient(SdkServiceClientConfiguration.Builder config) {
        SdkClientConfiguration.Builder clientConfiguration = ClientConfigurationAccess.clientConfiguration(config);
        clientConfiguration.option(SdkClientOption.SYNC_HTTP_CLIENT, new PlaceholderHttpClient());
        clientConfiguration.option(SdkClientOption.ASYNC_HTTP_CLIENT, new PlaceholderAsyncHttpClient());
        config.overrideConfiguration(o -> o.addExecutionInterceptor(new MockingInterceptor()));
    }

    /**
     * Returns the requests the plugin received, one per attempt, in the order they were sent.
     *
     * @return a copy of the received requests
     */
    public List<MockedRequest> getRequests() {
        synchronized (requests) {
            return Collections.unmodifiableList(new ArrayList<>(requests));
        }
    }

    /**
     * Clears the received requests.
     */
    public void clearRequests() {
        requests.clear();
    }

    private SdkHttpFullResponse respond(ExecutionAttributes context, SerializableStruct input,
                                        SdkHttpFullRequest request) {
        ApiOperation<?, ?> operation = Validate.notNull(context.getAttribute(SdkExecutionAttribute.API_OPERATION),
                                                        "MockPlugin needs a client generated with schema-based "
                                                        + "serialization: the call has no API_OPERATION");
        if (trackRequests) {
            requests.add(new MockedRequest(input, request));
        }
        MatcherRequest matcherRequest = new MatcherRequest(context, operation, input, request);
        MockedResult result = null;
        for (Function<MatcherRequest, MockedResult> matcher : matchers) {
            result = matcher.apply(matcherRequest);
            if (result != null) {
                break;
            }
        }
        if (result == null) {
            throw new IllegalStateException("Mock queue exhausted: no queued result or matcher for the call to "
                                            + operation.schema().id());
        }
        if (result instanceof MockedResult.Response) {
            return ((MockedResult.Response) result).response();
        }
        if (result instanceof MockedResult.Error) {
            throw MockPlugin.<RuntimeException>sneakyThrow(((MockedResult.Error) result).error());
        }
        return generate(context, operation, (MockedResult.Output) result);
    }

    private static SdkHttpFullResponse generate(ExecutionAttributes context,
                                                ApiOperation<?, ?> operation,
                                                MockedResult.Output output) {
        SerializableStruct value = output.output();
        Schema schema = value.sdkSchema();
        checkSchema(operation, schema.id());
        ResponseGenerator generator = output.generator();
        if (generator == null) {
            ClientProtocol<?, ?> protocol = Validate.notNull(context.getAttribute(SdkExecutionAttribute.CLIENT_PROTOCOL),
                                                             "The call to %s has no CLIENT_PROTOCOL",
                                                             operation.schema().id());
            generator = ResponseGenerator.forProtocol(protocol.id());
        }
        return schema.hasTrait(TraitKey.ERROR_TRAIT) ? generator.generateError(operation, value)
                                                     : generator.generateOutput(operation, value);
    }

    private static void checkSchema(ApiOperation<?, ?> operation, ShapeId queued) {
        List<ShapeId> expected = new ArrayList<>();
        expected.add(operation.outputSchema().id());
        for (Schema error : operation.errorSchemas()) {
            expected.add(error.id());
        }
        if (!expected.contains(queued)) {
            throw new IllegalStateException("Expected one of " + expected + " but queued " + queued);
        }
    }

    /**
     * The request as it would be sent: the signed HTTP request, with the request body when the pipeline exposes it as
     * a content stream (synchronous calls).
     */
    private static SdkHttpFullRequest sentRequest(Context.BeforeTransmission context) {
        SdkHttpRequest request = context.httpRequest();
        SdkHttpFullRequest.Builder sent;
        if (request instanceof SdkHttpFullRequest) {
            sent = ((SdkHttpFullRequest) request).toBuilder();
        } else {
            SdkHttpFullRequest.Builder copy = SdkHttpFullRequest.builder()
                                                                .method(request.method())
                                                                .protocol(request.protocol())
                                                                .host(request.host())
                                                                .port(request.port())
                                                                .encodedPath(request.encodedPath());
            request.forEachRawQueryParameter(copy::putRawQueryParameter);
            request.forEachHeader(copy::putHeader);
            sent = copy;
        }
        context.requestBody().ifPresent(body -> sent.contentStreamProvider(body.contentStreamProvider()));
        return sent.build();
    }

    /**
     * Identifies an attempt by the invocation ID and attempt number headers the request pipeline adds to every request
     * before it is signed, so the placeholder HTTP client finds the response the interceptor picked for it.
     */
    private static String attemptKey(SdkHttpRequest request) {
        return request.firstMatchingHeader(INVOCATION_ID_HEADER).orElse("") + "; "
               + request.firstMatchingHeader(ATTEMPT_HEADER).orElse("");
    }

    private SdkHttpFullResponse takeMockedResponse(SdkHttpRequest request) {
        SdkHttpFullResponse response = mockedResponses.remove(attemptKey(request));
        if (response == null) {
            throw new IllegalStateException("MockPlugin picked no response for the request " + attemptKey(request)
                                            + ": its interceptor did not see the request at beforeTransmission");
        }
        return response;
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> E sneakyThrow(Throwable e) throws E {
        throw (E) e;
    }

    /**
     * Creates a {@link MockPlugin}.
     */
    public static final class Builder {
        private final List<Function<MatcherRequest, MockedResult>> matchers = new ArrayList<>();
        private boolean trackRequests = true;

        private Builder() {
        }

        /**
         * Sets whether the plugin records the requests it receives, for {@link MockPlugin#getRequests()}. Defaults to
         * {@code true}; turn it off to avoid keeping requests in memory, for example in benchmarks.
         *
         * @param trackRequests whether to record requests
         * @return this builder
         */
        public Builder trackRequests(boolean trackRequests) {
            this.trackRequests = trackRequests;
            return this;
        }

        /**
         * Adds a matcher, which mocks the response of a call when it returns a non-null result. When it returns null,
         * the next matcher is asked.
         *
         * @param matcher the matcher
         * @return this builder
         * @throws NullPointerException if {@code matcher} is null
         */
        public Builder addMatcher(Function<MatcherRequest, MockedResult> matcher) {
            matchers.add(Validate.paramNotNull(matcher, "matcher"));
            return this;
        }

        /**
         * Adds a queue of results, as a matcher that polls it. Matchers are asked in the order they were added, so a
         * queue can follow more specific matchers, or another queue that is drained first.
         *
         * @param queue the queue
         * @return this builder
         * @throws NullPointerException if {@code queue} is null
         */
        public Builder addQueue(MockQueue queue) {
            Validate.paramNotNull(queue, "queue");
            matchers.add(request -> queue.poll());
            return this;
        }

        /**
         * Creates the plugin.
         *
         * @return the plugin
         */
        public MockPlugin build() {
            return new MockPlugin(this);
        }
    }

    /**
     * Picks the mocked result of each attempt at {@code beforeTransmission}, for the placeholder HTTP client to return.
     * Added after the client's other interceptors, so it sees the request they modified.
     */
    private final class MockingInterceptor implements ExecutionInterceptor {
        @Override
        public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes executionAttributes) {
            SdkRequest request = context.request();
            SerializableStruct input = request instanceof SerializableStruct ? (SerializableStruct) request : null;
            SdkHttpFullResponse response = respond(executionAttributes, input, sentRequest(context));
            mockedResponses.put(attemptKey(context.httpRequest()), response);
        }
    }

    /**
     * Returns the response the mocking interceptor picked for the attempt, without reading the request or opening a
     * connection.
     */
    private final class PlaceholderHttpClient implements SdkHttpClient {
        @Override
        public ExecutableHttpRequest prepareRequest(HttpExecuteRequest request) {
            SdkHttpRequest httpRequest = request.httpRequest();
            return new ExecutableHttpRequest() {
                @Override
                public HttpExecuteResponse call() {
                    SdkHttpFullResponse response = takeMockedResponse(httpRequest);
                    return HttpExecuteResponse.builder()
                                              .response(response.toBuilder().content(null).build())
                                              .responseBody(response.content().orElse(null))
                                              .build();
                }

                @Override
                public void abort() {
                }
            };
        }

        @Override
        public String clientName() {
            return "MockPlugin";
        }

        @Override
        public void close() {
        }
    }

    /**
     * The asynchronous counterpart of {@link PlaceholderHttpClient}: it publishes the mocked body as one buffer.
     */
    private final class PlaceholderAsyncHttpClient implements SdkAsyncHttpClient {
        @Override
        public CompletableFuture<Void> execute(AsyncExecuteRequest request) {
            try {
                SdkHttpFullResponse response = takeMockedResponse(request.request());
                List<ByteBuffer> body = response.content()
                                                .map(c -> FunctionalUtils.invokeSafely(() -> IoUtils.toByteArray(c)))
                                                .map(bytes -> Collections.singletonList(ByteBuffer.wrap(bytes)))
                                                .orElseGet(Collections::emptyList);
                request.responseHandler().onHeaders(response.toBuilder().content(null).build());
                request.responseHandler().onStream(SdkPublisher.fromIterable(body));
                return CompletableFuture.completedFuture(null);
            } catch (RuntimeException e) {
                request.responseHandler().onError(e);
                return CompletableFutureUtils.failedFuture(e);
            }
        }

        @Override
        public String clientName() {
            return "MockPlugin";
        }

        @Override
        public void close() {
        }
    }
}
