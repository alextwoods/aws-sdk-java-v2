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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static software.amazon.awssdk.protocols.client.http.EventStreamShapes.CHAT;
import static software.amazon.awssdk.protocols.client.http.EventStreamShapes.LISTEN;
import static software.amazon.awssdk.protocols.client.http.EventStreamShapes.SEND;
import static software.amazon.awssdk.protocols.client.http.EventStreamShapes.UNKNOWN;
import static software.amazon.awssdk.protocols.client.http.EventStreamShapes.values;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.reactivestreams.Publisher;
import software.amazon.awssdk.awscore.client.handler.AwsClientHandlerUtils;
import software.amazon.awssdk.awscore.eventstream.EventStreamAsyncResponseTransformer;
import software.amazon.awssdk.awscore.eventstream.EventStreamResponseHandler;
import software.amazon.awssdk.awscore.eventstream.RestEventStreamAsyncResponseTransformer;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.codecs.commons.Codec;
import software.amazon.awssdk.codecs.json.JsonCodec;
import software.amazon.awssdk.codecs.json.JsonSettings;
import software.amazon.awssdk.core.ClientEndpointProvider;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.core.async.SdkPublisher;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.client.handler.ClientExecutionParams;
import software.amazon.awssdk.core.client.protocol.ClientProtocol;
import software.amazon.awssdk.core.client.protocol.HttpMessageExchange;
import software.amazon.awssdk.core.client.protocol.MessageExchange;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.exception.SdkServiceException;
import software.amazon.awssdk.core.http.HttpResponseHandler;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;
import software.amazon.awssdk.core.protocol.VoidSdkResponse;
import software.amazon.awssdk.endpoints.Endpoint;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.eventstream.MessageDecoder;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.protocols.client.http.EventStreamShapes.ChatError;
import software.amazon.awssdk.protocols.client.http.EventStreamShapes.ChatEvent;
import software.amazon.awssdk.protocols.client.http.EventStreamShapes.ChatRequest;
import software.amazon.awssdk.protocols.client.http.EventStreamShapes.ChatResponse;
import software.amazon.awssdk.protocols.client.http.EventStreamShapes.ChatServiceException;
import software.amazon.awssdk.protocols.client.http.EventStreamShapes.NoteEvent;
import software.amazon.awssdk.protocols.client.http.EventStreamShapes.SpecialStartedEvent;
import software.amazon.awssdk.protocols.client.http.EventStreamShapes.StartedEvent;
import software.amazon.awssdk.protocols.client.http.eventstream.AwsEventDecoderFactory;
import software.amazon.awssdk.protocols.client.http.eventstream.AwsEventEncoderFactory;
import software.amazon.awssdk.schema.ApiOperation;
import software.amazon.awssdk.schema.SerializableStruct;
import software.amazon.awssdk.schema.ShapeBuilder;
import software.amazon.awssdk.schema.ShapeId;
import software.amazon.awssdk.schema.serde.TypeRegistry;
import software.amazon.awssdk.schema.traits.AwsJson1_1Trait;
import software.amazon.awssdk.schema.traits.RestJson1Trait;
import software.amazon.awssdk.schema.traits.Rpcv2CborTrait;
import software.amazon.awssdk.utils.BinaryUtils;

/**
 * Tests the event stream methods of {@link ClientProtocolHandlers}: event encoding, the execution parameters and the
 * response transformer, with an RPC-style protocol (initial messages, awsJson1_1's ID) and an HTTP binding protocol.
 */
class ClientProtocolHandlersEventStreamTest {
    private static final URI CLIENT_ENDPOINT = URI.create("https://example.com");
    private static final Codec CODEC = JsonCodec.builder().settings(JsonSettings.AWS_JSON).build();
    private static final String SERVICE_NAME = "ChatService";
    private static final String JSON = "application/json";
    private static final ShapeId NO_EVENT_STREAMS_ID = ShapeId.fromParts(TestShapes.NS, "noEventStreams");

