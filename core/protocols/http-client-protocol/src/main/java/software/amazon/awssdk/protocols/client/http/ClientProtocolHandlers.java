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

package software.amazon.awssdk.protocols.client.http;

import java.net.URI;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.reactivestreams.Publisher;
import software.amazon.awssdk.annotations.SdkProtectedApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.awscore.eventstream.EventStreamAsyncResponseTransformer;
import software.amazon.awssdk.awscore.eventstream.EventStreamResponseHandler;
import software.amazon.awssdk.awscore.eventstream.RestEventStreamAsyncResponseTransformer;
import software.amazon.awssdk.core.ClientEndpointProvider;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.core.async.SdkPublisher;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.client.handler.ClientExecutionParams;
import software.amazon.awssdk.core.client.protocol.ClientProtocol;
import software.amazon.awssdk.core.client.protocol.HttpMessageExchange;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.exception.SdkServiceException;
import software.amazon.awssdk.core.http.HttpResponseHandler;
import software.amazon.awssdk.core.http.MetricCollectingHttpResponseHandler;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;
import software.amazon.awssdk.core.metrics.CoreMetric;
import software.amazon.awssdk.core.protocol.VoidSdkResponse;
import software.amazon.awssdk.core.runtime.transform.Marshaller;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.protocols.client.http.eventstream.AwsEventEncoderFactory;
import software.amazon.awssdk.protocols.client.http.eventstream.AwsEventEncoderFactory.AwsEventEncoder;
import software.amazon.awssdk.protocols.client.http.eventstream.AwsEventFrame;
import software.amazon.awssdk.protocols.client.http.internal.IdempotencyTokens;
import software.amazon.awssdk.schema.ApiOperation;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.SerializableStruct;
import software.amazon.awssdk.schema.ShapeType;
import software.amazon.awssdk.schema.TraitKey;
import software.amazon.awssdk.schema.serde.event.FrameEncoder;
import software.amazon.awssdk.schema.traits.MediaTypeTrait;
import software.amazon.awssdk.utils.FunctionalUtils;
import software.amazon.awssdk.utils.Logger;
import software.amazon.awssdk.utils.StringUtils;
import software.amazon.awssdk.utils.Validate;

/**
 * Adapts a {@link ClientProtocol} that exchanges SDK HTTP messages ({@link HttpMessageExchange}) to the request
 * pipeline's {@link Marshaller} and {@link HttpResponseHandler} interfaces, so that a client generated with
 * schema-based serialization passes the same {@code ClientExecutionParams} to its client handler as a client with
 * generated marshallers: only the marshaller and the response handlers differ. The request pipeline is unchanged.
 *
 * <ul>
 *     <li>{@link #marshaller} fills an unset idempotency token, then serializes the input with
 *     {@link ClientProtocol#serializeRequest} against the client endpoint, as the generated marshallers do. A
 *     {@link Marshaller} does not see the call's execution attributes, so it passes an empty set. For a
 *     streaming blob input with a {@code @mediaType}, it sets that media type as the {@code Content-Type}; generated
 *     code wraps this marshaller in a streaming marshaller that binds the request body. The request pipeline then
 *     applies the resolved endpoint, host prefix, checksums, compression and signing.</li>
 *     <li>{@link #responseHandler} deserializes a successful response with {@link ClientProtocol#deserializeResponse},
 *     then closes the response body. For an {@link HttpClientProtocol}, a deserialization failure is thrown as the
 *     protocol's codec reports it, without the protocol's {@code Unable to unmarshall <operation>} wrapper: the request
 *     pipeline wraps it, as it wraps a failure of a generated unmarshaller. It leaves the connection open when the
 *     operation output has a stream member, for the response transformer. An {@link HttpResponseHandler} receives the
 *     call's execution attributes but not the request that was sent, so this handler and {@link #errorResponseHandler}
 *     pass a null request.</li>
 *     <li>{@link #errorResponseHandler} returns the exception the protocol creates for an error response. The request
 *     pipeline sends a response to the error handler when its status code is not 2xx. An {@link HttpClientProtocol}
 *     creates the exception directly; for any other protocol the handler calls
 *     {@link ClientProtocol#deserializeResponse} and returns the {@link SdkServiceException} it throws.</li>
 *     <li>{@link #executionParams} combines the three for one operation and adds the operation, the protocol and the
 *     operation's error registry to the call's execution attributes
 *     ({@link SdkExecutionAttribute#API_OPERATION}, {@link SdkExecutionAttribute#CLIENT_PROTOCOL},
 *     {@link SdkExecutionAttribute#ERROR_REGISTRY}), where interceptors can read them.</li>
 * </ul>
 *
 * <p>Both response handlers report their duration as the attempt's {@code UnmarshallingDuration} metric, as the legacy
 * protocol factories' handlers do.
 *
 * <p>For an operation with an event stream, the client uses the event stream methods instead, which work only with an
 * {@link HttpClientProtocol} whose event stream encoders and decoders the operation's streams need:
 * <ul>
 *     <li>{@link #eventStreamExecutionParams} is {@link #executionParams} with the response handler of the protocol's
 *     form of event stream output, and {@link #sendsInitialRequestEvent} the {@code initial-request} setting;</li>
 *     <li>{@link #encodeEvents} encodes the caller's input events into the request body;</li>
 *     <li>{@link #eventStreamResponseTransformer} decodes the response's initial response, events and exceptions and
 *     delivers them to the caller's {@link EventStreamResponseHandler}.</li>
 * </ul>
 * For any other protocol they throw an {@link SdkClientException} naming the protocol and the operation; the client
 * reports it to the response handler and through the returned future.
 *
 * <p>A client creates one instance, in its constructor, from the protocol its configuration selects. Instances are
 * immutable and safe to use from multiple threads.
 */
