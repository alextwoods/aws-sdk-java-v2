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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static software.amazon.awssdk.services.bedrockruntime.EventStreamStubs.stubResponse;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.EventStreamStubs.CapturedRequest;
import software.amazon.awssdk.services.bedrockruntime.EventStreamStubs.Frames;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlockDeltaEvent;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseStreamMetadataEvent;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseStreamOutput;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseStreamResponse;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseStreamResponseHandler;
import software.amazon.awssdk.services.bedrockruntime.model.MessageStartEvent;
import software.amazon.awssdk.services.bedrockruntime.model.MessageStopEvent;
import software.amazon.awssdk.services.bedrockruntime.model.ModelStreamErrorException;
import software.amazon.awssdk.services.bedrockruntime.model.StopReason;

/**
 * Functional tests of {@code ConverseStream}, an output event stream on restJson1, against a mocked HTTP client that
 * replies with event-stream frames.
 */
@ExtendWith(MockitoExtension.class)
class ConverseStreamFunctionalTest {
    private static final String REQUEST_ID = "4b7c6a2e-55f3-4bb4-9a1e-7a1d1c0f3e21";
    private static final String MODEL_ID = "anthropic.claude-test";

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
    void converseStream_deliversEachEventToItsVisitorMethod() throws Exception {
        byte[] frames = new Frames()
            .event("messageStart", "{\"role\":\"assistant\"}")
            .event("contentBlockDelta", "{\"delta\":{\"text\":\"Hello\"},\"contentBlockIndex\":0}")
            .event("messageStop", "{\"stopReason\":\"end_turn\",\"additionalModelResponseFields\":{\"k\":\"v\"}}")
            .event("metadata", "{\"usage\":{\"inputTokens\":3,\"outputTokens\":5,\"totalTokens\":8},"
                               + "\"metrics\":{\"latencyMs\":42}}")
            .toByteArray();
        CompletableFuture<CapturedRequest> request = stubResponse(httpClient, eventStreamResponse(), frames);

        List<MessageStartEvent> starts = new ArrayList<>();
        List<ContentBlockDeltaEvent> deltas = new ArrayList<>();
        List<MessageStopEvent> stops = new ArrayList<>();
        List<ConverseStreamMetadataEvent> metadata = new ArrayList<>();
        AtomicReference<ConverseStreamResponse> response = new AtomicReference<>();
        ConverseStreamResponseHandler handler =
            ConverseStreamResponseHandler.builder()
                                         .onResponse(response::set)
                                         .subscriber(ConverseStreamResponseHandler.Visitor.builder()
                                                                                         .onMessageStart(starts::add)
                                                                                         .onContentBlockDelta(deltas::add)
                                                                                         .onMessageStop(stops::add)
                                                                                         .onMetadata(metadata::add)
                                                                                         .build())
                                         .build();

        client.converseStream(r -> r.modelId(MODEL_ID)
                                    .messages(m -> m.role(ConversationRole.USER).content(ContentBlock.fromText("Hi"))),
                              handler)
              .get(10, TimeUnit.SECONDS);

        CapturedRequest captured = request.get(10, TimeUnit.SECONDS);
        assertThat(captured.request().method()).isEqualTo(SdkHttpMethod.POST);
        assertThat(captured.request().encodedPath()).isEqualTo("/model/" + MODEL_ID + "/converse-stream");
        assertThat(new String(captured.body(), StandardCharsets.UTF_8))
            .isEqualTo("{\"messages\":[{\"role\":\"user\",\"content\":[{\"text\":\"Hi\"}]}]}");

        assertThat(response.get().responseMetadata().requestId()).isEqualTo(REQUEST_ID);
        assertThat(response.get().sdkHttpResponse().statusCode()).isEqualTo(200);
        assertThat(starts).extracting(MessageStartEvent::role).containsExactly(ConversationRole.ASSISTANT);
        assertThat(deltas).hasSize(1);
        assertThat(deltas.get(0).delta().text()).isEqualTo("Hello");
        assertThat(deltas.get(0).contentBlockIndex()).isZero();
        assertThat(stops).hasSize(1);
        assertThat(stops.get(0).stopReason()).isEqualTo(StopReason.END_TURN);
        assertThat(stops.get(0).additionalModelResponseFields())
            .isEqualTo(Document.mapBuilder().putString("k", "v").build());
        assertThat(metadata).hasSize(1);
        assertThat(metadata.get(0).usage().inputTokens()).isEqualTo(3);
        assertThat(metadata.get(0).usage().outputTokens()).isEqualTo(5);
        assertThat(metadata.get(0).usage().totalTokens()).isEqualTo(8);
        assertThat(metadata.get(0).metrics().latencyMs()).isEqualTo(42L);
    }

