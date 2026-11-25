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

package software.amazon.awssdk.awscore.eventstream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.reactivex.Flowable;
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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.core.async.SdkPublisher;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.exception.SdkServiceException;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;
import software.amazon.awssdk.core.protocol.VoidSdkResponse;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.http.SdkHttpFullResponse;

/**
 * Tests {@link EventStreamAsyncResponseTransformer.Builder#messageDecoder}: with a decoder set, the raw messages reach
 * it instead of the response handlers. {@link EventStreamAsyncResponseTransformerTest} covers the transformer without a
 * decoder.
 */
public class EventStreamAsyncResponseTransformerMessageDecoderTest {
    private static final String SERVICE_NAME = "ExampleService";

    @Test
    public void initialResponseEventsAndExceptionReachTheDecoderAsRawMessages() {
        Message initialResponse = event("initial-response", "{\"greeting\":\"hi\"}");
        Message first = event("message", "{\"text\":\"one\"}");
        Message second = event("message", "{\"text\":\"two\"}");
        Message exception = message(headers(":message-type", "exception", ":exception-type", "Boom"), "{}");
        RecordingDecoder decoder = new RecordingDecoder();
        RecordingHandler handler = new RecordingHandler();

        Throwable failure = run(decoder, handler, initialResponse, first, second, exception);

        assertThat(decoder.calls).containsExactly("initialResponse", "event", "event", "error");
        assertThat(decoder.messages).containsExactly(initialResponse, first, second, exception);
        assertThat(handler.response).isEqualTo("initial:{\"greeting\":\"hi\"}");
        assertThat(handler.events).containsExactly("event:{\"text\":\"one\"}", "event:{\"text\":\"two\"}");
        assertThat(handler.exceptions).containsExactly(decoder.error);
        assertThat(failure).isSameAs(decoder.error);
        assertThat(handler.completed).isFalse();
    }

    @Test
    public void errorMessageReachesTheDecoder() {
        Message error = message(headers(":message-type", "error", ":error-code", "InternalError",
                                        ":error-message", "Something broke"), "");
        RecordingDecoder decoder = new RecordingDecoder();
        RecordingHandler handler = new RecordingHandler();

        Throwable failure = run(decoder, handler, error);

        assertThat(decoder.calls).containsExactly("error");
        assertThat(decoder.messages).containsExactly(error);
        assertThat(handler.exceptions).containsExactly(decoder.error);
        assertThat(failure).isSameAs(decoder.error);
    }

    @Test
    public void typedHeadersReachTheDecoderIntact() {
        Instant timestamp = Instant.ofEpochMilli(1_700_000_000_123L);
        byte[] blob = {1, 2, 3};
        Map<String, HeaderValue> headers = headers(":message-type", "event", ":event-type", "message");
        headers.put("count", HeaderValue.fromInteger(42));
        headers.put("at", HeaderValue.fromTimestamp(timestamp));
        headers.put("data", HeaderValue.fromByteArray(blob));
        RecordingDecoder decoder = new RecordingDecoder();
        RecordingHandler handler = new RecordingHandler();

        Throwable failure = run(decoder, handler, message(headers, "{}"));

        assertThat(failure).isNull();
        assertThat(handler.completed).isTrue();
        Map<String, HeaderValue> received = decoder.messages.get(0).getHeaders();
        assertThat(received.get("count").getInteger()).isEqualTo(42);
        assertThat(received.get("at").getTimestamp()).isEqualTo(timestamp);
        assertThat(received.get("data").getByteArray()).containsExactly(blob);
    }