@SdkProtectedApi
@ThreadSafe
public final class ClientProtocolHandlers {
    private static final Logger REQUEST_LOG = Logger.loggerFor("software.amazon.awssdk.request");
    private static final String CONTENT_TYPE = "Content-Type";

    private final ClientProtocol<SdkHttpFullRequest, SdkHttpFullResponse> protocol;
    private final ClientEndpointProvider clientEndpointProvider;

    private ClientProtocolHandlers(ClientProtocol<SdkHttpFullRequest, SdkHttpFullResponse> protocol,
                                   ClientEndpointProvider clientEndpointProvider) {
        this.protocol = protocol;
        this.clientEndpointProvider = clientEndpointProvider;
    }

    /**
     * Creates the handlers of a client.
     *
     * @param protocol the protocol the client serializes requests and deserializes responses with, normally the
     *     configuration's {@link SdkClientOption#CLIENT_PROTOCOL}
     * @param clientConfiguration the client configuration, whose {@link SdkClientOption#CLIENT_ENDPOINT_PROVIDER} gives
     *     the endpoint requests are serialized against
     * @return the handlers
     * @throws NullPointerException if the client configuration or its client endpoint provider is null
     * @throws IllegalStateException if the protocol is null or its {@link ClientProtocol#messageExchange()} is not
     *     {@link HttpMessageExchange#INSTANCE}; the message names the protocol
     */
    @SuppressWarnings("unchecked")
    public static ClientProtocolHandlers create(ClientProtocol<?, ?> protocol, SdkClientConfiguration clientConfiguration) {
        Validate.paramNotNull(clientConfiguration, "clientConfiguration");
        if (protocol == null) {
            throw new IllegalStateException("The client configuration has no SdkClientOption.CLIENT_PROTOCOL");
        }
        if (!HttpMessageExchange.INSTANCE.equals(protocol.messageExchange())) {
            throw new IllegalStateException("The client protocol " + protocol.id() + " (" + protocol + ") exchanges "
                                            + protocol.messageExchange() + ", not " + HttpMessageExchange.INSTANCE);
        }
        ClientEndpointProvider endpointProvider =
            Validate.notNull(clientConfiguration.option(SdkClientOption.CLIENT_ENDPOINT_PROVIDER),
                             "The client configuration has no SdkClientOption.CLIENT_ENDPOINT_PROVIDER");
        return new ClientProtocolHandlers((ClientProtocol<SdkHttpFullRequest, SdkHttpFullResponse>) protocol,
                                          endpointProvider);
    }

    /**
     * @return the client's protocol
     */
    public ClientProtocol<SdkHttpFullRequest, SdkHttpFullResponse> protocol() {
        return protocol;
    }

