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

package software.amazon.awssdk.schemaserde.eventstream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.async.SdkPublisher;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.legacyeventstreamrestxml.LegacyEventStreamRestXmlAsyncClient;
import software.amazon.awssdk.services.schemaeventstreamrestxml.SchemaEventStreamRestXmlAsyncClient;
import software.amazon.awssdk.services.schemaeventstreamrestxml.model.Nested;
import software.amazon.awssdk.services.schemaeventstreamrestxml.model.OutputEvents;
import software.amazon.awssdk.services.schemaeventstreamrestxml.model.OutputStreamResponse;
import software.amazon.awssdk.services.schemaeventstreamrestxml.model.OutputStreamResponseHandler;
import software.amazon.awssdk.services.schemaeventstreamrestxml.model.SchemaEventStreamRestXmlException;

/**
 * The legacy {@code test/protocol-tests} {@code RestXmlEventStreamProtocolTest}, against the schema-serde restXml
 * client, plus the root element of a structure {@code eventPayload} member, compared with the legacy client.
 */
class RestXmlEventStreamProtocolTest {
    @RegisterExtension
    static WireMockExtension wireMock =
        WireMockExtension.newInstance().options(wireMockConfig().dynamicPort().bindAddress("127.0.0.1")).build();

    private static final Region REGION = Region.US_WEST_2;
    private static final AwsCredentialsProvider CREDENTIALS = StaticCredentialsProvider.create(
        AwsBasicCredentials.create("akid", "skid"));

    private SchemaEventStreamRestXmlAsyncClient client;
    private URI endpoint;

    @BeforeEach
    void setup() {
        endpoint = URI.create("http://127.0.0.1:" + wireMock.getPort());
        client = SchemaEventStreamRestXmlAsyncClient.builder()
                                                    .endpointOverride(endpoint)
                                                    .region(REGION)
                                                    .credentialsProvider(CREDENTIALS)
                                                    .build();
    }

    @AfterEach
    void teardown() {
        client.close();
    }

    @Test
    void eventStreamOperation_unmarshallsHeaderMembersIntoResponse() {
        String expectedValue = "HelloEventStreams";
        wireMock.stubFor(any(anyUrl()).willReturn(
            aResponse().withStatus(200)
                       .withHeader("X-Response-Header", expectedValue)
                       .withBody(encode(event("SomeUnknownEvent", new byte[0])))));

        TestHandler testHandler = new TestHandler();
        client.outputStream(r -> {
        }, testHandler).join();

        assertThat(testHandler.receivedResponse.responseHeader()).isEqualTo(expectedValue);
    }

    @Test
    void unknownEventType_unmarshallsToUnknown() {
        stub(event("SomeUnknownEvent", new byte[0]));

        TestHandler testHandler = new TestHandler();
        client.outputStream(r -> {
        }, testHandler).join();

        assertThat(testHandler.receivedEvents).containsExactly(OutputEvents.UNKNOWN);
        assertThat(testHandler.receivedEvents.get(0).sdkEventType()).isEqualTo(OutputEvents.EventType.UNKNOWN_TO_SDK_VERSION);
    }

    @Test
    void eventPayloadEvent_unmarshallsToEventPayloadEvent() {
        stub(event(OutputEvents.EventType.STRING_EVENT.toString(), utf8("<Foo>bar</Foo>")));

        TestHandler testHandler = new TestHandler();
        client.outputStream(r -> {
        }, testHandler).join();

        assertThat(testHandler.receivedEvents)
            .containsExactly(OutputEvents.stringEventBuilder().stringPayload("<Foo>bar</Foo>").build());
        assertThat(testHandler.receivedEvents.get(0).sdkEventType()).isEqualTo(OutputEvents.EventType.STRING_EVENT);
    }

    @Test
    void secondEventPayloadEvent_unmarshallsToSecondEventPayloadEvent() {
        stub(event(OutputEvents.EventType.SECOND_STRING_EVENT.toString(), utf8("<Foo>bar</Foo>")));

        TestHandler testHandler = new TestHandler();
        client.outputStream(r -> {
        }, testHandler).join();

        assertThat(testHandler.receivedEvents)
            .containsExactly(OutputEvents.secondStringEventBuilder().stringPayload("<Foo>bar</Foo>").build());
        assertThat(testHandler.receivedEvents.get(0).sdkEventType())
            .isEqualTo(OutputEvents.EventType.SECOND_STRING_EVENT);
    }