    private static final EventStreamBindings<ChatEvent> BINDINGS =
        EventStreamBindings.<ChatEvent>builder()
                           .event("started", StartedEvent.class, () -> EventStreamShapes.STARTED.shapeBuilder())
                           .event("note", NoteEvent.class, () -> EventStreamShapes.NOTE.shapeBuilder())
                           .unknownEvent(UNKNOWN)
                           .baseException(ChatServiceException::builder)
                           .build();

    private final ClientProtocolHandlers rpc = handlers(new EventProtocol(AwsJson1_1Trait.ID, true));
    private final ClientProtocolHandlers rest = handlers(new EventProtocol(RestJson1Trait.ID, false));

    @Test
    void encodeEvents_eventWithOnlyStringHeaders_isByteIdenticalToTheLegacyEncoding() {
        NoteEvent note = new NoteEvent(values("id", "n-1", "data", new byte[] {4, 5}));

        List<byte[]> frames = collect(rest.encodeEvents(CHAT, BINDINGS, publisher(note)));

        SdkHttpFullRequest legacyMarshalled =
            SdkHttpFullRequest.builder()
                              .method(SdkHttpMethod.POST)
                              .protocol("https")
                              .host("localhost")
                              .putHeader(":message-type", "event")
                              .putHeader(":event-type", "note")
                              .putHeader(":content-type", "application/octet-stream")
                              .putHeader("id", "n-1")
                              .contentStreamProvider(() -> new ByteArrayInputStream(new byte[] {4, 5}))
                              .build();
        assertThat(frames).hasSize(1);
        assertThat(ByteBuffer.wrap(frames.get(0)))
            .isEqualTo(AwsClientHandlerUtils.encodeEventStreamRequestToByteBuffer(legacyMarshalled));
    }

    @Test
    void encodeEvents_encodesEachEventAsTheMemberOfItsClass_withTypedHeaders() {
        Instant at = Instant.ofEpochMilli(1_700_000_000_000L);
        StartedEvent started = new StartedEvent(values("count", 7, "at", at, "data", new byte[] {1}, "text", "one"));
        NoteEvent note = new NoteEvent(values("id", "n-1"));

        List<byte[]> frames = collect(rpc.encodeEvents(CHAT, BINDINGS, publisher(started, note)));

        assertThat(frames).hasSize(2);
        Message first = Message.decode(ByteBuffer.wrap(frames.get(0)));
        assertThat(first.getHeaders().get(":event-type").getString()).isEqualTo("started");
        assertThat(first.getHeaders().get("count").getInteger()).isEqualTo(7);
        assertThat(first.getHeaders().get("at").getTimestamp()).isEqualTo(at);
        assertThat(first.getHeaders().get("data").getByteArray()).containsExactly(1);
        assertThat(new String(first.getPayload(), StandardCharsets.UTF_8)).isEqualTo("{\"text\":\"one\"}");
        Message second = Message.decode(ByteBuffer.wrap(frames.get(1)));
        assertThat(second.getHeaders().get(":event-type").getString()).isEqualTo("note");
        assertThat(second.getHeaders().get("id").getString()).isEqualTo("n-1");
    }

    @Test
    void encodeEvents_subclassOfARegisteredClassOrUnregisteredClass_failsListingTheRegisteredClasses() {
        String expected = "Event type should be one of the following types: [StartedEvent, NoteEvent]";
        ChatEvent subclass = new SpecialStartedEvent(values("text", "x"));
        ChatEvent unregistered = new ChatEvent(EventStreamShapes.NOTE, values("id", "n-1"));

        for (ChatEvent event : Arrays.asList(subclass, unregistered)) {
            CompletableFuture<Void> sent = SdkPublisher.adapt(rpc.encodeEvents(CHAT, BINDINGS, publisher(event)))
                                                       .subscribe(b -> { });
            assertThatThrownBy(sent::join).hasCauseInstanceOf(IllegalArgumentException.class)
                                          .hasRootCauseMessage(expected);
        }
    }

