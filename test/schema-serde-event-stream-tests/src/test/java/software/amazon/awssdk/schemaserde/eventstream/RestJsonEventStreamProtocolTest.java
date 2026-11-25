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
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.reactivex.Flowable;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.schemaeventstreamrestjson.SchemaEventStreamRestJsonAsyncClient;
import software.amazon.awssdk.services.schemaeventstreamrestjson.SchemaEventStreamRestJsonAsyncClientBuilder;
import software.amazon.awssdk.services.schemaeventstreamrestjson.model.InputEvents;

/**
 * The legacy {@code test/protocol-tests} {@code RestJsonEventStreamProtocolTest}, against the schema-serde restJson1
 * client. The legacy test calls the generated {@code transform} event marshallers, which schema-serde clients do not
 * have, so this one sends each event through the client and reads the message inside the signed envelope.
 */
class RestJsonEventStreamProtocolTest {
    @RegisterExtension
    static WireMockExtension wireMock =
        WireMockExtension.newInstance().options(wireMockConfig().dynamicPort().bindAddress("127.0.0.1")).build();

    private static final String EVENT_CONTENT_TYPE_HEADER = ":content-type";

    private final CapturingAsyncHttpClient http = new CapturingAsyncHttpClient();
    private SchemaEventStreamRestJsonAsyncClient client;

    @BeforeEach
    void setup() {
        http.respondWith(EventStreamRequestParityTest.response(WireProtocol.REST_JSON, "InputStream"));
        client = clientBuilder().httpClient(http).endpointOverride(URI.create("http://localhost:8080")).build();
    }

    @AfterEach
    void teardown() {
        client.close();
    }

    @Test
    void implicitPayloadAndHeaders_payloadMemberPresent() {
        Message event = send(InputEvents.implicitEventBuilder()
                                        .foo("hello rest-json")
                                        .headerMember("hello rest-json")
                                        .build());

        assertThat(event.getHeaders().get(EVENT_CONTENT_TYPE_HEADER)).isEqualTo(HeaderValue.fromString("application/json"));
        assertThat(event.getHeaders().get("HeaderMember")).isEqualTo(HeaderValue.fromString("hello rest-json"));
        assertThat(contentAsString(event)).isEqualTo("{\"Foo\":\"hello rest-json\"}");
    }

    @Test
    void implicitPayloadAndHeaders_payloadMemberNotPresent() {
        Message event = send(InputEvents.implicitEventBuilder()
                                        .headerMember("hello rest-json")
                                        .build());

        assertThat(event.getHeaders().get(EVENT_CONTENT_TYPE_HEADER)).isEqualTo(HeaderValue.fromString("application/json"));
        assertThat(contentAsString(event)).isEqualTo("{}");
    }

    @Test
    void blobAndHeadersEvent() {
        Message event = send(InputEvents.blobEventBuilder()
                                        .headerMember("hello rest-json")
                                        .blobPayload(SdkBytes.fromUtf8String("hello rest-json"))
                                        .build());

        assertThat(event.getHeaders().get(EVENT_CONTENT_TYPE_HEADER))
            .isEqualTo(HeaderValue.fromString("application/octet-stream"));
        assertThat(event.getHeaders().get("HeaderMember")).isEqualTo(HeaderValue.fromString("hello rest-json"));
        assertThat(contentAsString(event)).isEqualTo("hello rest-json");
    }

    @Test
    void containsEmptyEvent_shouldEncodeSuccessfully() {
        wireMock.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200)));
        try (SchemaEventStreamRestJsonAsyncClient wireMockClient =
                 clientBuilder().endpointOverride(URI.create("http://127.0.0.1:" + wireMock.getPort())).build()) {
            wireMockClient.inputStream(b -> {
            }, Flowable.fromArray(InputEvents.stringEventBuilder().stringPayload("test").build(),
                                  InputEvents.emptyEventBuilder().build())).join();
        }

        wireMock.verify(postRequestedFor(anyUrl())
                            .withHeader("Content-Type", equalTo("application/vnd.amazon.eventstream")));
    }

    @Test
    void stringAndHeadersEvent() {
        Message event = send(InputEvents.stringEventBuilder()
                                        .headerMember("hello rest-json")
                                        .stringPayload("hello rest-json")
                                        .build());

        assertThat(event.getHeaders().get(EVENT_CONTENT_TYPE_HEADER)).isEqualTo(HeaderValue.fromString("text/plain"));
        assertThat(contentAsString(event)).isEqualTo("hello rest-json");
    }

    @Test
    void headersOnly() {
        Message event = send(InputEvents.headersOnlyEventBuilder()
                                        .headerMember("hello rest-json")
                                        .build());

        assertThat(event.getHeaders().keySet()).doesNotContain(EVENT_CONTENT_TYPE_HEADER);
        assertThat(event.getHeaders().get("HeaderMember")).isEqualTo(HeaderValue.fromString("hello rest-json"));
        assertThat(contentAsString(event)).isEqualTo("");
    }

    private Message send(InputEvents event) {
        client.inputStream(r -> {
        }, Flowable.just(event)).join();
        List<Message> messages = EventFrames.unwrapSigned(http.onlyRequest().body());
        assertThat(messages).hasSize(1);
        Message message = messages.get(0);
        assertThat(message.getHeaders().get(":message-type")).isEqualTo(HeaderValue.fromString("event"));
        return message;
    }

    private static SchemaEventStreamRestJsonAsyncClientBuilder clientBuilder() {
        return SchemaEventStreamRestJsonAsyncClient.builder()
                                                   .region(Region.US_WEST_2)
                                                   .credentialsProvider(StaticCredentialsProvider.create(
                                                       AwsBasicCredentials.create("akid", "skid")));
    }

    private static String contentAsString(Message message) {
        return new String(message.getPayload(), StandardCharsets.UTF_8);
    }
}