    @Test
    void converseStream_modeledExceptionEvent_failsWithTheModeledException() {
        byte[] frames = new Frames()
            .event("messageStart", "{\"role\":\"assistant\"}")
            .exception("modelStreamErrorException",
                       "{\"message\":\"boom\",\"originalStatusCode\":500,\"originalMessage\":\"model failed\"}")
            .toByteArray();
        stubResponse(httpClient, eventStreamResponse(), frames);

        // exceptionOccurred is called twice, on the legacy path as on the schema path: first by the response transformer
        // with the service exception, then by the client method with the CompletionException of the call.
        AtomicReference<Throwable> reported = new AtomicReference<>();
        ConverseStreamResponseHandler handler = ConverseStreamResponseHandler.builder()
                                                                             .onError(t -> reported.compareAndSet(null, t))
                                                                             .subscriber(e -> { })
                                                                             .build();

        assertThatThrownBy(() -> converseStream(handler))
            .isInstanceOfSatisfying(ModelStreamErrorException.class, e -> {
                assertThat(e.statusCode()).isEqualTo(424);
                assertThat(e.requestId()).isEqualTo(REQUEST_ID);
                assertThat(e.originalStatusCode()).isEqualTo(500);
                assertThat(e.originalMessage()).isEqualTo("model failed");
                assertThat(e.awsErrorDetails().errorCode()).isEqualTo("modelStreamErrorException");
                assertThat(e.awsErrorDetails().errorMessage()).isEqualTo("boom");
                assertThat(e.awsErrorDetails().serviceName()).isEqualTo("bedrock");
            });
        assertThat(reported.get()).isInstanceOf(ModelStreamErrorException.class);
    }

    @Test
    void converseStream_unknownEvent_goesToVisitDefault() throws Throwable {
        byte[] frames = new Frames()
            .event("someFutureEvent", "{\"foo\":\"bar\"}")
            .event("messageStart", "{\"role\":\"assistant\"}")
            .toByteArray();
        stubResponse(httpClient, eventStreamResponse(), frames);

        List<ConverseStreamOutput> unknown = new ArrayList<>();
        AtomicInteger known = new AtomicInteger();
        ConverseStreamResponseHandler handler =
            ConverseStreamResponseHandler.builder()
                                         .subscriber(ConverseStreamResponseHandler.Visitor.builder()
                                                                                         .onDefault(unknown::add)
                                                                                         .onMessageStart(e -> known.incrementAndGet())
                                                                                         .build())
                                         .build();

        converseStream(handler);

        assertThat(unknown).containsExactly(ConverseStreamOutput.UNKNOWN);
        assertThat(known).hasValue(1);
    }

    /**
     * Calls the operation and throws its failure without the {@link ExecutionException} and {@link CompletionException}
     * wrappers. On restJson1 the future fails with a {@code CompletionException} around the service exception, on the
     * legacy path as on the schema path.
     */
    private void converseStream(ConverseStreamResponseHandler handler) throws Throwable {
        try {
            client.converseStream(r -> r.modelId(MODEL_ID), handler).get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            while (cause instanceof CompletionException && cause.getCause() != null) {
                cause = cause.getCause();
            }
            throw cause;
        }
    }

    private static SdkHttpResponse eventStreamResponse() {
        return SdkHttpResponse.builder()
                              .statusCode(200)
                              .putHeader("Content-Type", "application/vnd.amazon.eventstream")
                              .putHeader("x-amzn-RequestId", REQUEST_ID)
                              .build();
    }
}