    @Test
    public void contextHasTheRequestIdsOfTheResponseAndTheServiceName() {
        RecordingDecoder decoder = new RecordingDecoder();
        RecordingHandler handler = new RecordingHandler();
        SdkHttpFullResponse httpResponse = SdkHttpFullResponse.builder()
                                                              .statusCode(200)
                                                              .putHeader("x-amzn-RequestId", "req-1")
                                                              .putHeader("x-amz-id-2", "ext-1")
                                                              .build();
        SdkResponse response = VoidSdkResponse.builder().sdkHttpResponse(httpResponse).build();

        AsyncResponseTransformer<SdkResponse, Void> transformer = transformer(decoder, handler);
        CompletableFuture<Void> done = transformer.prepare();
        transformer.onResponse(response);
        transformer.onStream(SdkPublisher.adapt(Flowable.just(event("message", "{}").toByteBuffer())));
        done.join();

        EventStreamMessageDecoder.Context context = decoder.contexts.get(0);
        assertThat(context.requestId()).isEqualTo("req-1");
        assertThat(context.extendedRequestId()).isEqualTo("ext-1");
        assertThat(context.executionAttributes().getAttribute(SdkExecutionAttribute.SERVICE_NAME))
            .isEqualTo(SERVICE_NAME);
    }

    @Test
    public void contextHasNoRequestIdsWithoutAResponse() {
        RecordingDecoder decoder = new RecordingDecoder();

        run(decoder, new RecordingHandler(), event("message", "{}"));

        assertThat(decoder.contexts.get(0).requestId()).isNull();
        assertThat(decoder.contexts.get(0).extendedRequestId()).isNull();
    }

    @Test
    public void messageOfAnUnknownTypeIsDropped() {
        Message unknown = message(headers(":message-type", "something-new"), "{}");
        Message event = event("message", "{}");
        RecordingDecoder decoder = new RecordingDecoder();
        RecordingHandler handler = new RecordingHandler();

        Throwable failure = run(decoder, handler, unknown, event);

        assertThat(failure).isNull();
        assertThat(decoder.messages).containsExactly(event);
        assertThat(handler.events).hasSize(1);
        assertThat(handler.completed).isTrue();
    }

    @Test
    public void decoderExceptionSurfacesOnceThroughExceptionOccurred() {
        IllegalStateException boom = new IllegalStateException("cannot decode");
        RecordingDecoder decoder = new RecordingDecoder() {
            @Override
            public String decodeEvent(Message message, Context context) {
                throw boom;
            }
        };
        RecordingHandler handler = new RecordingHandler();

        Throwable failure = run(decoder, handler, event("message", "{}"), event("message", "{}"));

        assertThat(handler.exceptions).hasSize(1);
        assertThat(handler.exceptions.get(0)).isInstanceOf(SdkClientException.class).hasCause(boom);
        assertThat(failure).isSameAs(handler.exceptions.get(0));
        assertThat(handler.events).isEmpty();
        assertThat(handler.completed).isFalse();
    }

    @Test
    public void handlersAreNotUsedWhenADecoderIsSet() {
        RecordingDecoder decoder = new RecordingDecoder();
        RecordingHandler handler = new RecordingHandler();
        AsyncResponseTransformer<SdkResponse, Void> transformer =
            EventStreamAsyncResponseTransformer.<String, String>builder()
                                               .eventStreamResponseHandler(handler)
                                               .initialResponseHandler((r, a) -> {
                                                   throw new AssertionError("initial response handler called");
                                               })
                                               .eventResponseHandler((r, a) -> {
                                                   throw new AssertionError("event handler called");
                                               })
                                               .exceptionResponseHandler((r, a) -> {
                                                   throw new AssertionError("exception handler called");
                                               })
                                               .messageDecoder(decoder)
                                               .future(new CompletableFuture<>())
                                               .serviceName(SERVICE_NAME)
                                               .build();

        CompletableFuture<Void> done = transformer.prepare();
        transformer.onStream(SdkPublisher.adapt(Flowable.just(event("initial-response", "{}").toByteBuffer(),
                                                              event("message", "{}").toByteBuffer())));
        done.join();

        assertThat(decoder.calls).containsExactly("initialResponse", "event");
        assertThat(handler.completed).isTrue();
    }

