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

package software.amazon.awssdk.services.transcribestreaming;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static software.amazon.awssdk.services.transcribestreaming.EventStreamStubs.signedEvents;
import static software.amazon.awssdk.services.transcribestreaming.EventStreamStubs.stubResponse;

import io.reactivex.Flowable;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.transcribestreaming.EventStreamStubs.CapturedRequest;
import software.amazon.awssdk.services.transcribestreaming.EventStreamStubs.Frames;
import software.amazon.awssdk.services.transcribestreaming.model.AudioEvent;
import software.amazon.awssdk.services.transcribestreaming.model.AudioStream;
import software.amazon.awssdk.services.transcribestreaming.model.BadRequestException;
import software.amazon.awssdk.services.transcribestreaming.model.LanguageCode;
import software.amazon.awssdk.services.transcribestreaming.model.MediaEncoding;
import software.amazon.awssdk.services.transcribestreaming.model.Result;
import software.amazon.awssdk.services.transcribestreaming.model.StartStreamTranscriptionRequest;
import software.amazon.awssdk.services.transcribestreaming.model.StartStreamTranscriptionResponse;
import software.amazon.awssdk.services.transcribestreaming.model.StartStreamTranscriptionResponseHandler;
import software.amazon.awssdk.services.transcribestreaming.model.TranscriptEvent;

/**
 * Functional tests of {@code StartStreamTranscription}, a bidirectional event stream on restJson1 with header-bound
 * request and response members and the legacy event generation scheme ({@code AudioEvent} and
 * {@code TranscriptEvent} are the event classes), against a mocked HTTP client that replies with event-stream frames.
 */
@ExtendWith(MockitoExtension.class)
class StartStreamTranscriptionFunctionalTest {
    private static final String REQUEST_ID = "0f6a3b2c-8d1e-4e7a-9b3f-2c5d6e7f8a9b";
    private static final String SESSION_ID = "6d3c2f1a-0b9e-4c8d-a7f6-e5d4c3b2a190";

    @Mock
    private SdkAsyncHttpClient httpClient;

    private TranscribeStreamingAsyncClient client;

