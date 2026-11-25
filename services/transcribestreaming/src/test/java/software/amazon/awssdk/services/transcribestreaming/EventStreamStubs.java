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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.eventstream.MessageDecoder;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.http.async.AsyncExecuteRequest;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.http.async.SdkAsyncHttpResponseHandler;
import software.amazon.awssdk.utils.BinaryUtils;

/**
 * Stubs a mocked {@link SdkAsyncHttpClient} with an event-stream response and captures the request, for the functional
 * tests of the Transcribe Streaming event-stream operations.
 */
final class EventStreamStubs {
    private EventStreamStubs() {
    }

    /**
     * Makes the client collect the whole request body and then reply with the response headers and the frames.
     *
     * @return the request and its body bytes, completed when the request body completes
     */
    static CompletableFuture<CapturedRequest> stubResponse(SdkAsyncHttpClient client, SdkHttpResponse response,
                                                           byte[] frames) {
        CompletableFuture<CapturedRequest> captured = new CompletableFuture<>();
        when(client.execute(any(AsyncExecuteRequest.class))).thenAnswer(invocation -> {
            AsyncExecuteRequest request = invocation.getArgument(0, AsyncExecuteRequest.class);
            CompletableFuture<Void> executeFuture = new CompletableFuture<>();
            collect(request).whenComplete((body, error) -> {
                if (error != null) {
                    captured.completeExceptionally(error);
                    executeFuture.completeExceptionally(error);
                    return;
                }
                captured.complete(new CapturedRequest(request.request(), body));
                respond(request.responseHandler(), response, frames, executeFuture);
            });
            return executeFuture;
        });
        return captured;
    }

    private static CompletableFuture<byte[]> collect(AsyncExecuteRequest request) {
        CompletableFuture<byte[]> body = new CompletableFuture<>();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        request.requestContentPublisher().subscribe(new Subscriber<ByteBuffer>() {
            @Override
            public void onSubscribe(Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer buffer) {
                byte[] chunk = BinaryUtils.copyBytesFrom(buffer);
                bytes.write(chunk, 0, chunk.length);
            }

            @Override
            public void onError(Throwable t) {
                body.completeExceptionally(t);
            }

            @Override
            public void onComplete() {
                body.complete(bytes.toByteArray());
            }
        });
        return body;
    }

    private static void respond(SdkAsyncHttpResponseHandler handler, SdkHttpResponse response, byte[] frames,
                                CompletableFuture<Void> executeFuture) {
        handler.onHeaders(response);
        handler.onStream(subscriber -> subscriber.onSubscribe(new Subscription() {
            private boolean done;

            @Override
            public void request(long n) {
                if (done) {
                    return;
                }
                done = true;
                subscriber.onNext(ByteBuffer.wrap(frames));
                subscriber.onComplete();
                executeFuture.complete(null);
            }

            @Override
            public void cancel() {
            }
        }));
    }

    /**
     * Decodes the event messages of a SigV4-signed event-stream request body: each signed envelope holds one encoded
     * event as its payload, and the trailing envelope with an empty payload ends the stream.
     */
    static List<Message> signedEvents(byte[] body) {
        List<Message> events = new ArrayList<>();
        for (Message envelope : decode(body)) {
            if (envelope.getPayload().length > 0) {
                events.addAll(decode(envelope.getPayload()));
            }
        }
        return events;
    }

    static List<Message> decode(byte[] bytes) {
        List<Message> messages = new ArrayList<>();
        new MessageDecoder(messages::add).feed(bytes);
        return messages;
    }

    /**
     * Writes event-stream response frames.
     */
    static final class Frames {
        private final ByteArrayOutputStream frames = new ByteArrayOutputStream();

        Frames event(String eventType, String jsonPayload) {
            Map<String, HeaderValue> headers = new LinkedHashMap<>();
            headers.put(":message-type", HeaderValue.fromString("event"));
            headers.put(":event-type", HeaderValue.fromString(eventType));
            headers.put(":content-type", HeaderValue.fromString("application/json"));
            return write(headers, jsonPayload);
        }

        Frames exception(String exceptionType, String jsonPayload) {
            Map<String, HeaderValue> headers = new LinkedHashMap<>();
            headers.put(":message-type", HeaderValue.fromString("exception"));
            headers.put(":exception-type", HeaderValue.fromString(exceptionType));
            headers.put(":content-type", HeaderValue.fromString("application/json"));
            return write(headers, jsonPayload);
        }

        private Frames write(Map<String, HeaderValue> headers, String payload) {
            new Message(headers, payload.getBytes(StandardCharsets.UTF_8)).encode(frames);
            return this;
        }

        byte[] toByteArray() {
            return frames.toByteArray();
        }
    }

    static final class CapturedRequest {
        private final SdkHttpRequest request;
        private final byte[] body;

        private CapturedRequest(SdkHttpRequest request, byte[] body) {
            this.request = request;
            this.body = body;
        }

        SdkHttpRequest request() {
            return request;
        }

        byte[] body() {
            return body;
        }
    }
}