    @Test
    void sendsInitialRequestEvent_onlyForAnInputEventStreamOfAProtocolWithInitialMessages() {
        assertThat(rpc.sendsInitialRequestEvent(CHAT)).isTrue();
        assertThat(rpc.sendsInitialRequestEvent(SEND)).isTrue();
        assertThat(rpc.sendsInitialRequestEvent(LISTEN)).isFalse();
        assertThat(rest.sendsInitialRequestEvent(CHAT)).isFalse();
        assertThat(rest.sendsInitialRequestEvent(SEND)).isFalse();
    }

    @Test
    void eventStreamExecutionParams_rpc_returnsAVoidResponseThatLeavesTheConnectionOpen() throws Exception {
        ClientExecutionParams<ChatRequest, SdkResponse> params = rpc.eventStreamExecutionParams(CHAT);

        assertThat(params.getOperationName()).isEqualTo("Chat");
        assertThat(params.getMarshaller()).isNotNull();
        assertThat(params.getErrorResponseHandler()).isNotNull();
        assertThat(params.hasInitialRequestEvent()).isTrue();
        assertThat(params.executionAttributes().getAttribute(SdkExecutionAttribute.API_OPERATION)).isSameAs(CHAT);
        assertThat(params.executionAttributes().getAttribute(SdkExecutionAttribute.CLIENT_PROTOCOL))
            .isSameAs(rpc.protocol());
        assertThat(params.executionAttributes().getAttribute(SdkExecutionAttribute.ERROR_REGISTRY))
            .isSameAs(CHAT.errorRegistry());
        HttpResponseHandler<SdkResponse> handler = params.getResponseHandler();
        assertThat(handler.needsConnectionLeftOpen()).isTrue();
        SdkHttpFullResponse response = SdkHttpFullResponse.builder()
                                                          .statusCode(200)
                                                          .content(AbortableInputStream.create(
                                                              new ByteArrayInputStream("frames".getBytes(
                                                                  StandardCharsets.UTF_8))))
                                                          .build();
        assertThat(handler.handle(response, new ExecutionAttributes())).isInstanceOf(VoidSdkResponse.class);
        assertThat(response.content().get().available()).as("the body is left for the event stream").isEqualTo(6);
        assertThat(rpc.eventStreamExecutionParams(LISTEN).hasInitialRequestEvent()).isFalse();
    }

    @Test
    void eventStreamExecutionParams_httpBinding_deserializesTheOutputFromTheHttpResponse() throws Exception {
        ClientExecutionParams<ChatRequest, SdkResponse> params = rest.eventStreamExecutionParams(CHAT);

        assertThat(params.hasInitialRequestEvent()).isFalse();
        HttpResponseHandler<SdkResponse> handler = params.getResponseHandler();
        assertThat(handler.needsConnectionLeftOpen()).isTrue();
        SdkHttpFullResponse response = SdkHttpFullResponse.builder()
                                                          .statusCode(200)
                                                          .putHeader("x-amzn-RequestId", "req-1")
                                                          .build();
        SdkResponse output = handler.handle(response, new ExecutionAttributes());
        assertThat(output).isInstanceOf(ChatResponse.class);
        assertThat(output.sdkHttpResponse()).isSameAs(response);
        assertThat(((ChatResponse) output).responseMetadata().requestId()).isEqualTo("req-1");
    }

    @Test
    void eventStreamResponseTransformer_isTheRestWrapperOnlyForHttpBindingProtocols() {
        RecordingHandler handler = new RecordingHandler();

        assertThat(rpc.eventStreamResponseTransformer(CHAT, BINDINGS, handler, new CompletableFuture<>(), SERVICE_NAME))
            .isInstanceOf(EventStreamAsyncResponseTransformer.class);
        assertThat(rest.eventStreamResponseTransformer(CHAT, BINDINGS, handler, new CompletableFuture<>(), SERVICE_NAME))
            .isInstanceOf(RestEventStreamAsyncResponseTransformer.class);
        assertThatThrownBy(() -> rpc.eventStreamResponseTransformer(SEND, BINDINGS, handler, new CompletableFuture<>(),
                                                                    SERVICE_NAME))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Send");
    }

