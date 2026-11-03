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

import io.reactivex.Flowable;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.async.AsyncExecuteRequest;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.http.async.SdkAsyncHttpResponseHandler;

/**
 * An HTTP client that records each request with its whole body and then answers with the scripted response: a
 * status, headers and the body as a sequence of buffers (one event-stream message each). It answers once the request
 * body is complete, so it serves calls whose input event publisher is finite.
 */
final class CapturingAsyncHttpClient implements SdkAsyncHttpClient {
    private final List<CapturedRequest> requests = Collections.synchronizedList(new ArrayList<>());
    private volatile ScriptedResponse response = ScriptedResponse.builder().build();

    void respondWith(ScriptedResponse response) {
        this.response = response;
    }

    List<CapturedRequest> requests() {
        synchronized (requests) {
            return new ArrayList<>(requests);
        }
    }

    CapturedRequest onlyRequest() {
        List<CapturedRequest> captured = requests();
        if (captured.size() != 1) {
            throw new AssertionError("Expected one request, but the client sent " + captured.size());
        }
        return captured.get(0);
    }

    void reset() {
        requests.clear();
    }

    @Override
    public CompletableFuture<Void> execute(AsyncExecuteRequest request) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        ScriptedResponse scripted = this.response;
        SdkAsyncHttpResponseHandler handler = request.responseHandler();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        Publisher<ByteBuffer> content = request.requestContentPublisher();
        if (content == null) {
            content = Flowable.empty();
        }
        content.subscribe(new Subscriber<ByteBuffer>() {
            @Override
            public void onSubscribe(Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer buffer) {
                ByteBuffer copy = buffer.asReadOnlyBuffer();
                byte[] bytes = new byte[copy.remaining()];
                copy.get(bytes);
                synchronized (body) {
                    body.write(bytes, 0, bytes.length);
                }
            }

            @Override
            public void onError(Throwable t) {
                handler.onError(t);
                done.completeExceptionally(t);
            }

            @Override
            public void onComplete() {
                byte[] bytes;
                synchronized (body) {
                    bytes = body.toByteArray();
                }
                requests.add(new CapturedRequest(request.request(), bytes));
                respond(scripted, handler, done);
            }
        });
        return done;
    }

    private static void respond(ScriptedResponse scripted, SdkAsyncHttpResponseHandler handler, CompletableFuture<Void> done) {
        SdkHttpFullResponse.Builder headers = SdkHttpFullResponse.builder().statusCode(scripted.statusCode);
        scripted.headers.forEach(headers::putHeader);
        handler.onHeaders(headers.build());
        handler.onStream(Flowable.fromIterable(scripted.body)
                                 .map(ByteBuffer::asReadOnlyBuffer)
                                 .doOnComplete(() -> done.complete(null))
                                 .doOnError(done::completeExceptionally));
    }

    @Override
    public String clientName() {
        return "Capturing";
    }

    @Override
    public void close() {
    }

    /**
     * A request the client sent: the request line and headers, and the bytes of its body.
     */
    static final class CapturedRequest {
        private final SdkHttpRequest request;
        private final byte[] body;

        CapturedRequest(SdkHttpRequest request, byte[] body) {
            this.request = request;
            this.body = body;
        }

        SdkHttpRequest request() {
            return request;
        }

        byte[] body() {
            return body.clone();
        }

        /**
         * The request headers by name, without {@code User-Agent}: it is not signed and names the client's service.
         */
        Map<String, List<String>> headersWithoutUserAgent() {
            Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            headers.putAll(request.headers());
            headers.remove("User-Agent");
            return headers;
        }
    }

    /**
     * The response of the client: a status, headers and the body as a sequence of buffers.
     */
    static final class ScriptedResponse {
        private final int statusCode;
        private final Map<String, String> headers;
        private final List<ByteBuffer> body;

        private ScriptedResponse(Builder builder) {
            this.statusCode = builder.statusCode;
            this.headers = new TreeMap<>(builder.headers);
            this.body = new ArrayList<>(builder.body);
        }

        static Builder builder() {
            return new Builder();
        }

        static final class Builder {
            private int statusCode = 200;
            private final Map<String, String> headers = new TreeMap<>();
            private final List<ByteBuffer> body = new ArrayList<>();

            Builder statusCode(int statusCode) {
                this.statusCode = statusCode;
                return this;
            }

            Builder header(String name, String value) {
                headers.put(name, value);
                return this;
            }

            Builder body(ByteBuffer part) {
                body.add(part);
                return this;
            }

            Builder body(List<ByteBuffer> parts) {
                body.addAll(parts);
                return this;
            }

            ScriptedResponse build() {
                return new ScriptedResponse(this);
            }
        }
    }
}