    @Test
    void nonEventPayloadEvent_unmarshallsToNonEventPayloadEvent() {
        stub(event(OutputEvents.EventType.IMPLICIT_EVENT.toString(),
                   utf8("<ImplicitEvent><Foo>baz</Foo></ImplicitEvent>")));

        TestHandler testHandler = new TestHandler();
        client.outputStream(r -> {
        }, testHandler).join();

        assertThat(testHandler.receivedEvents).containsExactly(OutputEvents.implicitEventBuilder().foo("baz").build());
        assertThat(testHandler.receivedEvents.get(0).sdkEventType()).isEqualTo(OutputEvents.EventType.IMPLICIT_EVENT);
    }

    @Test
    void structureEventPayloadEvent_rootElementNamedAfterTheShape_unmarshallsTheStructure() {
        stub(event(OutputEvents.EventType.STRUCT_EVENT.toString(), utf8("<Nested><Foo>foo</Foo><Bar>1</Bar></Nested>")));

        TestHandler testHandler = new TestHandler();
        client.outputStream(r -> {
        }, testHandler).join();

        assertThat(testHandler.receivedEvents)
            .containsExactly(OutputEvents.structEventBuilder()
                                         .structPayload(Nested.builder().foo("foo").bar(1).build())
                                         .build());
    }

    /**
     * The root element of a structure {@code eventPayload} member's payload is not checked by either client: the
     * schema client reads the same structure as the legacy client whatever the element is named.
     */
    @Test
    void structureEventPayloadEvent_anyRootElement_readAsTheLegacyClientReadsIt() throws Exception {
        for (String root : new String[] {"Nested", "StructPayload", "SomethingElse"}) {
            stub(event(OutputEvents.EventType.STRUCT_EVENT.toString(),
                       utf8("<" + root + "><Foo>foo</Foo><Bar>1</Bar></" + root + ">")));

            TestHandler testHandler = new TestHandler();
            client.outputStream(r -> {
            }, testHandler).join();
            List<Object> legacyEvents = legacyEvents();

            assertThat(testHandler.receivedEvents).as(root).hasSize(1);
            assertThat(legacyEvents).as(root).hasSize(1);
            Nested schemaPayload = ((software.amazon.awssdk.services.schemaeventstreamrestxml.model.StructEvent)
                                        testHandler.receivedEvents.get(0)).structPayload();
            software.amazon.awssdk.services.legacyeventstreamrestxml.model.Nested legacyPayload =
                ((software.amazon.awssdk.services.legacyeventstreamrestxml.model.StructEvent) legacyEvents.get(0))
                    .structPayload();
            assertThat(schemaPayload.foo()).as(root).isEqualTo(legacyPayload.foo()).isEqualTo("foo");
            assertThat(schemaPayload.bar()).as(root).isEqualTo(legacyPayload.bar()).isEqualTo(1);
        }
    }

    @Test
    void errorResponse_unmarshalledCorrectly() {
        wireMock.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(500)));

        TestHandler testHandler = new TestHandler();
        CompletableFuture<Void> responseFuture = client.outputStream(r -> {
        }, testHandler);

        assertThatThrownBy(responseFuture::join).hasCauseInstanceOf(SchemaEventStreamRestXmlException.class);
    }

    private List<Object> legacyEvents() throws Exception {
        List<Object> events = Collections.synchronizedList(new ArrayList<>());
        try (LegacyEventStreamRestXmlAsyncClient legacy = LegacyEventStreamRestXmlAsyncClient.builder()
                                                                                              .endpointOverride(endpoint)
                                                                                              .region(REGION)
                                                                                              .credentialsProvider(CREDENTIALS)
                                                                                              .build()) {
            ResponseRecorder recorder = new ResponseRecorder();
            legacy.outputStream(r -> {
            }, recorder.as(software.amazon.awssdk.services.legacyeventstreamrestxml.model.OutputStreamResponseHandler.class))
                  .join();
            recorder.awaitStreamEnd();
            events.addAll(recorder.events());
        }
        return events;
    }

    private static void stub(Message event) {
        wireMock.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200).withBody(encode(event))));
    }

    private static byte[] encode(Message message) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        message.encode(baos);
        return baos.toByteArray();
    }

    private static Message event(String type, byte[] payload) {
        Map<String, HeaderValue> headers = new HashMap<>();
        headers.put(":message-type", HeaderValue.fromString("event"));
        headers.put(":event-type", HeaderValue.fromString(type));
        return new Message(headers, payload);
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static class TestHandler implements OutputStreamResponseHandler {
        private final List<OutputEvents> receivedEvents = new ArrayList<>();
        private OutputStreamResponse receivedResponse;

        @Override
        public void responseReceived(OutputStreamResponse response) {
            this.receivedResponse = response;
        }

        @Override
        public void onEventStream(SdkPublisher<OutputEvents> publisher) {
            publisher.subscribe(receivedEvents::add);
        }

        @Override
        public void exceptionOccurred(Throwable throwable) {
        }

        @Override
        public void complete() {
        }
    }
}
