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

package software.amazon.awssdk.core.internal.http.pipeline.stages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static software.amazon.awssdk.core.client.config.SdkClientOption.SYNC_HTTP_CLIENT;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.http.ExecutionContext;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.core.internal.InternalCoreExecutionAttribute;
import software.amazon.awssdk.core.internal.http.HttpClientDependencies;
import software.amazon.awssdk.core.internal.http.RequestExecutionContext;
import software.amazon.awssdk.core.internal.http.timers.TimeoutTracker;
import software.amazon.awssdk.core.internal.metrics.RequestBodyMetrics;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.http.ExecutableHttpRequest;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.metrics.MetricCollector;
import software.amazon.awssdk.metrics.NoOpMetricCollector;
import software.amazon.awssdk.utils.IoUtils;
import utils.ValidSdkObjects;

/**
 * A body backed by a buffer reaches the sync HTTP client with that buffer visible
 * ({@link ContentStreamProvider#contentAsByteBufferOrNull()}) when it holds exactly the request's {@code Content-Length}
 * bytes, and the request body metrics count the bytes the HTTP client sent from it.
 */
class MakeHttpRequestStageZeroCopyTest {
    private static final byte[] BODY = "{\"TableName\":\"t\"}".getBytes(StandardCharsets.UTF_8);

    @Test
    void bufferBody_withMatchingContentLength_isForwardedAndCountedAtHeadersRead() throws Exception {
        RecordingHttpClient client = new RecordingHttpClient(ContentStreamProvider::contentAsByteBufferOrNull);
        RequestExecutionContext context = context();

        execute(client, request(ContentStreamProvider.fromByteArrayUnsafe(BODY), (long) BODY.length), context);

        ByteBuffer sent = client.buffer.get();
        assertThat(sent).isNotNull();
        assertThat(sent.array()).as("the body's own array, not a copy").isSameAs(BODY);
        assertThat(sent.remaining()).isEqualTo(BODY.length);

        RequestBodyMetrics metrics = metrics(context);
        long headersRead = context.executionAttributes()
                                  .getAttribute(SdkInternalExecutionAttribute.HEADERS_READ_END_NANO_TIME);
        assertThat(metrics.bytesWritten()).hasValue(BODY.length);
        assertThat(metrics.firstByteWrittenNanoTime()).hasValue(headersRead);
        assertThat(metrics.lastByteWrittenNanoTime()).hasValue(headersRead);
    }

    @Test
    void bufferBody_withoutContentLength_isForwarded() throws Exception {
        RecordingHttpClient client = new RecordingHttpClient(ContentStreamProvider::contentAsByteBufferOrNull);
        RequestExecutionContext context = context();

        execute(client, request(ContentStreamProvider.fromByteArrayUnsafe(BODY), null), context);

        assertThat(client.buffer.get()).isNotNull();
        assertThat(client.buffer.get().array()).isSameAs(BODY);
        assertThat(metrics(context).bytesWritten()).hasValue(BODY.length);
    }

    @Test
    void bufferBody_withAnotherContentLength_isHiddenAndTheStreamChecksTheLength() throws Exception {
        RecordingHttpClient longer = new RecordingHttpClient(ContentStreamProvider::contentAsByteBufferOrNull);
        execute(longer, request(ContentStreamProvider.fromByteArrayUnsafe(BODY), BODY.length + 1L), context());
        assertThat(longer.buffer.get()).isNull();
        assertThatThrownBy(() -> read(longer.provider.get())).isInstanceOf(IllegalStateException.class)
                                                              .hasMessageContaining("fewer bytes");

        RecordingHttpClient shorter = new RecordingHttpClient(ContentStreamProvider::contentAsByteBufferOrNull);
        execute(shorter, request(ContentStreamProvider.fromByteArrayUnsafe(BODY), 4L), context());
        assertThat(shorter.buffer.get()).isNull();
        assertThat(read(shorter.provider.get())).containsExactly(BODY[0], BODY[1], BODY[2], BODY[3]);
    }

    @Test
    void bufferBody_readThroughTheStream_isCountedByTheStreamOnly() throws Exception {
        RequestExecutionContext context = context();
        RecordingHttpClient client = new RecordingHttpClient(provider -> {
            provider.contentAsByteBufferOrNull();
            return ByteBuffer.wrap(read(provider));
        });

        execute(client, request(ContentStreamProvider.fromByteArrayUnsafe(BODY), (long) BODY.length), context);

        assertThat(metrics(context).bytesWritten()).as("not counted twice").hasValue(BODY.length);
    }

    @Test
    void streamingBody_hasNoBufferAndIsCountedByTheStream() throws Exception {
        RequestExecutionContext context = context();
        RecordingHttpClient client = new RecordingHttpClient(provider -> {
            assertThat(provider.contentAsByteBufferOrNull()).isNull();
            return ByteBuffer.wrap(read(provider));
        });

        execute(client, request(() -> new ByteArrayInputStream(BODY), (long) BODY.length), context);

        assertThat(client.buffer.get().array()).isEqualTo(BODY);
        assertThat(metrics(context).bytesWritten()).hasValue(BODY.length);
    }