    /**
     * Pins the transformer without a decoder: the response handlers receive the message headers as strings, so a typed
     * header fails the stream before a handler is called.
     */
    @Test
    public void withoutADecoder_aTypedHeaderStillFailsTheStream() {
        Map<String, HeaderValue> headers = headers(":message-type", "event", ":event-type", "message");
        headers.put("count", HeaderValue.fromInteger(42));
        List<String> handled = new ArrayList<>();
        RecordingHandler handler = new RecordingHandler();
        AsyncResponseTransformer<SdkResponse, Void> transformer =
            EventStreamAsyncResponseTransformer.<String, String>builder()
                                               .eventStreamResponseHandler(handler)
                                               .eventResponseHandler((r, a) -> {
                                                   handled.add("event");
                                                   return "event";
                                               })
                                               .future(new CompletableFuture<>())
                                               .serviceName(SERVICE_NAME)
                                               .build();

        CompletableFuture<Void> done = transformer.prepare();
        transformer.onStream(SdkPublisher.adapt(Flowable.just(message(headers, "{}").toByteBuffer())));

        assertThatThrownBy(done::join).isInstanceOf(CompletionException.class)
                                      .hasCauseInstanceOf(SdkClientException.class);
        assertThat(handled).isEmpty();
        assertThat(handler.exceptions).hasSize(1);
        assertThat(handler.exceptions.get(0)).isInstanceOf(SdkClientException.class)
                                             .hasCauseInstanceOf(IllegalStateException.class);
    }

    /**
     * Streams the messages through a transformer with the decoder, and returns the failure of the transform future, or
     * null if it completed normally.
     */
    private static Throwable run(RecordingDecoder decoder, RecordingHandler handler, Message... messages) {
        AsyncResponseTransformer<SdkResponse, Void> transformer = transformer(decoder, handler);
        CompletableFuture<Void> done = transformer.prepare();
        List<ByteBuffer> frames = new ArrayList<>();
        Arrays.stream(messages).forEach(m -> frames.add(m.toByteBuffer()));
        transformer.onStream(SdkPublisher.adapt(Flowable.fromIterable(frames)));
        try {
            done.get(5, TimeUnit.SECONDS);
            return null;
        } catch (ExecutionException e) {
            return e.getCause();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static AsyncResponseTransformer<SdkResponse, Void> transformer(RecordingDecoder decoder,
                                                                           RecordingHandler handler) {
        return EventStreamAsyncResponseTransformer.<String, String>builder()
                                                  .eventStreamResponseHandler(handler)
                                                  .messageDecoder(decoder)
                                                  .future(new CompletableFuture<>())
                                                  .serviceName(SERVICE_NAME)
                                                  .build();
    }

    private static Message event(String eventType, String payload) {
        Map<String, HeaderValue> headers = headers(":message-type", "event", ":event-type", eventType,
                                                   ":content-type", "application/json");
        return message(headers, payload);
    }

    private static Message message(Map<String, HeaderValue> headers, String payload) {
        return new Message(headers, payload.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, HeaderValue> headers(String... namesAndValues) {
        Map<String, HeaderValue> headers = new HashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            headers.put(namesAndValues[i], HeaderValue.fromString(namesAndValues[i + 1]));
        }
        return headers;
    }

    private static class RecordingDecoder implements EventStreamMessageDecoder<String, String> {
        final List<String> calls = Collections.synchronizedList(new ArrayList<>());
        final List<Message> messages = Collections.synchronizedList(new ArrayList<>());
        final List<Context> contexts = Collections.synchronizedList(new ArrayList<>());
        final SdkServiceException error = SdkServiceException.builder().message("decoded error").build();

        @Override
        public String decodeInitialResponse(Message message, Context context) {
            record("initialResponse", message, context);
            return "initial:" + new String(message.getPayload(), StandardCharsets.UTF_8);
        }

        @Override
        public String decodeEvent(Message message, Context context) {
            record("event", message, context);
            return "event:" + new String(message.getPayload(), StandardCharsets.UTF_8);
        }

        @Override
        public Throwable decodeError(Message message, Context context) {
            record("error", message, context);
            return error;
        }

        private void record(String call, Message message, Context context) {
            calls.add(call);
            messages.add(message);
            contexts.add(context);
        }
    }

    private static final class RecordingHandler implements EventStreamResponseHandler<String, String> {
        private final List<String> events = Collections.synchronizedList(new ArrayList<>());
        private final List<Throwable> exceptions = Collections.synchronizedList(new ArrayList<>());
        private volatile String response;
        private volatile boolean completed;

        @Override
        public void responseReceived(String response) {
            this.response = response;
        }

        @Override
        public void onEventStream(SdkPublisher<String> publisher) {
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
}
