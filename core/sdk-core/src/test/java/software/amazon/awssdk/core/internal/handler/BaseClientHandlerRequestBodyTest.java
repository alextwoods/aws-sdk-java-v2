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

package software.amazon.awssdk.core.internal.handler;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.handler.ClientExecutionParams;
import software.amazon.awssdk.core.http.ExecutionContext;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptorChain;
import software.amazon.awssdk.core.interceptor.InterceptorContext;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.metrics.NoOpMetricCollector;
import software.amazon.awssdk.utils.IoUtils;
import utils.ValidSdkObjects;

/**
 * The {@link RequestBody} interceptors see after marshalling keeps the marshalled body's buffer visible
 * ({@link ContentStreamProvider#contentAsByteBufferOrNull()}) when the buffer holds exactly the request's
 * {@code Content-Length} bytes, and still limits its stream to the {@code Content-Length}.
 */
class BaseClientHandlerRequestBodyTest {
    private static final byte[] BODY = "{\"TableName\":\"t\"}".getBytes(StandardCharsets.UTF_8);

    @Test
    void bufferBody_withMatchingContentLength_staysVisibleThroughTheInterceptorRequestBody() throws IOException {
        RequestBody body = interceptorBody(ContentStreamProvider.fromByteArrayUnsafe(BODY), String.valueOf(BODY.length));

        ByteBuffer buffer = body.contentStreamProvider().contentAsByteBufferOrNull();
        assertThat(buffer).isNotNull();
        assertThat(buffer.array()).as("the marshalled array, not a copy").isSameAs(BODY);
        assertThat(buffer.remaining()).isEqualTo(BODY.length);
        assertThat(body.optionalContentLength()).hasValue((long) BODY.length);
        assertThat(read(body.contentStreamProvider())).isEqualTo(BODY);
    }

    @Test
    void bufferBody_withAnotherContentLength_hidesTheBufferAndTruncatesTheStream() throws IOException {
        RequestBody body = interceptorBody(ContentStreamProvider.fromByteArrayUnsafe(BODY), "4");

        assertThat(body.contentStreamProvider().contentAsByteBufferOrNull()).isNull();
        assertThat(read(body.contentStreamProvider())).containsExactly(BODY[0], BODY[1], BODY[2], BODY[3]);
    }

    @Test
    void streamingBody_hasNoBuffer() throws IOException {
        RequestBody body = interceptorBody(() -> new ByteArrayInputStream(BODY), String.valueOf(BODY.length));

        assertThat(body.contentStreamProvider().contentAsByteBufferOrNull()).isNull();
        assertThat(read(body.contentStreamProvider())).isEqualTo(BODY);
    }

    @Test
    void bufferBody_withoutContentLength_isTheMarshalledProvider() {
        ContentStreamProvider provider = ContentStreamProvider.fromByteArrayUnsafe(BODY);

        RequestBody body = interceptorBody(provider, null);

        assertThat(body.contentStreamProvider()).isSameAs(provider);
    }

    /**
     * Runs the marshalling step of a client handler with a marshaller that returns a request with {@code provider} as
     * its body, and returns the request body an {@code afterMarshalling} interceptor sees.
     */
    private static RequestBody interceptorBody(ContentStreamProvider provider, String contentLength) {
        SdkHttpFullRequest.Builder request = SdkHttpFullRequest.builder()
                                                               .method(SdkHttpMethod.POST)
                                                               .host("dynamodb.us-east-1.amazonaws.com")
                                                               .protocol("https")
                                                               .contentStreamProvider(provider);
        if (contentLength != null) {
            request.putHeader("Content-Length", contentLength);
        }
        SdkHttpFullRequest marshalled = request.build();

        AtomicReference<RequestBody> seen = new AtomicReference<>();
        ExecutionInterceptor interceptor = new ExecutionInterceptor() {
            @Override
            public void afterMarshalling(Context.AfterMarshalling context, ExecutionAttributes executionAttributes) {
                seen.set(context.requestBody().orElse(null));
            }
        };
        SdkRequest sdkRequest = ValidSdkObjects.sdkRequest();
        ExecutionContext executionContext =
            ExecutionContext.builder()
                            .interceptorChain(new ExecutionInterceptorChain(Collections.singletonList(interceptor)))
                            .interceptorContext(InterceptorContext.builder().request(sdkRequest).build())
                            .executionAttributes(new ExecutionAttributes())
                            .metricCollector(NoOpMetricCollector.create())
                            .build();
        ClientExecutionParams<SdkRequest, SdkResponse> params =
            new ClientExecutionParams<SdkRequest, SdkResponse>().withMarshaller(r -> marshalled);

        BaseClientHandler.finalizeSdkHttpFullRequest(params, executionContext, sdkRequest,
                                                     SdkClientConfiguration.builder().build());

        assertThat(seen.get()).isNotNull();
        return seen.get();
    }

    private static byte[] read(ContentStreamProvider provider) throws IOException {
        try (InputStream stream = provider.newStream()) {
            return IoUtils.toByteArray(stream);
        }
    }
}