    @Test
    void rpcTransformer_decodesTheInitialResponseEventsAndUnknownEvents() {
        Instant at = Instant.ofEpochMilli(1_700_000_000_123L);
        Map<String, HeaderValue> startedHeaders = eventHeaders("started");
        startedHeaders.put("count", HeaderValue.fromInteger(7));
        startedHeaders.put("at", HeaderValue.fromTimestamp(at));
        startedHeaders.put("data", HeaderValue.fromByteArray(new byte[] {1, 2}));
        Map<String, HeaderValue> noteHeaders = eventHeaders("note");
        noteHeaders.put("id", HeaderValue.fromString("n-1"));
        noteHeaders.put(":content-type", HeaderValue.fromString("application/octet-stream"));
        CompletableFuture<Void> lastEventDelivered = new CompletableFuture<>();

        RecordingHandler handler = run(rpc, lastEventDelivered, voidResponse(),
                                       message(eventHeaders("initial-response"), "{\"greeting\":\"hi\"}"),
                                       message(startedHeaders, "{\"text\":\"one\"}"),
                                       new Message(noteHeaders, new byte[] {9}),
                                       message(eventHeaders("somethingNew"), "{}"));

        ChatResponse output = (ChatResponse) handler.response;
        assertThat(output.greeting()).isEqualTo("hi");
        assertThat(output.responseMetadata().requestId()).isEqualTo("req-1");
        assertThat(output.sdkHttpResponse().statusCode()).isEqualTo(200);
        assertThat(output.sdkHttpResponse().firstMatchingHeader(":event-type")).hasValue("initial-response");
        assertThat(output.sdkHttpResponse().firstMatchingHeader("x-amzn-RequestId")).hasValue("req-1");
        assertThat(output.sdkHttpResponse().firstMatchingHeader("x-amz-id-2")).hasValue("ext-1");

        assertThat(handler.events).hasSize(3);
        StartedEvent started = (StartedEvent) handler.events.get(0);
        assertThat(started.get("count")).isEqualTo(7);
        assertThat(started.get("at")).isEqualTo(at);
        assertThat((byte[]) started.get("data")).containsExactly(1, 2);
        assertThat(started.get("text")).isEqualTo("one");
        NoteEvent note = (NoteEvent) handler.events.get(1);
        assertThat(note.get("id")).isEqualTo("n-1");
        assertThat((byte[]) note.get("data")).containsExactly(9);
        assertThat(handler.events.get(2)).isSameAs(UNKNOWN);
        assertThat(handler.exceptions).isEmpty();
        assertThat(handler.completed).isTrue();
        assertThat(lastEventDelivered).isCompleted();
    }

    @Test
    void restTransformer_passesTheHttpOutputToTheHandlerAndDecodesEvents() {
        ChatResponse output = (ChatResponse) new ChatResponse.Builder().build();

        RecordingHandler handler = run(rest, new CompletableFuture<>(), output, message(eventHeaders("note"), ""));

        assertThat(handler.response).isSameAs(output);
        assertThat(handler.events).hasSize(1).first().isInstanceOf(NoteEvent.class);
        assertThat(handler.completed).isTrue();
    }

