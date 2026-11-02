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
import static software.amazon.awssdk.protocols.client.http.TestShapes.CODEC;
import static software.amazon.awssdk.protocols.client.http.TestShapes.GREET;
import static software.amazon.awssdk.protocols.client.http.TestShapes.cbor;
import static software.amazon.awssdk.protocols.client.http.TestShapes.response;
import static software.amazon.awssdk.utils.FunctionalUtils.invokeSafely;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.codecs.commons.ByteBufferOutputStream;
import software.amazon.awssdk.codecs.commons.Codec;
import software.amazon.awssdk.core.ClientEndpointProvider;
import software.amazon.awssdk.core.RequestOverrideConfiguration;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.core.SdkRequest;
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
import software.amazon.awssdk.core.metrics.CoreMetric;
import software.amazon.awssdk.core.util.IdempotentUtils;
import software.amazon.awssdk.endpoints.Endpoint;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.metrics.MetricCollector;
import software.amazon.awssdk.protocols.client.http.TestShapes.ExampleServiceException;
import software.amazon.awssdk.protocols.client.http.TestShapes.FooError;
import software.amazon.awssdk.protocols.client.http.TestShapes.Greeting;
import software.amazon.awssdk.protocols.client.http.TestShapes.GreetingResponse;
import software.amazon.awssdk.schema.ApiOperation;
import software.amazon.awssdk.schema.PreludeSchemas;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.SerializableStruct;
import software.amazon.awssdk.schema.ShapeBuilder;
import software.amazon.awssdk.schema.ShapeId;
import software.amazon.awssdk.schema.SimpleApiOperation;
import software.amazon.awssdk.schema.serde.SerializationException;
import software.amazon.awssdk.schema.serde.ShapeSerializer;
import software.amazon.awssdk.schema.serde.TypeRegistry;
import software.amazon.awssdk.schema.traits.IdempotencyTokenTrait;
import software.amazon.awssdk.schema.traits.MediaTypeTrait;
import software.amazon.awssdk.schema.traits.Rpcv2CborTrait;
import software.amazon.awssdk.schema.traits.StreamingTrait;
import software.amazon.awssdk.testutils.LogCaptor;
import software.amazon.awssdk.utils.IoUtils;

class ClientProtocolHandlersTest {
    private static final ShapeId PROTOCOL_ID = Rpcv2CborTrait.ID;
    private static final ShapeId GENERIC_PROTOCOL_ID = ShapeId.fromParts(TestShapes.NS, "genericProtocol");
    private static final URI CLIENT_ENDPOINT = URI.create("https://example.com/prefix");

    private final Supplier<String> previousGenerator = IdempotentUtils.getGenerator();

    @AfterEach
    void restoreGenerator() {
        IdempotentUtils.setGenerator(previousGenerator);
    }

    @Test
    void create_usesTheGivenProtocol() {
        TestProtocol protocol = new TestProtocol();

        ClientProtocolHandlers handlers = ClientProtocolHandlers.create(protocol, configuration());

        assertThat(handlers.protocol()).isSameAs(protocol);
    }