    /**
     * Returns the execution parameters of a call of an operation: its name, {@link #marshaller},
     * {@link #responseHandler} and {@link #errorResponseHandler}, and the execution attributes
     * {@link SdkExecutionAttribute#API_OPERATION} (the operation), {@link SdkExecutionAttribute#CLIENT_PROTOCOL} (the
     * client's protocol) and {@link SdkExecutionAttribute#ERROR_REGISTRY} (the operation's error registry). The caller
     * adds the input and the rest of the call's parameters.
     *
     * @param operation the operation
     * @param <I> the operation input type
     * @param <O> the operation output type
     * @return new execution parameters
     */
    public <I extends SdkRequest & SerializableStruct, O extends SerializableStruct> ClientExecutionParams<I, O>
        executionParams(ApiOperation<I, O> operation) {
        Validate.paramNotNull(operation, "operation");
        return new ClientExecutionParams<I, O>()
            .withOperationName(operation.name())
            .withMarshaller(marshaller(operation))
            .withResponseHandler(responseHandler(operation))
            .withErrorResponseHandler(errorResponseHandler(operation))
            .putExecutionAttribute(SdkExecutionAttribute.API_OPERATION, operation)
            .putExecutionAttribute(SdkExecutionAttribute.CLIENT_PROTOCOL, protocol)
            .putExecutionAttribute(SdkExecutionAttribute.ERROR_REGISTRY, operation.errorRegistry());
    }

    /**
     * Returns the execution parameters of a call of an operation with an event stream: {@link #executionParams}, with
     * the response handler of the protocol's form of event stream output, and
     * {@link ClientExecutionParams#withInitialRequestEvent} set to {@link #sendsInitialRequestEvent}.
     *
     * <ul>
     *     <li>For a protocol that binds the output's other members to the HTTP response (the HTTP binding protocols), the
     *     handler is {@link #responseHandler}: the HTTP response is the output, and the connection is left open for the
     *     event stream.</li>
     *     <li>For a protocol that {@link HttpClientProtocol#sendsInitialEventMessages() sends initial messages} (the RPC
     *     protocols), the output comes from the {@code initial-response} message, so the handler returns a
     *     {@link VoidSdkResponse}, leaves the connection open, and does not read the body. The request pipeline attaches
     *     the HTTP response to it.</li>
     * </ul>
     *
     * @param operation the operation, which has an input or output event stream
     * @param <I> the operation input type
     * @param <O> the operation output type
     * @return new execution parameters
     * @throws SdkClientException if the client's protocol does not support the operation's event streams
     */
    @SuppressWarnings("unchecked")
    public <I extends SdkRequest & SerializableStruct, O extends SdkResponse & SerializableStruct>
        ClientExecutionParams<I, SdkResponse> eventStreamExecutionParams(ApiOperation<I, O> operation) {
        HttpClientProtocol httpProtocol = eventStreamProtocol(operation);
        HttpResponseHandler<SdkResponse> handler =
            httpProtocol.sendsInitialEventMessages()
            ? timeUnmarshalling(InitialResponseInMessageHandler.INSTANCE)
            : (HttpResponseHandler<SdkResponse>) (HttpResponseHandler<? extends SdkResponse>) responseHandler(operation);
        return new ClientExecutionParams<I, SdkResponse>()
            .withOperationName(operation.name())
            .withMarshaller(marshaller(operation))
            .withResponseHandler(handler)
            .withErrorResponseHandler(errorResponseHandler(operation))
            .withInitialRequestEvent(sendsInitialRequestEvent(httpProtocol, operation))
            .putExecutionAttribute(SdkExecutionAttribute.API_OPERATION, operation)
            .putExecutionAttribute(SdkExecutionAttribute.CLIENT_PROTOCOL, protocol)
            .putExecutionAttribute(SdkExecutionAttribute.ERROR_REGISTRY, operation.errorRegistry());
    }

    /**
     * Returns whether a call of the operation sends its input's other members as an {@code initial-request} message:
     * the operation has an input event stream and the protocol
     * {@link HttpClientProtocol#sendsInitialEventMessages() sends initial messages}. The request pipeline's
     * {@code EventStreamInitialRequestInterceptor} then frames the serialized input as that message.
     *
     * @param operation the operation, which has an input or output event stream
     * @return true if the call sends an {@code initial-request} message
     * @throws SdkClientException if the client's protocol does not support the operation's event streams
     */
    public boolean sendsInitialRequestEvent(ApiOperation<?, ?> operation) {
        return sendsInitialRequestEvent(eventStreamProtocol(operation), operation);
    }

