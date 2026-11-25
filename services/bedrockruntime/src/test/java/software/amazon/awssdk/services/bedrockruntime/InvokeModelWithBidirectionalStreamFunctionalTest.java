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

package software.amazon.awssdk.services.bedrockruntime;

import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.services.bedrockruntime.EventStreamStubs.signedEvents;
import static software.amazon.awssdk.services.bedrockruntime.EventStreamStubs.stubResponse;

import io.reactivex.Flowable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.EventStreamStubs.CapturedRequest;
import software.amazon.awssdk.services.bedrockruntime.EventStreamStubs.Frames;
import software.amazon.awssdk.services.bedrockruntime.model.BidirectionalOutputPayloadPart;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelWithBidirectionalStreamInput;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelWithBidirectionalStreamResponseHandler;
import software.amazon.awssdk.utils.BinaryUtils;

/**
 * Functional tests of {@code InvokeModelWithBidirectionalStream}, a bidirectional event stream on restJson1: the
 * published input events reach the HTTP client as encoded, SigV4-signed frames, and the response frames reach the
 * visitor.
 */
@ExtendWith(MockitoExtension.class)
class InvokeModelWithBidirectionalStreamFunctionalTest {
    private static final String MODEL_ID = "amazon.nova-sonic-test";

    @Mock
    private SdkAsyncHttpClient httpClient;

    private BedrockRuntimeAsyncClient client;

    @BeforeEach
    void setUp() {
        client = BedrockRuntimeAsyncClient.builder()
                                          .region(Region.US_EAST_1)
                                          .credentialsProvider(StaticCredentialsProvider.create(
                                              AwsBasicCredentials.create("akid", "skid")))
                                          .httpClient(httpClient)
                                          .build();
    }

    @AfterEach
    void tearDown() {
        client.close();
    }

    @Test
    void bidirectionalStream_encodesInputEventsAndDecodesOutputEvents() throws Exception {
        byte[] frames = new Frames()
            .event("chunk", chunkPayload("first answer"))
            .event("chunk", chunkPayload("second answer"))
            .toByteArray();
        SdkHttpResponse response = SdkHttpResponse.builder()
                                                  .statusCode(200)
                                                  .putHeader("Content-Type", "application/vnd.amazon.eventstream")
                                                  .putHeader("x-amzn-RequestId", "request-id")
                                                  .build();
        CompletableFuture<CapturedRequest> request = stubResponse(httpClient, response, frames);

        Flowable<InvokeModelWithBidirectionalStreamInput> input = Flowable.just(
            InvokeModelWithBidirectionalStreamInput.chunkBuilder().bytes(SdkBytes.fromUtf8String("hello")).build(),
            InvokeModelWithBidirectionalStreamInput.chunkBuilder().bytes(SdkBytes.fromUtf8String("world")).build());
        List<String> answers = new ArrayList<>();
        InvokeModelWithBidirectionalStreamResponseHandler handler =
            InvokeModelWithBidirectionalStreamResponseHandler
                .builder()
                .subscriber(InvokeModelWithBidirectionalStreamResponseHandler.Visitor
                                .builder()
                                .onChunk((BidirectionalOutputPayloadPart c) -> answers.add(c.bytes().asUtf8String()))
                                .build())
                .build();

        client.invokeModelWithBidirectionalStream(r -> r.modelId(MODEL_ID), input, handler).get(10, TimeUnit.SECONDS);

        CapturedRequest captured = request.get(10, TimeUnit.SECONDS);
        assertThat(captured.request().encodedPath()).isEqualTo("/model/" + MODEL_ID + "/invoke-with-bidirectional-stream");
        assertThat(captured.request().firstMatchingHeader("Content-Type")).hasValue("application/vnd.amazon.eventstream");
        List<Message> events = signedEvents(captured.body());
        assertThat(events).hasSize(2);
        assertChunkEvent(events.get(0), "hello");
        assertChunkEvent(events.get(1), "world");
        assertThat(answers).containsExactly("first answer", "second answer");
    }

    private static void assertChunkEvent(Message event, String text) {
        assertThat(event.getHeaders().get(":message-type").getString()).isEqualTo("event");
        assertThat(event.getHeaders().get(":event-type").getString()).isEqualTo("chunk");
        assertThat(event.getHeaders().get(":content-type").getString()).isEqualTo("application/json");
        assertThat(new String(event.getPayload(), StandardCharsets.UTF_8)).isEqualTo(chunkPayload(text));
    }

    private static String chunkPayload(String text) {
        return "{\"bytes\":\"" + BinaryUtils.toBase64(text.getBytes(StandardCharsets.UTF_8)) + "\"}";
    }
}
