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

import static software.amazon.awssdk.http.Header.CONTENT_LENGTH;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Optional;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.core.internal.InternalCoreExecutionAttribute;
import software.amazon.awssdk.core.internal.http.HttpClientDependencies;
import software.amazon.awssdk.core.internal.http.InterruptMonitor;
import software.amazon.awssdk.core.internal.http.RequestExecutionContext;
import software.amazon.awssdk.core.internal.http.pipeline.RequestPipeline;
import software.amazon.awssdk.core.internal.metrics.BytesWrittenTrackingInputStream;
import software.amazon.awssdk.core.internal.metrics.RequestBodyMetrics;
import software.amazon.awssdk.core.internal.util.MetricUtils;
import software.amazon.awssdk.core.metrics.CoreMetric;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.http.ExecutableHttpRequest;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.metrics.MetricCollector;
import software.amazon.awssdk.utils.Logger;
import software.amazon.awssdk.utils.Pair;
import software.amazon.awssdk.utils.io.LengthAwareInputStream;

/**
 * Delegate to the HTTP implementation to make an HTTP request and receive the response.
 */
@SdkInternalApi
public class MakeHttpRequestStage
    implements RequestPipeline<SdkHttpFullRequest, Pair<SdkHttpFullRequest, SdkHttpFullResponse>> {
    private static final Logger LOG = Logger.loggerFor(MakeHttpRequestStage.class);

    private final SdkHttpClient sdkHttpClient;

    public MakeHttpRequestStage(HttpClientDependencies dependencies) {
        this.sdkHttpClient = dependencies.clientConfiguration().option(SdkClientOption.SYNC_HTTP_CLIENT);
    }

    /**
     * Returns the response from executing one httpClientSettings request; or null for retry.
     */
    @Override
    public Pair<SdkHttpFullRequest, SdkHttpFullResponse> execute(SdkHttpFullRequest request,
                                                                 RequestExecutionContext context) throws Exception {
        InterruptMonitor.checkInterrupted();
        HttpExecuteResponse executeResponse = executeHttpRequest(request, context);
        // TODO: Plumb through ExecuteResponse instead
        SdkHttpFullResponse httpResponse = (SdkHttpFullResponse) executeResponse.httpResponse();
        return Pair.of(request, httpResponse.toBuilder().content(executeResponse.responseBody().orElse(null)).build());
    }

    private HttpExecuteResponse executeHttpRequest(SdkHttpFullRequest request, RequestExecutionContext context) throws Exception {
        MetricCollector attemptMetricCollector = context.attemptMetricCollector();

        MetricCollector httpMetricCollector = MetricUtils.createHttpMetricsCollector(context);
        boolean collectsMetrics = MetricUtils.collectsMetrics(attemptMetricCollector);

        TrackingContentStreamProvider body = wrapRequestContentStream(request, context, collectsMetrics);
        if (body != null) {
            request = request.toBuilder().contentStreamProvider(body).build();
        }

        ExecutableHttpRequest requestCallable = sdkHttpClient
            .prepareRequest(HttpExecuteRequest.builder()
                                              .request(request)
                                              .metricCollector(httpMetricCollector)
                                              .contentStreamProvider(request.contentStreamProvider().orElse(null))
                                              .build());

        context.apiCallTimeoutTracker().abortable(requestCallable);
        context.apiCallAttemptTimeoutTracker().abortable(requestCallable);

        if (!collectsMetrics) {
            return requestCallable.call();
        }

        long start = updateMetricCollectionAttributes(context);
        Pair<HttpExecuteResponse, Duration> measuredExecute = MetricUtils.measureDurationUnsafe(requestCallable, start);
        Duration executeDuration = measuredExecute.right();
        attemptMetricCollector.reportMetric(CoreMetric.SERVICE_CALL_DURATION, executeDuration);

        attemptMetricCollector.reportMetric(CoreMetric.TIME_TO_FIRST_BYTE, executeDuration);

        long headersReadEnd = start + executeDuration.toNanos();
        context.executionAttributes().putAttribute(SdkInternalExecutionAttribute.HEADERS_READ_END_NANO_TIME,
                                                   headersReadEnd);
        if (body != null) {
            body.recordBufferWritten(headersReadEnd);
        }

        return measuredExecute.left();
    }

    private TrackingContentStreamProvider wrapRequestContentStream(SdkHttpFullRequest request,
                                                                   RequestExecutionContext context,
                                                                   boolean collectsMetrics) {
        Optional<ContentStreamProvider> contentStreamProvider = request.contentStreamProvider();
        if (!contentStreamProvider.isPresent()) {
            return null;
        }

        RequestBodyMetrics metrics = collectsMetrics
                                     ? context.executionAttributes()
                                              .getAttribute(InternalCoreExecutionAttribute.REQUEST_BODY_METRICS)
                                     : null;
        return new TrackingContentStreamProvider(request, contentStreamProvider.get(), contentLength(request).orElse(null),
                                                 metrics);
    }

    private static long updateMetricCollectionAttributes(RequestExecutionContext context) {
        long now = System.nanoTime();
        context.executionAttributes().putAttribute(SdkInternalExecutionAttribute.API_CALL_ATTEMPT_START_NANO_TIME,
                                                   now);
        return now;
    }

    private static Optional<Long> contentLength(SdkHttpFullRequest request) {
        Optional<String> contentLengthHeader = request.firstMatchingHeader(CONTENT_LENGTH);

        if (contentLengthHeader.isPresent()) {
            try {
                return Optional.of(Long.parseLong(contentLengthHeader.get()));
            } catch (NumberFormatException e) {
                LOG.warn(() -> "Unable to parse 'Content-Length' header. Treating it as non existent.");
            }
        }
        return Optional.empty();
    }

    /**
     * The request body given to the HTTP client.
     *
     * <p>{@link #newStream()} counts the bytes the HTTP client reads (only when metrics are collected) and fails the
     * request if the body is shorter than its {@code Content-Length}. {@link #contentAsByteBufferOrNull()} returns the
     * delegate's buffer only when it holds exactly {@code Content-Length} bytes (or the request has no
     * {@code Content-Length}), so an HTTP client that sends the buffer without a copy sends the bytes the stream would. A
     * buffer of any other length is not returned, so the body is read through the stream and its length check.
     */
    private static final class TrackingContentStreamProvider implements ContentStreamProvider {
        private final SdkHttpFullRequest request;
        private final ContentStreamProvider delegate;
        private final Long contentLength;
        private final RequestBodyMetrics metrics;
        private volatile int bufferBytes = -1;

        private TrackingContentStreamProvider(SdkHttpFullRequest request,
                                              ContentStreamProvider delegate,
                                              Long contentLength,
                                              RequestBodyMetrics metrics) {
            this.request = request;
            this.delegate = delegate;
            this.contentLength = contentLength;
            this.metrics = metrics;
        }

        @Override
        public InputStream newStream() {
            InputStream stream = delegate.newStream();
            if (metrics != null) {
                stream = new BytesWrittenTrackingInputStream(stream, metrics);
            }

            if (contentLength == null) {
                LOG.debug(() -> String.format("Request contains a body but does not have a Content-Length header. Not validating "
                                              + "the amount of data sent to the service: %s", request));
                return stream;
            }

            return new LengthAwareInputStream(stream, contentLength);
        }

        @Override
        public ByteBuffer contentAsByteBufferOrNull() {
            ByteBuffer buffer = delegate.contentAsByteBufferOrNull();
            if (buffer == null || contentLength != null && contentLength != buffer.remaining()) {
                return null;
            }
            bufferBytes = buffer.remaining();
            return buffer;
        }

        /**
         * Records the request bytes written for a body the HTTP client sent from its buffer: no bytes were read from
         * {@link #newStream()}, and the whole buffer was sent by the time the response headers arrived. A single write
         * has no measurable duration, so the first and last byte times are equal and {@code WRITE_THROUGHPUT} is not
         * reported for it, as for a single-buffer body on the asynchronous path.
         */
        private void recordBufferWritten(long headersReadEnd) {
            int bytes = bufferBytes;
            if (bytes <= 0 || metrics == null || metrics.bytesWritten().get() != 0) {
                return;
            }
            metrics.firstByteWrittenNanoTime().compareAndSet(0, headersReadEnd);
            metrics.bytesWritten().addAndGet(bytes);
            metrics.lastByteWrittenNanoTime().set(headersReadEnd);
        }
    }
}
