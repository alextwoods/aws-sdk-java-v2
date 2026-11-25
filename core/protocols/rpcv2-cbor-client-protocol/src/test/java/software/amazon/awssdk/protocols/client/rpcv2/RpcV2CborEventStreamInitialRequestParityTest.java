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

package software.amazon.awssdk.protocols.client.rpcv2;

import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.protocols.client.rpcv2.TestShapes.SETTINGS;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.awscore.eventstream.EventStreamInitialRequestInterceptor;
import software.amazon.awssdk.core.ClientEndpointProvider;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.core.SdkPojo;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.core.protocol.MarshallLocation;
import software.amazon.awssdk.core.protocol.MarshallingType;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.traits.LocationTrait;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.protocols.client.rpcv2.TestShapes.EventStreamInput;
import software.amazon.awssdk.protocols.core.OperationInfo;
import software.amazon.awssdk.protocols.json.AwsJsonProtocol;
import software.amazon.awssdk.protocols.rpcv2.SmithyRpcV2CborProtocolFactory;
import software.amazon.awssdk.utils.BinaryUtils;

/**
 * Checks that an event stream input reaches the wire as earlier SDK clients send it. The request the protocol
 * serializes and the request the legacy {@link SmithyRpcV2CborProtocolFactory} marshaller creates for the same input
 * are each passed through {@link EventStreamInitialRequestInterceptor}, as the request pipeline passes them, and must
 * have the same headers and the same body: the {@code initial-request} message followed by the events.
 */
class RpcV2CborEventStreamInitialRequestParityTest {
    private static final URI ENDPOINT = URI.create("https://example.com");
    private static final byte[] EVENT_FRAME = event(new byte[] {(byte) 0xbf, (byte) 0xff});

    /**
     * What legacy codegen generates for an rpcv2Cbor operation with an input event stream.
     */
    private static final OperationInfo LEGACY_CHAT = OperationInfo.builder()
                                                                  .requestUri("/service/ExampleService/operation/Chat")
                                                                  .httpMethod(SdkHttpMethod.POST)
                                                                  .hasExplicitPayloadMember(false)
                                                                  .hasImplicitPayloadMembers(true)
                                                                  .hasPayloadMembers(true)
                                                                  .hasEventStreamingInput(true)
                                                                  .build();

    @ParameterizedTest(name = "greeting {0}")
    @ValueSource(strings = "hi")
    @NullSource
    void initialRequestAndEventsMatchEarlierSdkClients(String greeting) {
        SdkHttpFullRequest legacy = legacyFactory().createProtocolMarshaller(LEGACY_CHAT)
                                                   .marshall(new LegacyChatRequest(greeting));
        SdkHttpFullRequest schema = new RpcV2CborProtocol(SETTINGS).serializeRequest(EventStreamInput.OPERATION,
                                                                                     new EventStreamInput(greeting),
                                                                                     new ExecutionAttributes(),
                                                                                     ENDPOINT);

        Sent legacySent = Sent.throughInterceptor(legacy);
        Sent schemaSent = Sent.throughInterceptor(schema);

        assertThat(schemaSent.headers).isEqualTo(legacySent.headers);
        assertThat(schemaSent.body).isEqualTo(legacySent.body);

        // The comparison is not vacuous: the body is the initial-request message with the input, then the event.
        assertThat(schemaSent.headers).containsEntry("Content-Type",
                                                     Collections.singletonList("application/vnd.amazon.eventstream"));
        Message initialRequest = Message.decode(ByteBuffer.wrap(schemaSent.body));
        assertThat(initialRequest.getHeaders().get(":event-type").getString()).isEqualTo("initial-request");
        assertThat(initialRequest.getHeaders().get(":content-type").getString()).isEqualTo("application/cbor");
        assertThat(TestShapes.CODEC.createDeserializer(ByteBuffer.wrap(initialRequest.getPayload())).readDocument()
                                   .asMap().keySet())
            .containsExactlyElementsOf(greeting == null ? Collections.emptyList()
                                                        : Collections.singletonList("greeting"));
        int eventStart = schemaSent.body.length - EVENT_FRAME.length;
        assertThat(Arrays.copyOfRange(schemaSent.body, eventStart, schemaSent.body.length)).isEqualTo(EVENT_FRAME);
    }

