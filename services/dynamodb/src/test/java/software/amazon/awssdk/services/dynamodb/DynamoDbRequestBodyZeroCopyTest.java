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

package software.amazon.awssdk.services.dynamodb;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.async.SdkPublisher;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.http.ExecutableHttpRequest;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.http.async.AsyncExecuteRequest;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner;
import software.amazon.awssdk.http.auth.spi.signer.HttpSigner;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.PutRequest;
import software.amazon.awssdk.services.dynamodb.model.WriteRequest;
import software.amazon.awssdk.utils.IoUtils;

/**
 * The generated DynamoDB clients (schema-based pipeline, awsJson1_0) hand the HTTP client the body the codec serialized,
 * without a copy (fix-async-body-copy): the sync HTTP client gets a provider whose
 * {@link ContentStreamProvider#contentAsByteBufferOrNull()} is a view of the array interceptors see after marshalling, and
 * the async HTTP client gets that array published as one buffer, on every attempt. An interceptor that reads the body
 * keeps it zero-copy; one that replaces it with a stream-only body is sent as before. Each sent request's SigV4 signature
 * is checked against the bytes the HTTP client received.
 */
class DynamoDbRequestBodyZeroCopyTest {
    private static final AwsBasicCredentials CREDENTIALS = AwsBasicCredentials.create("ak", "sk");
    private static final DateTimeFormatter AMZ_DATE =
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final String PUT_ITEM_JSON = "{\"TableName\":\"t\",\"Item\":{\"id\":{\"S\":\"a\"}}}";
    private static final String BATCH_WRITE_JSON =
        "{\"RequestItems\":{\"t\":[{\"PutRequest\":{\"Item\":{\"id\":{\"S\":\"a\"}}}}]}}";
    private static final String SERVER_ERROR =
        "{\"__type\":\"com.amazonaws.dynamodb.v20120810#InternalServerError\",\"message\":\"busy\"}";

    static Stream<Arguments> calls() {
        return Stream.of(Arguments.of(false, "putItem"), Arguments.of(true, "putItem"),
                         Arguments.of(false, "batchWriteItem"), Arguments.of(true, "batchWriteItem"));
    }

    @Disabled("enabled in FEAT-004")
    @ParameterizedTest(name = "async={0} {1}")
    @MethodSource("calls")
    void untouchedBody_reachesTheHttpClientAsTheMarshalledArrayOnEveryAttempt(boolean async, String operation) {
        BodyInterceptor interceptor = new BodyInterceptor(Mode.NONE);
        List<Attempt> attempts = call(async, operation, interceptor);

        String expected = "putItem".equals(operation) ? PUT_ITEM_JSON : BATCH_WRITE_JSON;
        assertThat(interceptor.marshalledArray).as("the interceptor body exposes the codec's buffer").isNotNull();
        assertThat(attempts).hasSize(2);
        for (Attempt attempt : attempts) {
            assertThat(new String(attempt.body, StandardCharsets.UTF_8)).isEqualTo(expected);
            assertThat(attempt.request.firstMatchingHeader("Content-Length"))
                .hasValue(String.valueOf(attempt.body.length));
            assertThat(attempt.buffers).isNotEmpty().allSatisfy(buffer -> {
                assertThat(buffer).isNotNull();
                assertThat(buffer.hasArray()).isTrue();
                assertThat(buffer.array()).as("the marshalled array, not a copy").isSameAs(interceptor.marshalledArray);
                assertThat(buffer.remaining()).isEqualTo(attempt.body.length);
            });
            assertSignedOver(attempt);
        }
    }

    @Disabled("enabled in FEAT-004")
    @ParameterizedTest(name = "async={0}")
    @ValueSource(booleans = {false, true})
    void interceptorThatReadsTheBody_readsTheBytesAndTheBodyStaysZeroCopy(boolean async) {
        BodyInterceptor interceptor = new BodyInterceptor(Mode.READ);
        List<Attempt> attempts = call(async, "putItem", interceptor);

        assertThat(interceptor.read).containsExactly(PUT_ITEM_JSON);
        for (Attempt attempt : attempts) {
            assertThat(new String(attempt.body, StandardCharsets.UTF_8)).isEqualTo(PUT_ITEM_JSON);
            assertThat(attempt.buffers).isNotEmpty().allSatisfy(buffer -> {
                assertThat(buffer).isNotNull();
                assertThat(buffer.array()).isSameAs(interceptor.marshalledArray);
            });
            assertSignedOver(attempt);
        }
    }