    static Stream<Arguments> modeledExceptions() {
        return Stream.of(Arguments.of(AwsJson1_1Trait.ID, "chatError", 400),
                         Arguments.of(AwsJson1_1Trait.ID, "serverFault", 500),
                         Arguments.of(AwsJson1_1Trait.ID, "throttled", 429),
                         Arguments.of(Rpcv2CborTrait.ID, "chatError", 400),
                         Arguments.of(Rpcv2CborTrait.ID, "serverFault", 500),
                         Arguments.of(RestJson1Trait.ID, "chatError", 500),
                         Arguments.of(RestJson1Trait.ID, "throttled", 429));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("modeledExceptions")
    void exceptionMessage_ofAnErrorMember_isTheModeledExceptionWithTheFieldsOfEarlierSdkClients(
        ShapeId protocolId, String errorMember, int statusCode) {
        boolean initialMessages = !RestJson1Trait.ID.equals(protocolId);
        ClientProtocolHandlers handlers = handlers(new EventProtocol(protocolId, initialMessages));
        byte[] payload = "{\"message\":\"Bad chat\",\"reason\":\"why\"}".getBytes(StandardCharsets.UTF_8);
        SdkResponse response = initialMessages ? voidResponse() : outputWithRequestIds();

        RecordingHandler handler = run(handlers, new CompletableFuture<>(), response,
                                       new Message(exceptionHeaders(errorMember), payload));

        assertThat(handler.exceptions).hasSize(1);
        assertThat(handler.exceptions.get(0)).isExactlyInstanceOf(ChatError.class);
        ChatError error = (ChatError) handler.exceptions.get(0);
        assertThat(error.reason()).isEqualTo("why");
        assertThat(error.statusCode()).isEqualTo(statusCode);
        assertThat(error.requestId()).isEqualTo("req-1");
        assertThat(error.extendedRequestId()).isEqualTo("ext-1");
        assertThat(error.getMessage()).isEqualTo("Bad chat (Service: " + SERVICE_NAME + ", Status Code: " + statusCode
                                                 + ", Request ID: req-1, Extended Request ID: ext-1)");
        AwsErrorDetails details = error.awsErrorDetails();
        assertThat(details.errorCode()).isEqualTo(errorMember);
        assertThat(details.errorMessage()).isEqualTo("Bad chat");
        assertThat(details.serviceName()).isEqualTo(SERVICE_NAME);
        assertThat(details.rawResponse().asByteArray()).containsExactly(payload);
        assertThat(details.sdkHttpResponse().firstMatchingHeader(":exception-type")).hasValue(errorMember);
        assertThat(details.sdkHttpResponse().firstMatchingHeader("x-amzn-RequestId")).hasValue("req-1");
        assertThat(details.sdkHttpResponse().firstMatchingHeader("x-amz-id-2")).hasValue("ext-1");
        assertThat(handler.completed).isFalse();
    }

    @Test
    void exceptionMessage_errorMessageHeaderWinsOverThePayload() {
        Map<String, HeaderValue> headers = exceptionHeaders("chatError");
        headers.put(":error-message", HeaderValue.fromString("From the header"));

        RecordingHandler handler = run(rpc, new CompletableFuture<>(), voidResponse(),
                                       message(headers, "{\"message\":\"From the payload\"}"));

        ChatError error = (ChatError) handler.exceptions.get(0);
        assertThat(error.awsErrorDetails().errorMessage()).isEqualTo("From the header");
        assertThat(error.getMessage()).startsWith("From the header (");
    }

    @Test
    void errorMessage_isTheBaseExceptionWithTheErrorHeaders() {
        Map<String, HeaderValue> headers = new HashMap<>();
        headers.put(":message-type", HeaderValue.fromString("error"));
        headers.put(":error-code", HeaderValue.fromString("InternalFailure"));
        headers.put(":error-message", HeaderValue.fromString("Something broke"));

        RecordingHandler handler = run(rpc, new CompletableFuture<>(), voidResponse(), new Message(headers, new byte[0]));

        assertThat(handler.exceptions.get(0)).isExactlyInstanceOf(ChatServiceException.class);
        ChatServiceException error = (ChatServiceException) handler.exceptions.get(0);
        assertThat(error.statusCode()).isEqualTo(500);
        assertThat(error.requestId()).isEqualTo("req-1");
        assertThat(error.extendedRequestId()).isEqualTo("ext-1");
        assertThat(error.awsErrorDetails().errorCode()).isEqualTo("InternalFailure");
        assertThat(error.awsErrorDetails().errorMessage()).isEqualTo("Something broke");
        assertThat(error.awsErrorDetails().serviceName()).isEqualTo(SERVICE_NAME);
        assertThat(error.awsErrorDetails().rawResponse().asByteArray()).isEmpty();
        assertThat(error.getMessage()).startsWith("Something broke (");
    }

    @Test
    void exceptionMessage_ofAnUnknownExceptionType_isTheBaseException() {
        RecordingHandler withMessage = run(rpc, new CompletableFuture<>(), voidResponse(),
                                           message(exceptionHeaders("NewError"), "{\"message\":\"Later\"}"));
        RecordingHandler withoutMessage = run(rpc, new CompletableFuture<>(), voidResponse(),
                                              message(exceptionHeaders("NewError"), ""));

        ChatServiceException first = (ChatServiceException) withMessage.exceptions.get(0);
        assertThat(first).isExactlyInstanceOf(ChatServiceException.class);
        assertThat(first.statusCode()).isEqualTo(500);
        assertThat(first.awsErrorDetails().errorCode()).isEqualTo("NewError");
        assertThat(first.awsErrorDetails().errorMessage()).isEqualTo("Later");
        ChatServiceException second = (ChatServiceException) withoutMessage.exceptions.get(0);
        assertThat(second.awsErrorDetails().errorMessage()).isNull();
        assertThat(second.getMessage()).startsWith("Service returned error code NewError (");
    }

    @Test
    void protocolWithoutEventStreams_failsEveryMethodNamingTheProtocolAndOperation() {
        String message = "The client protocol " + NO_EVENT_STREAMS_ID + " does not support event streams, which Chat uses";
        for (ClientProtocolHandlers handlers : Arrays.asList(handlers(new NoEventStreamsProtocol()),
                                                             handlers(new GenericProtocol()))) {
            List<Runnable> calls = Arrays.asList(
                () -> handlers.eventStreamExecutionParams(CHAT),
                () -> handlers.sendsInitialRequestEvent(CHAT),
                () -> handlers.encodeEvents(CHAT, BINDINGS, publisher()),
                () -> handlers.eventStreamResponseTransformer(CHAT, BINDINGS, new RecordingHandler(),
                                                              new CompletableFuture<>(), SERVICE_NAME));
            for (Runnable call : calls) {
                assertThatThrownBy(call::run).isExactlyInstanceOf(SdkClientException.class).hasMessage(message);
            }
        }
    }

    private static RecordingHandler run(ClientProtocolHandlers handlers, CompletableFuture<Void> lastEventDelivered,
                                        SdkResponse response, Message... messages) {
        RecordingHandler handler = new RecordingHandler();
        AsyncResponseTransformer<SdkResponse, Void> transformer =
            handlers.eventStreamResponseTransformer(CHAT, BINDINGS, handler, lastEventDelivered, SERVICE_NAME);
        CompletableFuture<Void> done = transformer.prepare();
        transformer.onResponse(response);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (Message message : messages) {
            byte[] frame = BinaryUtils.copyAllBytesFrom(message.toByteBuffer());
            body.write(frame, 0, frame.length);
        }
        transformer.onStream(SdkPublisher.adapt(AsyncRequestBody.fromBytes(body.toByteArray())));
        try {
            done.join();
        } catch (CompletionException e) {
            assertThat(e.getCause()).isSameAs(handler.exceptions.get(0));
        }
        return handler;
    }

    private static SdkResponse voidResponse() {
        return VoidSdkResponse.builder().sdkHttpResponse(responseWithRequestIds()).build();
    }

    private static SdkResponse outputWithRequestIds() {
        return new ChatResponse.Builder().sdkHttpResponse(responseWithRequestIds()).build();
    }

    private static SdkHttpFullResponse responseWithRequestIds() {
        return SdkHttpFullResponse.builder()
                                  .statusCode(200)
                                  .putHeader("x-amzn-RequestId", "req-1")
                                  .putHeader("x-amz-id-2", "ext-1")
                                  .build();
    }

    private static Map<String, HeaderValue> eventHeaders(String eventType) {
        Map<String, HeaderValue> headers = new HashMap<>();
        headers.put(":message-type", HeaderValue.fromString("event"));
        headers.put(":event-type", HeaderValue.fromString(eventType));
        headers.put(":content-type", HeaderValue.fromString(JSON));
        return headers;
    }

    private static Map<String, HeaderValue> exceptionHeaders(String exceptionType) {
        Map<String, HeaderValue> headers = new HashMap<>();
        headers.put(":message-type", HeaderValue.fromString("exception"));
        headers.put(":exception-type", HeaderValue.fromString(exceptionType));
        headers.put(":content-type", HeaderValue.fromString(JSON));
        return headers;
    }

    private static Message message(Map<String, HeaderValue> headers, String payload) {
        return new Message(headers, payload.getBytes(StandardCharsets.UTF_8));
    }

    @SafeVarargs
    private static <T> Publisher<T> publisher(T... items) {
        return SdkPublisher.adapt(AsyncRequestBody.fromBytes(new byte[] {0}))
                           .flatMapIterable(ignored -> Arrays.asList(items));
    }

    private static List<byte[]> collect(Publisher<ByteBuffer> frames) {
        List<byte[]> collected = Collections.synchronizedList(new ArrayList<>());
        MessageDecoder decoder = new MessageDecoder();
        SdkPublisher.adapt(frames).subscribe(buffer -> {
            byte[] bytes = BinaryUtils.copyBytesFrom(buffer);
            decoder.feed(bytes);
            assertThat(decoder.getDecodedMessages()).as("one whole frame per buffer").hasSize(1);
            collected.add(bytes);
        }).join();
        return collected;
    }

    private static ClientProtocolHandlers handlers(ClientProtocol<?, ?> protocol) {
        SdkClientConfiguration configuration =
            SdkClientConfiguration.builder()
                                  .option(SdkClientOption.CLIENT_ENDPOINT_PROVIDER,
                                          ClientEndpointProvider.forEndpointOverride(CLIENT_ENDPOINT))
                                  .build();
        return ClientProtocolHandlers.create(protocol, configuration);
    }

    private static final class RecordingHandler implements EventStreamResponseHandler<ChatResponse, ChatEvent> {
        private final List<ChatEvent> events = Collections.synchronizedList(new ArrayList<>());
        private final List<Throwable> exceptions = Collections.synchronizedList(new ArrayList<>());
        private volatile SdkResponse response;
        private volatile boolean completed;

        @Override
        public void responseReceived(ChatResponse response) {
            this.response = response;
        }

        @Override
        public void onEventStream(SdkPublisher<ChatEvent> publisher) {
            publisher.subscribe(events::add);
        }

        @Override
        public void exceptionOccurred(Throwable throwable) {
            exceptions.add(throwable);
        }

        @Override
        public void complete() {
            completed = true;
        }
    }

    /**
     * A JSON protocol with event streams. With initial messages it sends and reads the other members in
     * {@code initial-request} and {@code initial-response} messages, as the RPC protocols do; without them it binds
     * them to the HTTP response, as the HTTP binding protocols do.
     */
    private static final class EventProtocol extends HttpClientProtocol {
        private final boolean initialMessages;

        private EventProtocol(ShapeId id, boolean initialMessages) {
            super(id);
            this.initialMessages = initialMessages;
        }

        @Override
        public Codec payloadCodec() {
            return CODEC;
        }

        @Override
        protected <I extends SerializableStruct, O extends SerializableStruct> SdkHttpFullRequest createRequest(
            ApiOperation<I, O> operation, I input, ExecutionAttributes context, URI endpoint) {
            throw new UnsupportedOperationException("not used");
        }

        @Override
        protected <I extends SerializableStruct, O extends SerializableStruct> O deserializeOutput(
            ApiOperation<I, O> operation, ExecutionAttributes context, SdkHttpFullRequest request,
            SdkHttpFullResponse response) {
            ShapeBuilder<O> builder = operation.outputBuilder();
            return buildOutput(builder, response);
        }

        @Override
        protected SdkServiceException createError(ApiOperation<?, ?> operation, ExecutionAttributes context,
                                                  TypeRegistry errorRegistry, SdkHttpFullRequest request,
                                                  SdkHttpFullResponse response) {
            throw new UnsupportedOperationException("not used");
        }

        @Override
        public AwsEventEncoderFactory inputEventEncoderFactory(ApiOperation<?, ?> operation) {
            return AwsEventEncoderFactory.forInputStream(operation, CODEC, JSON, initialMessages,
                                                         HttpClientProtocol::eventStreamInternalError);
        }

        @Override
        public AwsEventDecoderFactory outputEventDecoderFactory(ApiOperation<?, ?> operation) {
            return AwsEventDecoderFactory.forOutputStream(operation, CODEC);
        }

        @Override
        public boolean sendsInitialEventMessages() {
            return initialMessages;
        }
    }

    /**
     * An HTTP protocol without event streams, like awsQuery: its event stream factories throw.
     */
    private static final class NoEventStreamsProtocol extends HttpClientProtocol {
        private NoEventStreamsProtocol() {
            super(NO_EVENT_STREAMS_ID);
        }

        @Override
        public Codec payloadCodec() {
            return CODEC;
        }

        @Override
        protected <I extends SerializableStruct, O extends SerializableStruct> SdkHttpFullRequest createRequest(
            ApiOperation<I, O> operation, I input, ExecutionAttributes context, URI endpoint) {
            throw new UnsupportedOperationException("not used");
        }

        @Override
        protected <I extends SerializableStruct, O extends SerializableStruct> O deserializeOutput(
            ApiOperation<I, O> operation, ExecutionAttributes context, SdkHttpFullRequest request,
            SdkHttpFullResponse response) {
            throw new UnsupportedOperationException("not used");
        }

        @Override
        protected SdkServiceException createError(ApiOperation<?, ?> operation, ExecutionAttributes context,
                                                  TypeRegistry errorRegistry, SdkHttpFullRequest request,
                                                  SdkHttpFullResponse response) {
            throw new UnsupportedOperationException("not used");
        }
    }

    /**
     * A protocol that exchanges HTTP messages without extending {@link HttpClientProtocol}.
     */
    private static final class GenericProtocol implements ClientProtocol<SdkHttpFullRequest, SdkHttpFullResponse> {
        @Override
        public ShapeId id() {
            return NO_EVENT_STREAMS_ID;
        }

        @Override
        public Codec payloadCodec() {
            return CODEC;
        }

        @Override
        public MessageExchange<SdkHttpFullRequest, SdkHttpFullResponse> messageExchange() {
            return HttpMessageExchange.INSTANCE;
        }

        @Override
        public <I extends SerializableStruct, O extends SerializableStruct> SdkHttpFullRequest serializeRequest(
            ApiOperation<I, O> operation, I input, ExecutionAttributes context, URI endpoint) {
            throw new UnsupportedOperationException("not used");
        }

        @Override
        public SdkHttpFullRequest updateServiceEndpoint(SdkHttpFullRequest request, Endpoint endpoint) {
            return request;
        }

        @Override
        public <I extends SerializableStruct, O extends SerializableStruct> O deserializeResponse(
            ApiOperation<I, O> operation, ExecutionAttributes context, TypeRegistry errorRegistry,
            SdkHttpFullRequest request, SdkHttpFullResponse response) {
            throw new UnsupportedOperationException("not used");
        }
    }
}