    /**
     * Encodes the caller's input events into the frames of the request body. Each event is encoded as the union member
     * registered for its exact class in the bindings, with the protocol's
     * {@link HttpClientProtocol#inputEventEncoderFactory input event encoder}. An event of a class that is not
     * registered (a subclass of a registered class included) fails the request body with an
     * {@link IllegalArgumentException} listing the registered classes, as earlier SDK clients do.
     *
     * @param operation the operation, which has an input event stream
     * @param bindings the bindings of the input event stream union
     * @param events the caller's events
     * @param <E> the base type of the events
     * @return the encoded frames, one buffer per event
     * @throws SdkClientException if the client's protocol does not support the operation's event streams
     */
    public <E> Publisher<ByteBuffer> encodeEvents(ApiOperation<?, ?> operation, EventStreamBindings<E> bindings,
                                                  Publisher<? extends E> events) {
        Validate.paramNotNull(bindings, "bindings");
        Validate.paramNotNull(events, "events");
        HttpClientProtocol httpProtocol = eventStreamProtocol(operation);
        AwsEventEncoderFactory factory = inputEncoderFactory(httpProtocol, operation);
        AwsEventEncoder encoder = factory.newEventEncoder();
        FrameEncoder<AwsEventFrame> frameEncoder = factory.newFrameEncoder();
        return SdkPublisher.adapt(events).map(event -> {
            String memberName = bindings.memberName(event.getClass());
            if (memberName == null) {
                throw new IllegalArgumentException("Event type should be one of the following types: "
                                                   + bindings.eventClassNames());
            }
            return frameEncoder.encode(encoder.encodeEvent(memberName, (SerializableStruct) event));
        });
    }

    /**
     * Returns the response transformer of a call of an operation with an output event stream. It decodes the
     * {@code initial-response} message (for a protocol that sends initial messages), the events and the exception
     * messages with the protocol's {@link HttpClientProtocol#outputEventDecoderFactory output event decoders}, from
     * the raw messages with their typed headers, and delivers them to {@code responseHandler}. For an HTTP binding
     * protocol, it also passes the output the response handler deserialized to
     * {@link EventStreamResponseHandler#responseReceived}.
     *
     * <p>The transformer is typed {@code AsyncResponseTransformer<SdkResponse, Void>} to match
     * {@link #eventStreamExecutionParams}; for an HTTP binding protocol the response it receives is the operation's
     * output, which that method's response handler creates.
     *
     * @param operation the operation, which has an output event stream
     * @param bindings the bindings of the output event stream union
     * @param responseHandler the caller's response handler
     * @param future completed when the last event has been delivered
     * @param serviceName the service name, reported in exceptions' {@code AwsErrorDetails}
     * @param <O> the operation output type
     * @param <E> the base type of the events
     * @return the response transformer
     * @throws SdkClientException if the client's protocol does not support the operation's event streams
     */
    @SuppressWarnings("unchecked")
    public <O extends SdkResponse & SerializableStruct, E> AsyncResponseTransformer<SdkResponse, Void>
        eventStreamResponseTransformer(ApiOperation<?, O> operation, EventStreamBindings<E> bindings,
                                       EventStreamResponseHandler<O, E> responseHandler,
                                       CompletableFuture<Void> future, String serviceName) {
        Validate.paramNotNull(bindings, "bindings");
        HttpClientProtocol httpProtocol = eventStreamProtocol(operation);
        if (!HttpClientProtocol.isEventStream(operation.outputStreamMember())) {
            throw new IllegalArgumentException("The operation " + operation.name() + " has no output event stream");
        }
        SchemaEventStreamMessageDecoder<O, E> decoder =
            new SchemaEventStreamMessageDecoder<>(httpProtocol, operation, bindings);
        EventStreamAsyncResponseTransformer<O, E> transformer =
            EventStreamAsyncResponseTransformer.<O, E>builder()
                                               .eventStreamResponseHandler(responseHandler)
                                               .messageDecoder(decoder)
                                               .future(future)
                                               .serviceName(serviceName)
                                               .build();
        if (httpProtocol.sendsInitialEventMessages()) {
            return transformer;
        }
        // The pipeline passes the output that eventStreamExecutionParams' response handler creates, an O.
        AsyncResponseTransformer<?, Void> rest =
            RestEventStreamAsyncResponseTransformer.<O, E>builder()
                                                   .eventStreamAsyncResponseTransformer(transformer)
                                                   .eventStreamResponseHandler(responseHandler)
                                                   .build();
        return (AsyncResponseTransformer<SdkResponse, Void>) rest;
    }