    private static SmithyRpcV2CborProtocolFactory legacyFactory() {
        SdkClientConfiguration configuration =
            SdkClientConfiguration.builder()
                                  .option(SdkClientOption.CLIENT_ENDPOINT_PROVIDER,
                                          ClientEndpointProvider.forEndpointOverride(ENDPOINT))
                                  .build();
        return SmithyRpcV2CborProtocolFactory.builder()
                                             .clientConfiguration(configuration)
                                             .protocol(AwsJsonProtocol.SMITHY_RPC_V2_CBOR)
                                             .protocolVersion("1.1")
                                             .build();
    }

    private static byte[] event(byte[] payload) {
        Map<String, HeaderValue> headers = new HashMap<>();
        headers.put(":message-type", HeaderValue.fromString("event"));
        headers.put(":event-type", HeaderValue.fromString("message"));
        headers.put(":content-type", HeaderValue.fromString("application/cbor"));
        Message message = new Message(headers, payload);
        return BinaryUtils.copyAllBytesFrom(message.toByteBuffer());
    }

    /**
     * The headers and body of a request after {@link EventStreamInitialRequestInterceptor}, which the request pipeline
     * calls with the marshalled request, its content as the request body (without a {@code Content-Length}, so the
     * marshalled content provider itself), and the encoded events as the async request body.
     */
    private static final class Sent {
        private final Map<String, List<String>> headers;
        private final byte[] body;

        private Sent(Map<String, List<String>> headers, byte[] body) {
            this.headers = headers;
            this.body = body;
        }

        static Sent throughInterceptor(SdkHttpFullRequest request) {
            assertThat(request.firstMatchingHeader("Content-Length")).isEmpty();
            String contentType = request.firstMatchingHeader("Content-Type").orElse("");
            RequestBody requestBody = RequestBody.fromContentProvider(request.contentStreamProvider().get(), 0,
                                                                      contentType);
            AsyncRequestBody events = AsyncRequestBody.fromBytes(EVENT_FRAME);
            ExecutionAttributes attributes =
                new ExecutionAttributes().putAttribute(SdkInternalExecutionAttribute.HAS_INITIAL_REQUEST_EVENT, true);
            Context.ModifyHttpRequest context = new HttpRequestContext(request, requestBody, events);

            EventStreamInitialRequestInterceptor interceptor = new EventStreamInitialRequestInterceptor();
            AsyncRequestBody body = interceptor.modifyAsyncHttpContent(context, attributes).get();
            SdkHttpRequest sent = interceptor.modifyHttpRequest(context, attributes);

            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            body.subscribe(buffer -> {
                byte[] chunk = BinaryUtils.copyBytesFrom(buffer);
                bytes.write(chunk, 0, chunk.length);
            }).join();
            return new Sent(sent.headers(), bytes.toByteArray());
        }
    }

    private static final class HttpRequestContext implements Context.ModifyHttpRequest {
        private final SdkHttpFullRequest request;
        private final RequestBody requestBody;
        private final AsyncRequestBody asyncRequestBody;

        private HttpRequestContext(SdkHttpFullRequest request, RequestBody requestBody,
                                   AsyncRequestBody asyncRequestBody) {
            this.request = request;
            this.requestBody = requestBody;
            this.asyncRequestBody = asyncRequestBody;
        }

        @Override
        public SdkRequest request() {
            return null;
        }

        @Override
        public SdkHttpRequest httpRequest() {
            return request;
        }

        @Override
        public Optional<RequestBody> requestBody() {
            return Optional.of(requestBody);
        }

        @Override
        public Optional<AsyncRequestBody> asyncRequestBody() {
            return Optional.of(asyncRequestBody);
        }
    }

    /**
     * The input of {@code Chat} as legacy codegen generates it: one payload member, {@code greeting}, and no field for
     * the event stream.
     */
    private static final class LegacyChatRequest implements SdkPojo {
        private static final SdkField<String> GREETING =
            SdkField.<String>builder(MarshallingType.STRING)
                    .memberName("Greeting")
                    .getter(pojo -> ((LegacyChatRequest) pojo).greeting)
                    .setter((pojo, value) -> {
                    })
                    .traits(LocationTrait.builder().location(MarshallLocation.PAYLOAD).locationName("greeting").build())
                    .build();

        private final String greeting;

        private LegacyChatRequest(String greeting) {
            this.greeting = greeting;
        }

        @Override
        public List<SdkField<?>> sdkFields() {
            return Collections.singletonList(GREETING);
        }

        @Override
        public Map<String, SdkField<?>> sdkFieldNameToField() {
            return Collections.singletonMap("greeting", GREETING);
        }
    }
}