    @BeforeEach
    void setUp() {
        client = TranscribeStreamingAsyncClient.builder()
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
    void startStreamTranscription_sendsAudioFramesAndDecodesTheResponse() throws Exception {
        byte[] frames = new Frames()
            .event("TranscriptEvent", "{\"Transcript\":{\"Results\":[{\"ResultId\":\"r1\",\"StartTime\":0.5,"
                                      + "\"EndTime\":1.25,\"IsPartial\":false,"
                                      + "\"Alternatives\":[{\"Transcript\":\"hello world\"}]}]}}")
            .toByteArray();
        CompletableFuture<CapturedRequest> request = stubResponse(httpClient, transcriptionResponse(), frames);

        AtomicReference<StartStreamTranscriptionResponse> response = new AtomicReference<>();
        List<TranscriptEvent> events = new ArrayList<>();
        StartStreamTranscriptionResponseHandler handler =
            StartStreamTranscriptionResponseHandler.builder()
                                                   .onResponse(response::set)
                                                   .subscriber(StartStreamTranscriptionResponseHandler.Visitor
                                                                   .builder()
                                                                   .onTranscriptEvent(events::add)
                                                                   .build())
                                                   .build();

        client.startStreamTranscription(transcriptionRequest(), audio(new byte[] {1, 2, 3}, new byte[] {4, 5}), handler)
              .get(10, TimeUnit.SECONDS);

        CapturedRequest captured = request.get(10, TimeUnit.SECONDS);
        SdkHttpRequest httpRequest = captured.request();
        assertThat(httpRequest.encodedPath()).isEqualTo("/stream-transcription");
        assertThat(httpRequest.firstMatchingHeader("x-amzn-transcribe-language-code")).hasValue("en-US");
        assertThat(httpRequest.firstMatchingHeader("x-amzn-transcribe-sample-rate")).hasValue("16000");
        assertThat(httpRequest.firstMatchingHeader("x-amzn-transcribe-media-encoding")).hasValue("pcm");
        assertThat(httpRequest.firstMatchingHeader("x-amzn-transcribe-session-id")).hasValue(SESSION_ID);
        List<Message> audioEvents = signedEvents(captured.body());
        assertThat(audioEvents).hasSize(2);
        assertAudioEvent(audioEvents.get(0), new byte[] {1, 2, 3});
        assertAudioEvent(audioEvents.get(1), new byte[] {4, 5});

        assertThat(response.get().requestId()).isEqualTo(REQUEST_ID);
        assertThat(response.get().languageCode()).isEqualTo(LanguageCode.EN_US);
        assertThat(response.get().mediaSampleRateHertz()).isEqualTo(16000);
        assertThat(response.get().mediaEncoding()).isEqualTo(MediaEncoding.PCM);
        assertThat(response.get().sessionId()).isEqualTo(SESSION_ID);
        assertThat(response.get().responseMetadata().requestId()).isEqualTo(REQUEST_ID);

        assertThat(events).hasSize(1);
        List<Result> results = events.get(0).transcript().results();
        assertThat(results).hasSize(1);
        assertThat(results.get(0).resultId()).isEqualTo("r1");
        assertThat(results.get(0).startTime()).isEqualTo(0.5);
        assertThat(results.get(0).endTime()).isEqualTo(1.25);
        assertThat(results.get(0).isPartial()).isFalse();
        assertThat(results.get(0).alternatives().get(0).transcript()).isEqualTo("hello world");
    }

    @Test
    void startStreamTranscription_exceptionEvent_failsWithTheModeledException() {
        byte[] frames = new Frames()
            .exception("BadRequestException", "{\"Message\":\"unsupported audio\"}")
            .toByteArray();
        stubResponse(httpClient, transcriptionResponse(), frames);

        // exceptionOccurred is called twice, on the legacy path as on the schema path: first by the response transformer
        // with the service exception, then by the client method with the CompletionException of the call.
        AtomicReference<Throwable> reported = new AtomicReference<>();
        StartStreamTranscriptionResponseHandler handler =
            StartStreamTranscriptionResponseHandler.builder()
                                                   .onError(t -> reported.compareAndSet(null, t))
                                                   .subscriber(e -> { })
                                                   .build();

        assertThatThrownBy(() -> startStreamTranscription(handler))
            .isInstanceOfSatisfying(BadRequestException.class, e -> {
                assertThat(e.statusCode()).isEqualTo(400);
                assertThat(e.requestId()).isEqualTo(REQUEST_ID);
                assertThat(e.getMessage()).startsWith("unsupported audio");
                assertThat(e.awsErrorDetails().errorCode()).isEqualTo("BadRequestException");
                assertThat(e.awsErrorDetails().errorMessage()).isEqualTo("unsupported audio");
                assertThat(e.awsErrorDetails().serviceName()).isEqualTo("transcribe");
            });
        assertThat(reported.get()).isInstanceOf(BadRequestException.class);
    }

    /**
     * Calls the operation and throws its failure without the {@link ExecutionException} and {@link CompletionException}
     * wrappers. On restJson1 the future fails with a {@code CompletionException} around the service exception, on the
     * legacy path as on the schema path.
     */
    private void startStreamTranscription(StartStreamTranscriptionResponseHandler handler) throws Throwable {
        try {
            client.startStreamTranscription(transcriptionRequest(), audio(new byte[] {1}), handler)
                  .get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            while (cause instanceof CompletionException && cause.getCause() != null) {
                cause = cause.getCause();
            }
            throw cause;
        }
    }

    private static void assertAudioEvent(Message event, byte[] audio) {
        assertThat(event.getHeaders().get(":message-type").getString()).isEqualTo("event");
        assertThat(event.getHeaders().get(":event-type").getString()).isEqualTo("AudioEvent");
        assertThat(event.getHeaders().get(":content-type").getString()).isEqualTo("application/octet-stream");
        assertThat(event.getPayload()).isEqualTo(audio);
    }

    private static StartStreamTranscriptionRequest transcriptionRequest() {
        return StartStreamTranscriptionRequest.builder()
                                              .languageCode(LanguageCode.EN_US)
                                              .mediaSampleRateHertz(16000)
                                              .mediaEncoding(MediaEncoding.PCM)
                                              .sessionId(SESSION_ID)
                                              .build();
    }

    private static Flowable<AudioStream> audio(byte[]... chunks) {
        List<AudioStream> events = new ArrayList<>();
        for (byte[] chunk : chunks) {
            events.add(AudioEvent.builder().audioChunk(SdkBytes.fromByteArray(chunk)).build());
        }
        return Flowable.fromIterable(events);
    }

    private static SdkHttpResponse transcriptionResponse() {
        return SdkHttpResponse.builder()
                              .statusCode(200)
                              .putHeader("Content-Type", "application/vnd.amazon.eventstream")
                              .putHeader("x-amzn-request-id", REQUEST_ID)
                              .putHeader("x-amzn-RequestId", REQUEST_ID)
                              .putHeader("x-amzn-transcribe-language-code", "en-US")
                              .putHeader("x-amzn-transcribe-sample-rate", "16000")
                              .putHeader("x-amzn-transcribe-media-encoding", "pcm")
                              .putHeader("x-amzn-transcribe-session-id", SESSION_ID)
                              .build();
    }
}