    /**
     * Returns the client's protocol as an {@link HttpClientProtocol} that supports the operation's event streams: it
     * creates the encoder factory of an input event stream and the decoder factory of an output event stream.
     */
    private HttpClientProtocol eventStreamProtocol(ApiOperation<?, ?> operation) {
        Validate.paramNotNull(operation, "operation");
        if (!(protocol instanceof HttpClientProtocol)) {
            throw unsupportedEventStreams(operation);
        }
        HttpClientProtocol httpProtocol = (HttpClientProtocol) protocol;
        if (HttpClientProtocol.isEventStream(operation.inputStreamMember())) {
            inputEncoderFactory(httpProtocol, operation);
        }
        if (HttpClientProtocol.isEventStream(operation.outputStreamMember())) {
            unsupportedAsClientFailure(operation, () -> httpProtocol.outputEventDecoderFactory(operation));
        }
        return httpProtocol;
    }

    private AwsEventEncoderFactory inputEncoderFactory(HttpClientProtocol httpProtocol, ApiOperation<?, ?> operation) {
        return unsupportedAsClientFailure(operation, () -> httpProtocol.inputEventEncoderFactory(operation));
    }

    /**
     * The protocol's event stream factories throw {@link UnsupportedOperationException} for a protocol without event
     * streams, such as awsQuery; the call fails with a client exception naming the protocol and the operation instead.
     */
    private <T> T unsupportedAsClientFailure(ApiOperation<?, ?> operation, Supplier<T> factory) {
        try {
            return factory.get();
        } catch (UnsupportedOperationException e) {
            throw SdkClientException.builder()
                                    .message(unsupportedEventStreamsMessage(operation))
                                    .cause(e)
                                    .build();
        }
    }

    private static boolean sendsInitialRequestEvent(HttpClientProtocol httpProtocol, ApiOperation<?, ?> operation) {
        return HttpClientProtocol.isEventStream(operation.inputStreamMember()) && httpProtocol.sendsInitialEventMessages();
    }

    private SdkClientException unsupportedEventStreams(ApiOperation<?, ?> operation) {
        return SdkClientException.create(unsupportedEventStreamsMessage(operation));
    }

    private String unsupportedEventStreamsMessage(ApiOperation<?, ?> operation) {
        return "The client protocol " + protocol.id() + " does not support event streams, which " + operation.name()
               + " uses";
    }

    /**
     * Returns the marshaller of an operation. Each call of the marshaller logs the protocol and operation shape IDs at
     * DEBUG level on the {@code software.amazon.awssdk.request} logger, without member values.
     *
     * @param operation the operation
     * @param <I> the operation input type
     * @param <O> the operation output type
     * @return a marshaller that serializes the operation input with the client's protocol
     */
    public <I extends SerializableStruct, O extends SerializableStruct> Marshaller<I> marshaller(
        ApiOperation<I, O> operation) {
        Validate.paramNotNull(operation, "operation");
        return input -> serialize(operation, input);
    }

    /**
     * Returns the success response handler of an operation.
     *
     * @param operation the operation
     * @param <O> the operation output type
     * @return a handler that deserializes the operation output with the client's protocol
     */
    public <O extends SerializableStruct> HttpResponseHandler<O> responseHandler(ApiOperation<?, O> operation) {
        Validate.paramNotNull(operation, "operation");
        boolean streamingOutput = operation.outputStreamMember() != null;
        return timeUnmarshalling(new HttpResponseHandler<O>() {
            @Override
            public O handle(SdkHttpFullResponse response, ExecutionAttributes executionAttributes) {
                try {
                    if (protocol instanceof HttpClientProtocol) {
                        // The request pipeline wraps a deserialization failure, so the protocol does not wrap it too.
                        return ((HttpClientProtocol) protocol).deserializeResponseUnwrapped(
                            operation, executionAttributes, operation.errorRegistry(), null, response);
                    }
                    return protocol.deserializeResponse(operation, executionAttributes, operation.errorRegistry(), null,
                                                        response);
                } finally {
                    if (!streamingOutput) {
                        // As the response handlers of the legacy protocol factories do: closing a body that validates
                        // the x-amz-crc32 checksum checks it, and a mismatch fails the call.
                        response.content().ifPresent(content -> FunctionalUtils.invokeSafely(content::close));
                    }
                }
            }

            @Override
            public boolean needsConnectionLeftOpen() {
                return streamingOutput;
            }
        });
    }