    @Test
    void create_withoutAProtocol_fails() {
        assertThatThrownBy(() -> ClientProtocolHandlers.create(null, configuration()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("CLIENT_PROTOCOL");
    }

    @Test
    void create_withAProtocolThatDoesNotExchangeHttpMessages_failsNamingTheProtocol() {
        GenericProtocol protocol = new GenericProtocol(new MessageExchange<Object, Object>() {
            @Override
            public String toString() {
                return "OtherExchange";
            }
        });

        assertThatThrownBy(() -> ClientProtocolHandlers.create(protocol, configuration()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(GENERIC_PROTOCOL_ID.toString())
            .hasMessageContaining("OtherExchange")
            .hasMessageContaining("HttpMessageExchange");
    }

    @Test
    void create_withoutAClientEndpoint_fails() {
        SdkClientConfiguration noEndpoint = SdkClientConfiguration.builder().build();

        assertThatThrownBy(() -> ClientProtocolHandlers.create(new TestProtocol(), noEndpoint))
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("CLIENT_ENDPOINT_PROVIDER");
    }

    @Test
    void executionParams_setsTheOperationNameHandlersAndExecutionAttributes() {
        ClientProtocolHandlers handlers = handlers();

        ClientExecutionParams<GreetRequest, GreetingResponse> params = handlers.executionParams(GreetRequest.OPERATION);

        assertThat(params.getOperationName()).isEqualTo("Greet");
        assertThat(params.getMarshaller()).isNotNull();
        assertThat(params.getResponseHandler()).isNotNull();
        assertThat(params.getErrorResponseHandler()).isNotNull();
        ExecutionAttributes attributes = params.executionAttributes();
        assertThat(attributes.getAttribute(SdkExecutionAttribute.API_OPERATION)).isSameAs(GreetRequest.OPERATION);
        assertThat(attributes.getAttribute(SdkExecutionAttribute.CLIENT_PROTOCOL)).isSameAs(handlers.protocol());
        assertThat(attributes.getAttribute(SdkExecutionAttribute.ERROR_REGISTRY)).isSameAs(TestShapes.ERRORS);

        SdkHttpFullRequest request = params.getMarshaller().marshall(new GreetRequest("hello"));
        assertThat(request.getUri()).isEqualTo(URI.create("https://example.com/prefix/operation/Greet"));
    }

    @Test
    void marshaller_withDebugEnabled_logsProtocolAndOperationOncePerCallWithoutMemberValues() {
        ClientProtocolHandlers handlers = handlers();
        String expected = "Using protocol " + PROTOCOL_ID + " for operation " + GREET.schema().id();
        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            handlers.marshaller(GREET).marshall(new Greeting("secret-value"));
            List<LogEvent> entries = protocolEntries(logCaptor);
            assertThat(entries).hasSize(1);
            assertThat(entries.get(0).getLoggerName()).isEqualTo("software.amazon.awssdk.request");
            assertThat(entries.get(0).getLevel()).isEqualTo(Level.DEBUG);
            assertThat(entries.get(0).getMessage().getFormattedMessage()).isEqualTo(expected);
            assertThat(logCaptor.loggedEvents())
                .noneMatch(e -> e.getMessage().getFormattedMessage().contains("secret-value"));

            handlers.marshaller(GREET).marshall(new Greeting("other"));
            assertThat(protocolEntries(logCaptor)).hasSize(2);
        }
    }

    @Test
    void handlersOfAProtocolThatIsNotAnHttpClientProtocol_deserializeTheOutputAndReturnTheThrownError()
        throws Exception {
        GenericProtocol protocol = new GenericProtocol(HttpMessageExchange.INSTANCE);
        ClientProtocolHandlers handlers = ClientProtocolHandlers.create(protocol, configuration());

        SdkHttpFullRequest request = handlers.marshaller(GREET).marshall(new Greeting("hello"));
        assertThat(request.getUri()).isEqualTo(CLIENT_ENDPOINT);

        Greeting output = handlers.responseHandler(GREET).handle(response(200, cbor("message", "hi")).build(),
                                                                 new ExecutionAttributes());
        assertThat(output.message()).isEqualTo("hi");

        SdkServiceException error = handlers.errorResponseHandler(GREET).handle(response(503, null).build(),
                                                                                new ExecutionAttributes());
        assertThat(error).isSameAs(protocol.lastError);
        assertThat(error.statusCode()).isEqualTo(503);
    }

    @Test
    void marshaller_serializesTheInputAgainstTheClientEndpoint() {
        ClientProtocolHandlers handlers = handlers();
        Greeting input = new Greeting("hello");

        SdkHttpFullRequest request = handlers.marshaller(GREET).marshall(input);

        TestProtocol protocol = (TestProtocol) handlers.protocol();
        assertThat(protocol.lastEndpoint).isEqualTo(CLIENT_ENDPOINT);
        assertThat(protocol.lastInput).isSameAs(input);
        assertThat(request.getUri()).isEqualTo(URI.create("https://example.com/prefix/operation/Greet"));
        assertThat(CODEC.deserializeShape(TestProtocol.body(request), GREET.outputBuilder()).message()).isEqualTo("hello");
    }

    @Test
    void marshaller_fillsAnUnsetIdempotencyToken_andLeavesTheInputUnchanged() {
        IdempotentUtils.setGenerator(() -> "generated-token");
        ClientProtocolHandlers handlers = handlers();
        TokenInput unset = new TokenInput(null);

        handlers.marshaller(TokenInput.OPERATION).marshall(unset);

        SerializableStruct sent = ((TestProtocol) handlers.protocol()).lastInput;
        assertThat((String) sent.getMemberValue(TokenInput.TOKEN)).isEqualTo("generated-token");
        assertThat((String) unset.getMemberValue(TokenInput.TOKEN)).isNull();

        TokenInput set = new TokenInput("caller-token");
        handlers.marshaller(TokenInput.OPERATION).marshall(set);
        assertThat(((TestProtocol) handlers.protocol()).lastInput).isSameAs(set);
    }

    @Test
    void marshaller_ofAStreamingBlobInputWithAMediaType_setsItAsTheContentType() {
        SdkHttpFullRequest request = handlers().marshaller(StreamInput.operation(true)).marshall(new StreamInput());

        assertThat(request.firstMatchingHeader("Content-Type")).hasValue("text/plain");
    }

    @Test
    void marshaller_ofAStreamingBlobInputWithoutAMediaType_leavesTheContentTypeToTheStreamingMarshaller() {
        SdkHttpFullRequest request = handlers().marshaller(StreamInput.operation(false)).marshall(new StreamInput());

        assertThat(request.firstMatchingHeader("Content-Type")).isEmpty();
    }

    @Test
    void responseHandler_deserializesTheOutput_withoutTheRequest() throws Exception {
        HttpResponseHandler<Greeting> handler = handlers().responseHandler(GREET);

        Greeting output = handler.handle(response(200, cbor("message", "hi")).build(), new ExecutionAttributes());

        assertThat(output.message()).isEqualTo("hi");
        assertThat(handler.needsConnectionLeftOpen()).isFalse();
    }

    @Test
    void responseHandler_closesTheBody_andAFailureToCloseFailsTheCall() throws Exception {
        AtomicBoolean closed = new AtomicBoolean();
        SdkHttpFullResponse response = response(200, null).content(AbortableInputStream.create(
            new FilterInputStream(new ByteArrayInputStream(cbor("message", "hi"))) {
                @Override
                public void close() {
                    closed.set(true);
                }
            })).build();

        Greeting output = handlers().responseHandler(GREET).handle(response, new ExecutionAttributes());

        assertThat(output.message()).isEqualTo("hi");
        assertThat(closed).isTrue();

        // A body that checks a checksum when it is closed, such as the x-amz-crc32 one, fails like this on a mismatch.
        SdkHttpFullResponse mismatch = response(200, null).content(AbortableInputStream.create(
            new FilterInputStream(new ByteArrayInputStream(cbor("message", "hi"))) {
                @Override
                public void close() {
                    throw new IllegalStateException("checksum mismatch");
                }
            })).build();
        assertThatThrownBy(() -> handlers().responseHandler(GREET).handle(mismatch, new ExecutionAttributes()))
            .isInstanceOf(IllegalStateException.class).hasMessage("checksum mismatch");
    }

    @Test
    void responseHandler_throwsADeserializationFailureWithoutTheProtocolsUnmarshallWrapper() {
        byte[] malformed = {(byte) 0xbf, 0x63, 'a'};
        TestProtocol protocol = new TestProtocol();

        // The request pipeline wraps the failure once, as for a generated unmarshaller.
        assertThatThrownBy(() -> ClientProtocolHandlers.create(protocol, configuration()).responseHandler(GREET)
                                                       .handle(response(200, malformed).build(), new ExecutionAttributes()))
            .isInstanceOf(SerializationException.class);
        // The protocol itself still wraps it for its other callers.
        assertThatThrownBy(() -> protocol.deserializeResponse(GREET, new ExecutionAttributes(), null, null,
                                                              response(200, malformed).build()))
            .isExactlyInstanceOf(SdkClientException.class)
            .hasMessageStartingWith("Unable to unmarshall Greet: ")
            .hasCauseInstanceOf(SerializationException.class);
    }

    @Test
    void responseHandler_ofAProtocolThatRetriesUnreadableResponses_throwsTheFailureAsAnUncheckedIOException() {
        byte[] malformed = {(byte) 0xbf, 0x63, 'a'};
        TestProtocol protocol = new TestProtocol(true);

        // The default retry conditions retry an UncheckedIOException; the message is the codec's.
        assertThatThrownBy(() -> ClientProtocolHandlers.create(protocol, configuration()).responseHandler(GREET)
                                                       .handle(response(200, malformed).build(), new ExecutionAttributes()))
            .isExactlyInstanceOf(UncheckedIOException.class)
            .satisfies(e -> {
                assertThat(e.getCause()).isExactlyInstanceOf(IOException.class)
                                        .hasMessage(e.getMessage())
                                        .hasCauseInstanceOf(SerializationException.class);
                assertThat(e.getMessage()).isEqualTo(e.getCause().getCause().getMessage());
            });
        // Direct callers of the protocol are not affected.
        assertThatThrownBy(() -> protocol.deserializeResponse(GREET, new ExecutionAttributes(), null, null,
                                                              response(200, malformed).build()))
            .isExactlyInstanceOf(SdkClientException.class)
            .hasMessageStartingWith("Unable to unmarshall Greet: ")
            .hasCauseInstanceOf(SerializationException.class);
    }

    @Test
    void responseHandler_ofAnOperationWithStreamingOutput_leavesTheConnectionOpen() {
        assertThat(handlers().responseHandler(TokenInput.STREAMING_OUTPUT_OPERATION).needsConnectionLeftOpen()).isTrue();
    }

    @Test
    void errorResponseHandler_returnsTheModeledError_withoutTheRequest() throws Exception {
        HttpResponseHandler<SdkServiceException> handler = handlers().errorResponseHandler(GREET);

        SdkServiceException error = handler.handle(response(400, cbor("__type", "smithy.example#FooError",
                                                                      "message", "bad", "reason", "why")).build(),
                                                   new ExecutionAttributes());

        assertThat(error).isExactlyInstanceOf(FooError.class);
        assertThat(((FooError) error).reason()).isEqualTo("why");
        assertThat(error.statusCode()).isEqualTo(400);
    }

    @Test
    void errorResponseHandler_withAnUnknownError_returnsTheBaseException() throws Exception {
        SdkServiceException error = handlers().errorResponseHandler(GREET)
                                              .handle(response(500, cbor("__type", "Unknown")).build(),
                                                      new ExecutionAttributes());

        assertThat(error).isExactlyInstanceOf(ExampleServiceException.class);
        assertThat(error.statusCode()).isEqualTo(500);
    }

    @Test
    void handlers_reportTheUnmarshallingDurationOfTheAttempt() throws Exception {
        MetricCollector success = MetricCollector.create("ApiCallAttempt");
        MetricCollector failure = MetricCollector.create("ApiCallAttempt");

        handlers().responseHandler(GREET).handle(response(200, cbor("message", "hi")).build(), attempt(success));
        handlers().errorResponseHandler(GREET).handle(response(400, cbor("__type", "FooError")).build(), attempt(failure));

        assertThat(success.collect().metricValues(CoreMetric.UNMARSHALLING_DURATION)).hasSize(1);
        assertThat(failure.collect().metricValues(CoreMetric.UNMARSHALLING_DURATION)).hasSize(1);
    }

    private static ExecutionAttributes attempt(MetricCollector collector) {
        return new ExecutionAttributes().putAttribute(SdkExecutionAttribute.API_CALL_ATTEMPT_METRIC_COLLECTOR, collector);
    }

    private static ClientProtocolHandlers handlers() {
        return ClientProtocolHandlers.create(new TestProtocol(), configuration());
    }

    private static SdkClientConfiguration configuration() {
        return SdkClientConfiguration.builder()
                                     .option(SdkClientOption.CLIENT_ENDPOINT_PROVIDER,
                                             ClientEndpointProvider.forEndpointOverride(CLIENT_ENDPOINT))
                                     .build();
    }

    private static List<LogEvent> protocolEntries(LogCaptor logCaptor) {
        return logCaptor.loggedEvents().stream()
                        .filter(e -> e.getMessage().getFormattedMessage().startsWith("Using protocol"))
                        .collect(Collectors.toList());
    }

    /**
     * A protocol that implements {@link ClientProtocol} directly rather than extending {@link HttpClientProtocol}: it
     * posts the CBOR input to the endpoint and throws the base exception for a response that is not 2xx.
     */
    private static final class GenericProtocol implements ClientProtocol<SdkHttpFullRequest, SdkHttpFullResponse> {
        private final MessageExchange<?, ?> messageExchange;
        private SdkServiceException lastError;

        private GenericProtocol(MessageExchange<?, ?> messageExchange) {
            this.messageExchange = messageExchange;
        }

        @Override
        public ShapeId id() {
            return GENERIC_PROTOCOL_ID;
        }

        @Override
        public Codec payloadCodec() {
            return CODEC;
        }

        @Override
        @SuppressWarnings("unchecked")
        public MessageExchange<SdkHttpFullRequest, SdkHttpFullResponse> messageExchange() {
            return (MessageExchange<SdkHttpFullRequest, SdkHttpFullResponse>) messageExchange;
        }

        @Override
        public <I extends SerializableStruct, O extends SerializableStruct> SdkHttpFullRequest serializeRequest(
            ApiOperation<I, O> operation, I input, ExecutionAttributes context, URI endpoint) {
            ByteBuffer body = CODEC.serialize(input);
            byte[] bytes = new byte[body.remaining()];
            body.get(bytes);
            return SdkHttpFullRequest.builder()
                                     .method(SdkHttpMethod.POST)
                                     .uri(endpoint)
                                     .contentStreamProvider(() -> new ByteArrayInputStream(bytes))
                                     .build();
        }

        @Override
        public SdkHttpFullRequest updateServiceEndpoint(SdkHttpFullRequest request, Endpoint endpoint) {
            return request;
        }

        @Override
        public <I extends SerializableStruct, O extends SerializableStruct> O deserializeResponse(
            ApiOperation<I, O> operation, ExecutionAttributes context, TypeRegistry errorRegistry,
            SdkHttpFullRequest request, SdkHttpFullResponse response) {
            if (!response.isSuccessful()) {
                lastError = ExampleServiceException.builder().statusCode(response.statusCode()).build();
                throw lastError;
            }
            ShapeBuilder<O> builder = operation.outputBuilder();
            builder.deserialize(CODEC.createDeserializer(ByteBuffer.wrap(
                invokeSafely(() -> IoUtils.toByteArray(response.content().get())))));
            return builder.build();
        }
    }

    /**
     * An operation input shaped like a generated request class.
     */
    private static final class GreetRequest extends SdkRequest implements SerializableStruct {
        static final Schema SCHEMA = Schema.structureBuilder(ShapeId.fromParts(TestShapes.NS, "GreetRequest"))
                                           .putMember("message", PreludeSchemas.STRING)
                                           .build();
        static final ApiOperation<GreetRequest, GreetingResponse> OPERATION =
            SimpleApiOperation.<GreetRequest, GreetingResponse>builder()
                              .schema(Schema.createOperation(ShapeId.fromParts(TestShapes.NS, "Greet")))
                              .inputSchema(() -> SCHEMA)
                              .outputSchema(() -> GreetingResponse.SCHEMA)
                              .errorRegistry(TestShapes.ERRORS)
                              .service(TestShapes.SERVICE)
                              .build();

        private final String message;

        GreetRequest(String message) {
            this.message = message;
        }

        @Override
        public Optional<? extends RequestOverrideConfiguration> overrideConfiguration() {
            return Optional.empty();
        }

        @Override
        public Builder toBuilder() {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<SdkField<?>> sdkFields() {
            return Collections.emptyList();
        }

        @Override
        public Schema sdkSchema() {
            return SCHEMA;
        }

        @Override
        public void serializeMembers(ShapeSerializer serializer) {
            if (message != null) {
                serializer.writeString(SCHEMA.member("message"), message);
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T getMemberValue(Schema member) {
            return (T) message;
        }
    }

    /**
     * A CBOR protocol that posts the input to {@code <endpoint>/operation/<name>} and records what it serialized.
     */
    private static final class TestProtocol extends HttpClientProtocol {
        private final HttpErrorDeserializer errors = HttpErrorDeserializer.builder()
                                                                          .codec(CODEC)
                                                                          .serviceId(TestShapes.SERVICE_ID)
                                                                          .baseExceptionBuilder(ExampleServiceException::builder)
                                                                          .build();
        private final boolean retriesUnreadableResponse;
        private SerializableStruct lastInput;
        private URI lastEndpoint;

        private TestProtocol() {
            this(false);
        }

        private TestProtocol(boolean retriesUnreadableResponse) {
            super(PROTOCOL_ID);
            this.retriesUnreadableResponse = retriesUnreadableResponse;
        }

        @Override
        protected boolean retriesUnreadableResponse() {
            return retriesUnreadableResponse;
        }

        static ByteBuffer body(SdkHttpFullRequest request) {
            return ByteBuffer.wrap(invokeSafely(() -> IoUtils.toByteArray(request.contentStreamProvider().get()
                                                                                 .newStream())));
        }

        @Override
        public Codec payloadCodec() {
            return CODEC;
        }

        @Override
        protected <I extends SerializableStruct, O extends SerializableStruct> SdkHttpFullRequest createRequest(
            ApiOperation<I, O> operation, I input, ExecutionAttributes context, URI endpoint) {
            lastInput = input;
            lastEndpoint = endpoint;
            ByteBufferOutputStream out = newRequestBodyBuffer(operation);
            try (ShapeSerializer serializer = CODEC.createSerializer(out)) {
                input.serialize(serializer);
            }
            return SdkHttpFullRequest.builder()
                                     .method(SdkHttpMethod.POST)
                                     .uri(endpoint)
                                     .encodedPath(endpoint.getRawPath() + "/operation/" + operation.name())
                                     .contentStreamProvider(finishRequestBody(operation, out))
                                     .build();
        }

        @Override
        protected <I extends SerializableStruct, O extends SerializableStruct> O deserializeOutput(
            ApiOperation<I, O> operation, ExecutionAttributes context, SdkHttpFullRequest request,
            SdkHttpFullResponse response) {
            ShapeBuilder<O> builder = operation.outputBuilder();
            builder.deserialize(CODEC.createDeserializer(readResponseBody(operation, context, response)));
            return buildOutput(builder, response);
        }

        @Override
        protected SdkServiceException createError(ApiOperation<?, ?> operation, ExecutionAttributes context,
                                                  TypeRegistry errorRegistry, SdkHttpFullRequest request,
                                                  SdkHttpFullResponse response) {
            return errors.createError(operation, context, errorRegistry, response);
        }
    }

    /**
     * An input with a {@code @streaming} blob member, with or without {@code @mediaType("text/plain")}.
     */
    private static final class StreamInput implements SerializableStruct {
        private final Schema schema;

        StreamInput() {
            this(schema(false));
        }

        private StreamInput(Schema schema) {
            this.schema = schema;
        }

        static ApiOperation<StreamInput, Greeting> operation(boolean mediaType) {
            Schema input = schema(mediaType);
            return SimpleApiOperation.<StreamInput, Greeting>builder()
                                     .schema(Schema.createOperation(ShapeId.fromParts(TestShapes.NS, "PutStream")))
                                     .inputSchema(() -> input)
                                     .outputSchema(() -> Greeting.SCHEMA)
                                     .errorRegistry(TestShapes.ERRORS)
                                     .service(TestShapes.SERVICE)
                                     .build();
        }

        private static Schema schema(boolean mediaType) {
            ShapeId blob = ShapeId.fromParts(TestShapes.NS, mediaType ? "TextBody" : "Body");
            Schema body = mediaType ? Schema.createBlob(blob, StreamingTrait.INSTANCE, new MediaTypeTrait("text/plain"))
                                    : Schema.createBlob(blob, StreamingTrait.INSTANCE);
            return Schema.structureBuilder(ShapeId.fromParts(TestShapes.NS, mediaType ? "TextInput" : "StreamInput"))
                         .putMember("body", body)
                         .build();
        }

        @Override
        public Schema sdkSchema() {
            return schema;
        }

        @Override
        public void serializeMembers(ShapeSerializer serializer) {
        }

        @Override
        public <T> T getMemberValue(Schema member) {
            return null;
        }
    }

    /**
     * An input with an {@code @idempotencyToken} member, shaped like a generated request class.
     */
    private static final class TokenInput implements SerializableStruct {
        static final Schema SCHEMA = Schema.structureBuilder(ShapeId.fromParts(TestShapes.NS, "TokenInput"))
                                           .putMember("token", PreludeSchemas.STRING, IdempotencyTokenTrait.INSTANCE)
                                           .build();
        static final Schema TOKEN = SCHEMA.member("token");
        static final Schema STREAMING_OUTPUT = Schema.structureBuilder(ShapeId.fromParts(TestShapes.NS, "StreamOutput"))
                                                     .putMember("body", Schema.createBlob(
                                                         ShapeId.fromParts(TestShapes.NS, "Body"), StreamingTrait.INSTANCE))
                                                     .build();
        static final ApiOperation<TokenInput, Greeting> OPERATION = operation("PutToken", Greeting.SCHEMA);
        static final ApiOperation<TokenInput, Greeting> STREAMING_OUTPUT_OPERATION = operation("GetStream",
                                                                                               STREAMING_OUTPUT);

        private final String token;

        TokenInput(String token) {
            this.token = token;
        }

        private static ApiOperation<TokenInput, Greeting> operation(String name, Schema output) {
            return SimpleApiOperation.<TokenInput, Greeting>builder()
                                     .schema(Schema.createOperation(ShapeId.fromParts(TestShapes.NS, name)))
                                     .inputSchema(() -> SCHEMA)
                                     .outputSchema(() -> output)
                                     .errorRegistry(TestShapes.ERRORS)
                                     .service(TestShapes.SERVICE)
                                     .build();
        }

        @Override
        public Schema sdkSchema() {
            return SCHEMA;
        }

        @Override
        public void serializeMembers(ShapeSerializer serializer) {
            if (token != null) {
                serializer.writeString(TOKEN, token);
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T getMemberValue(Schema member) {
            return (T) token;
        }
    }
}