    @Test
    void bufferBody_notTakenByTheHttpClient_isNotCounted() throws Exception {
        RequestExecutionContext context = context();
        RecordingHttpClient client = new RecordingHttpClient(provider -> null);

        execute(client, request(ContentStreamProvider.fromByteArrayUnsafe(BODY), (long) BODY.length), context);

        assertThat(metrics(context).bytesWritten()).hasValue(0);
        assertThat(metrics(context).firstByteWrittenNanoTime()).hasValue(0);
    }

    @Test
    void bufferBody_noOpMetricCollector_isForwardedAndNotCounted() throws Exception {
        RecordingHttpClient client = new RecordingHttpClient(ContentStreamProvider::contentAsByteBufferOrNull);
        RequestExecutionContext context = context(NoOpMetricCollector.create());
        execute(client, request(ContentStreamProvider.fromByteArrayUnsafe(BODY), (long) BODY.length), context);

        assertThat(client.buffer.get().array()).isSameAs(BODY);
        assertThat(metrics(context).bytesWritten()).hasValue(0);
        assertThat(context.executionAttributes().getAttribute(SdkInternalExecutionAttribute.HEADERS_READ_END_NANO_TIME))
            .isNull();
    }

    @Test
    void bufferBody_noOpMetricCollectorWithAnotherContentLength_isHiddenAndTheStreamChecksTheLength() throws Exception {
        RecordingHttpClient client = new RecordingHttpClient(ContentStreamProvider::contentAsByteBufferOrNull);
        RequestExecutionContext context = context(NoOpMetricCollector.create());
        execute(client, request(ContentStreamProvider.fromByteArrayUnsafe(BODY), BODY.length + 1L), context);

        assertThat(client.buffer.get()).isNull();
        assertThatThrownBy(() -> read(client.provider.get())).isInstanceOf(IllegalStateException.class)
                                                              .hasMessageContaining("fewer bytes");
        assertThat(metrics(context).bytesWritten()).hasValue(0);
    }

    private static void execute(SdkHttpClient client, SdkHttpFullRequest request, RequestExecutionContext context)
        throws Exception {
        SdkClientConfiguration config = SdkClientConfiguration.builder().option(SYNC_HTTP_CLIENT, client).build();
        new MakeHttpRequestStage(HttpClientDependencies.builder().clientConfiguration(config).build())
            .execute(request, context);
    }

    private static SdkHttpFullRequest request(ContentStreamProvider provider, Long contentLength) {
        SdkHttpFullRequest.Builder builder = SdkHttpFullRequest.builder()
                                                               .method(SdkHttpMethod.POST)
                                                               .host("dynamodb.us-east-1.amazonaws.com")
                                                               .protocol("https")
                                                               .contentStreamProvider(provider);
        if (contentLength != null) {
            builder.putHeader("Content-Length", String.valueOf(contentLength));
        }
        return builder.build();
    }

    private static RequestExecutionContext context() {
        return context(MetricCollector.create("ApiCallAttempt"));
    }

    private static RequestExecutionContext context(MetricCollector attemptMetricCollector) {
        ExecutionAttributes attributes = new ExecutionAttributes();
        attributes.putAttribute(InternalCoreExecutionAttribute.REQUEST_BODY_METRICS, new RequestBodyMetrics());
        ExecutionContext executionContext = ExecutionContext.builder().executionAttributes(attributes).build();
        RequestExecutionContext context = RequestExecutionContext.builder()
                                                                 .originalRequest(ValidSdkObjects.sdkRequest())
                                                                 .executionContext(executionContext)
                                                                 .build();
        context.attemptMetricCollector(attemptMetricCollector);
        context.apiCallAttemptTimeoutTracker(mock(TimeoutTracker.class));
        context.apiCallTimeoutTracker(mock(TimeoutTracker.class));
        return context;
    }

    private static RequestBodyMetrics metrics(RequestExecutionContext context) {
        return context.executionAttributes().getAttribute(InternalCoreExecutionAttribute.REQUEST_BODY_METRICS);
    }

    private static byte[] read(ContentStreamProvider provider) {
        try (InputStream stream = provider.newStream()) {
            return IoUtils.toByteArray(stream);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * An HTTP client that sends the body the way {@code send} does (it returns the bytes sent, or null if it sent
     * nothing) and returns an empty 200 response.
     */
    private static final class RecordingHttpClient implements SdkHttpClient {
        private final Function<ContentStreamProvider, ByteBuffer> send;
        private final AtomicReference<ContentStreamProvider> provider = new AtomicReference<>();
        private final AtomicReference<ByteBuffer> buffer = new AtomicReference<>();

        private RecordingHttpClient(Function<ContentStreamProvider, ByteBuffer> send) {
            this.send = send;
        }

        @Override
        public ExecutableHttpRequest prepareRequest(HttpExecuteRequest request) {
            return new ExecutableHttpRequest() {
                @Override
                public HttpExecuteResponse call() {
                    ContentStreamProvider body = request.contentStreamProvider().orElse(null);
                    provider.set(body);
                    buffer.set(body == null ? null : send.apply(body));
                    SdkHttpFullResponse response = SdkHttpFullResponse.builder().statusCode(200).build();
                    return HttpExecuteResponse.builder()
                                              .response(response)
                                              .responseBody(AbortableInputStream.create(
                                                  new ByteArrayInputStream(new byte[0])))
                                              .build();
                }

                @Override
                public void abort() {
                }
            };
        }

        @Override
        public void close() {
        }
    }
}