    /**
     * Returns the error response handler of an operation.
     *
     * @param operation the operation
     * @return a handler that returns the modeled exception of an error response, or the service's base exception when
     *     the error is not in the operation's error registry
     */
    public HttpResponseHandler<SdkServiceException> errorResponseHandler(ApiOperation<?, ?> operation) {
        Validate.paramNotNull(operation, "operation");
        if (protocol instanceof HttpClientProtocol) {
            HttpClientProtocol httpProtocol = (HttpClientProtocol) protocol;
            return timeUnmarshalling((response, executionAttributes) ->
                httpProtocol.createError(operation, executionAttributes, operation.errorRegistry(), null, response));
        }
        return timeUnmarshalling((response, executionAttributes) ->
            deserializeError(operation, executionAttributes, response));
    }

    /**
     * Reports the handler's duration as the attempt's {@link CoreMetric#UNMARSHALLING_DURATION}, as the legacy protocol
     * factories do for their response and error handlers.
     */
    private static <T> HttpResponseHandler<T> timeUnmarshalling(HttpResponseHandler<T> handler) {
        return MetricCollectingHttpResponseHandler.create(CoreMetric.UNMARSHALLING_DURATION, handler);
    }

    /**
     * The response handler of an RPC event stream call: the output is in the {@code initial-response} message, which
     * the response transformer decodes, so the HTTP response is a {@link VoidSdkResponse} and its body, the event
     * stream, is left unread.
     */
    private static final class InitialResponseInMessageHandler implements HttpResponseHandler<SdkResponse> {
        private static final InitialResponseInMessageHandler INSTANCE = new InitialResponseInMessageHandler();

        @Override
        public SdkResponse handle(SdkHttpFullResponse response, ExecutionAttributes executionAttributes) {
            return VoidSdkResponse.builder().build();
        }

        @Override
        public boolean needsConnectionLeftOpen() {
            return true;
        }
    }

    private SdkServiceException deserializeError(ApiOperation<?, ?> operation, ExecutionAttributes executionAttributes,
                                                 SdkHttpFullResponse response) {
        try {
            protocol.deserializeResponse(operation, executionAttributes, operation.errorRegistry(), null, response);
        } catch (SdkServiceException e) {
            return e;
        }
        throw SdkClientException.create("Protocol " + protocol.id() + " returned an output instead of an error for "
                                        + operation.schema().id() + " with status code " + response.statusCode());
    }

    @SuppressWarnings("unchecked")
    private <I extends SerializableStruct, O extends SerializableStruct> SdkHttpFullRequest serialize(
        ApiOperation<I, O> operation, I input) {
        // Only the two shape IDs are logged, never input values.
        REQUEST_LOG.debug(() -> "Using protocol " + protocol.id() + " for operation " + operation.schema().id());
        I filled = (I) IdempotencyTokens.fill(operation, input);
        URI endpoint = clientEndpointProvider.clientEndpoint();
        SdkHttpFullRequest request = protocol.serializeRequest(operation, filled, new ExecutionAttributes(), endpoint);
        return withStreamingBlobMediaType(operation, request);
    }

    /**
     * The client protocol leaves a streaming blob payload, and its {@code Content-Type}, to the streaming marshaller
     * that wraps this marshaller and binds the caller's request body. That marshaller uses the request body's content
     * type when the request has none; the member's {@code @mediaType}, when it has one, comes first.
     */
    private static SdkHttpFullRequest withStreamingBlobMediaType(ApiOperation<?, ?> operation, SdkHttpFullRequest request) {
        Schema streamMember = operation.inputStreamMember();
        if (streamMember == null || streamMember.type() != ShapeType.BLOB
            || StringUtils.isNotBlank(request.firstMatchingHeader(CONTENT_TYPE).orElse(null))) {
            return request;
        }
        MediaTypeTrait mediaType = streamMember.getTrait(TraitKey.MEDIA_TYPE_TRAIT);
        if (mediaType == null) {
            return request;
        }
        return request.toBuilder().putHeader(CONTENT_TYPE, mediaType.getValue()).build();
    }
}