    @ParameterizedTest(name = "async={0}")
    @ValueSource(booleans = {false, true})
    void interceptorThatReplacesTheBodyWithAStream_isSentAsBefore(boolean async) {
        List<Attempt> untouched = call(async, "putItem", new BodyInterceptor(Mode.NONE));
        BodyInterceptor interceptor = new BodyInterceptor(Mode.REPLACE_WITH_STREAM);
        List<Attempt> replaced = call(async, "putItem", interceptor);

        assertThat(replaced).hasSameSizeAs(untouched);
        for (int i = 0; i < replaced.size(); i++) {
            Attempt attempt = replaced.get(i);
            assertThat(attempt.body).isEqualTo(untouched.get(i).body);
            assertThat(attempt.request.firstMatchingHeader("Content-Length"))
                .isEqualTo(untouched.get(i).request.firstMatchingHeader("Content-Length"));
            assertThat(attempt.request.firstMatchingHeader("Content-Type"))
                .isEqualTo(untouched.get(i).request.firstMatchingHeader("Content-Type"));
            if (async) {
                // SimpleHttpContentPublisher reads a stream-only body into a new array, as before the fix.
                assertThat(attempt.buffers).allSatisfy(b -> assertThat(b.array()).isNotSameAs(interceptor.marshalledArray));
            } else {
                assertThat(attempt.buffers).containsOnlyNulls();
            }
            assertSignedOver(attempt);
        }
    }

    /**
     * Re-signs the request the HTTP client received, with the received body as the payload and its {@code X-Amz-Date}
     * as the signing time, and checks that the {@code Authorization} header is the same: the signature covers the bytes
     * that were sent.
     */
    private static void assertSignedOver(Attempt attempt) {
        String amzDate = attempt.request.firstMatchingHeader("X-Amz-Date").get();
        Clock clock = Clock.fixed(Instant.from(AMZ_DATE.parse(amzDate)), ZoneOffset.UTC);
        SdkHttpRequest unsigned = attempt.request.toBuilder().removeHeader("Authorization").removeHeader("X-Amz-Date")
                                                 .build();
        SdkHttpRequest resigned =
            AwsV4HttpSigner.create()
                           .sign(r -> r.identity(CREDENTIALS)
                                       .request(unsigned)
                                       .payload(ContentStreamProvider.fromByteArray(attempt.body))
                                       .putProperty(AwsV4HttpSigner.SERVICE_SIGNING_NAME, "dynamodb")
                                       .putProperty(AwsV4HttpSigner.REGION_NAME, "us-west-2")
                                       .putProperty(HttpSigner.SIGNING_CLOCK, clock))
                           .request();
        assertThat(attempt.request.firstMatchingHeader("Authorization"))
            .isEqualTo(resigned.firstMatchingHeader("Authorization"));
    }

    /**
     * Runs one call whose first attempt fails with a retryable 500, and returns what the HTTP client received per attempt.
     */
    private static List<Attempt> call(boolean async, String operation, BodyInterceptor interceptor) {
        ClientOverrideConfiguration override = ClientOverrideConfiguration.builder()
                                                                          .addExecutionInterceptor(interceptor)
                                                                          .retryStrategy(r -> r.maxAttempts(2))
                                                                          .build();
        StaticCredentialsProvider credentials = StaticCredentialsProvider.create(CREDENTIALS);
        Deque<Integer> statuses = new ArrayDeque<>(Arrays.asList(500, 200));
        if (async) {
            CapturingAsyncHttpClient http = new CapturingAsyncHttpClient(statuses);
            try (DynamoDbAsyncClient client = DynamoDbAsyncClient.builder()
                                                                 .region(Region.US_WEST_2)
                                                                 .credentialsProvider(credentials)
                                                                 .httpClient(http)
                                                                 .overrideConfiguration(override)
                                                                 .build()) {
                if ("putItem".equals(operation)) {
                    client.putItem(r -> r.tableName("t").item(item())).join();
                } else {
                    client.batchWriteItem(r -> r.requestItems(batch())).join();
                }
            }
            return http.attempts;
        }
        CapturingSyncHttpClient http = new CapturingSyncHttpClient(statuses);
        try (DynamoDbClient client = DynamoDbClient.builder()
                                                   .region(Region.US_WEST_2)
                                                   .credentialsProvider(credentials)
                                                   .httpClient(http)
                                                   .overrideConfiguration(override)
                                                   .build()) {
            if ("putItem".equals(operation)) {
                client.putItem(r -> r.tableName("t").item(item()));
            } else {
                client.batchWriteItem(r -> r.requestItems(batch()));
            }
        }
        return http.attempts;
    }

    private static Map<String, AttributeValue> item() {
        return Collections.singletonMap("id", AttributeValue.builder().s("a").build());
    }

    private static Map<String, List<WriteRequest>> batch() {
        WriteRequest put = WriteRequest.builder().putRequest(PutRequest.builder().item(item()).build()).build();
        return Collections.singletonMap("t", Collections.singletonList(put));
    }

    private static byte[] responseBody(int status) {
        return (status == 200 ? "{}" : SERVER_ERROR).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] read(ContentStreamProvider provider) {
        try (InputStream stream = provider.newStream()) {
            return IoUtils.toByteArray(stream);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private enum Mode {
        NONE, READ, REPLACE_WITH_STREAM
    }

    /**
     * Records the array behind the request body interceptors see after marshalling, and reads or replaces the body in
     * {@code modifyHttpContent} according to its mode.
     */
    private static final class BodyInterceptor implements ExecutionInterceptor {
        private final Mode mode;
        private final List<String> read = new CopyOnWriteArrayList<>();
        private volatile byte[] marshalledArray;

        private BodyInterceptor(Mode mode) {
            this.mode = mode;
        }

        @Override
        public void afterMarshalling(Context.AfterMarshalling context, ExecutionAttributes executionAttributes) {
            ByteBuffer buffer = context.requestBody().get().contentStreamProvider().contentAsByteBufferOrNull();
            marshalledArray = buffer == null ? null : buffer.array();
        }

        @Override
        public Optional<RequestBody> modifyHttpContent(Context.ModifyHttpRequest context,
                                                       ExecutionAttributes executionAttributes) {
            RequestBody body = context.requestBody().get();
            if (mode == Mode.READ) {
                read.add(new String(read(body.contentStreamProvider()), StandardCharsets.UTF_8));
            } else if (mode == Mode.REPLACE_WITH_STREAM) {
                ContentStreamProvider original = body.contentStreamProvider();
                ContentStreamProvider streamOnly = original::newStream;
                return Optional.of(RequestBody.fromContentProvider(streamOnly, body.optionalContentLength().get(),
                                                                   body.contentType()));
            }
            return context.requestBody();
        }
    }

    /**
     * What the HTTP client received in one attempt: the request, the body's buffers (sync: two
     * {@code contentAsByteBufferOrNull()} calls; async: the buffers the content publisher published) and the body bytes.
     */
    private static final class Attempt {
        private final SdkHttpRequest request;
        private final List<ByteBuffer> buffers;
        private final byte[] body;

        private Attempt(SdkHttpRequest request, List<ByteBuffer> buffers, byte[] body) {
            this.request = request;
            this.buffers = buffers;
            this.body = body;
        }
    }

    private static final class CapturingSyncHttpClient implements SdkHttpClient {
        private final Deque<Integer> statuses;
        private final List<Attempt> attempts = new CopyOnWriteArrayList<>();

        private CapturingSyncHttpClient(Deque<Integer> statuses) {
            this.statuses = statuses;
        }

        @Override
        public ExecutableHttpRequest prepareRequest(HttpExecuteRequest request) {
            ContentStreamProvider provider = request.contentStreamProvider().get();
            List<ByteBuffer> buffers = Arrays.asList(provider.contentAsByteBufferOrNull(),
                                                     provider.contentAsByteBufferOrNull());
            attempts.add(new Attempt(request.httpRequest(), buffers, read(provider)));
            int status = statuses.poll();
            return new ExecutableHttpRequest() {
                @Override
                public HttpExecuteResponse call() {
                    byte[] body = responseBody(status);
                    return HttpExecuteResponse.builder()
                                              .response(SdkHttpResponse.builder().statusCode(status).build())
                                              .responseBody(AbortableInputStream.create(new ByteArrayInputStream(body)))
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

    private static final class CapturingAsyncHttpClient implements SdkAsyncHttpClient {
        private final Deque<Integer> statuses;
        private final List<Attempt> attempts = new CopyOnWriteArrayList<>();

        private CapturingAsyncHttpClient(Deque<Integer> statuses) {
            this.statuses = statuses;
        }

        @Override
        public CompletableFuture<Void> execute(AsyncExecuteRequest request) {
            List<ByteBuffer> published = new ArrayList<>();
            SdkPublisher.adapt(request.requestContentPublisher()).subscribe(published::add).join();
            int length = published.stream().mapToInt(ByteBuffer::remaining).sum();
            ByteBuffer body = ByteBuffer.allocate(length);
            published.forEach(b -> body.put(b.duplicate()));
            attempts.add(new Attempt(request.request(), published, body.array()));

            int status = statuses.poll();
            byte[] response = responseBody(status);
            request.responseHandler().onHeaders(SdkHttpFullResponse.builder()
                                                                   .statusCode(status)
                                                                   .putHeader("Content-Length",
                                                                              String.valueOf(response.length))
                                                                   .build());
            request.responseHandler().onStream(SdkPublisher.fromIterable(
                Collections.singletonList(ByteBuffer.wrap(response))));
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void close() {
        }
    }
}
