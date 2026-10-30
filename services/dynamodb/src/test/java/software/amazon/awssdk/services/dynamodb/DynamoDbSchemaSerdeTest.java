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
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.CRC32;
import java.util.zip.GZIPOutputStream;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.exception.Crc32MismatchException;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.protocols.client.awsjson.AwsJson1Protocol;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.schema.ApiOperation;
import software.amazon.awssdk.services.dynamodb.model.DynamoDbOperations;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.testutils.LogCaptor;
import software.amazon.awssdk.testutils.service.http.MockAsyncHttpClient;
import software.amazon.awssdk.testutils.service.http.MockSyncHttpClient;

/**
 * The generated DynamoDB clients serialize with the awsJson1_0 client protocol, through the request pipeline that
 * clients with generated marshallers use, and have no generated marshallers: the {@code x-amz-crc32} checksum is checked against the gzip-compressed body (DynamoDB's
 * {@code calculateCrc32FromCompressedData}), a mismatch fails the call with the legacy {@link Crc32MismatchException}, and the
 * account ID of the credentials still selects the account-based endpoint.
 */
class DynamoDbSchemaSerdeTest {
    private static final String PIPELINE_STAGES = "software.amazon.awssdk.core.internal.http.pipeline.stages.";
    private static final String CLIENT_PROTOCOL_HANDLERS =
        "software.amazon.awssdk.protocols.client.http.ClientProtocolHandlers";
    private static final byte[] ITEM = "{\"Item\":{\"id\":{\"S\":\"a\"}}}".getBytes(StandardCharsets.UTF_8);

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void getItem_withGzipAndCompressedChecksum_runsOnTheSharedPipelineWithTheAccountEndpoint(boolean async)
        throws IOException {
        Recorder recorder = new Recorder();
        byte[] gzipped = gzip(ITEM);

        GetItemResponse response = call(async, recorder, gzipResponse(gzipped, crc32(gzipped)));

        assertThat(response.item().get("id").s()).isEqualTo("a");
        recorder.assertRanOnTheSharedPipeline(DynamoDbOperations.getItem());
        SdkHttpRequest sent = recorder.sent.get(0);
        assertThat(sent.host()).isEqualTo("123456789012.ddb.us-west-2.amazonaws.com");
        assertThat(sent.firstMatchingHeader("X-Amz-Target")).hasValue("DynamoDB_20120810.GetItem");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void getItem_withMismatchingChecksum_failsWithCrc32Mismatch(boolean async) throws IOException {
        Recorder recorder = new Recorder();
        byte[] gzipped = gzip(ITEM);
        // The checksum of the decompressed body does not match: DynamoDB checks the body as received.
        String wrong = crc32(ITEM);

        Throwable failure = catchThrowable(() -> call(async, recorder, gzipResponse(gzipped, wrong)));
        if (failure instanceof CompletionException) {
            failure = failure.getCause();
        }

        assertThat(failure).isInstanceOf(Crc32MismatchException.class)
                           .hasMessageStartingWith("Expected " + wrong + " as the Crc32 checksum but the actual "
                                                   + "calculated checksum was " + crc32(gzipped));
        assertThat(((Crc32MismatchException) failure).retryable()).isTrue();
        assertThat(recorder.sent).hasSize(1);
    }

    private static GetItemResponse call(boolean async, Recorder recorder, HttpExecuteResponse response) {
        StaticCredentialsProvider credentials = StaticCredentialsProvider.create(
            AwsBasicCredentials.builder().accessKeyId("ak").secretAccessKey("sk").accountId("123456789012").build());
        ClientOverrideConfiguration override = ClientOverrideConfiguration.builder()
                                                                          .addExecutionInterceptor(recorder)
                                                                          .retryStrategy(r -> r.maxAttempts(1))
                                                                          .build();
        if (async) {
            MockAsyncHttpClient http = new MockAsyncHttpClient();
            http.stubResponses(response);
            try (DynamoDbAsyncClient client = DynamoDbAsyncClient.builder()
                                                                 .region(Region.US_WEST_2)
                                                                 .credentialsProvider(credentials)
                                                                 .httpClient(http)
                                                                 .overrideConfiguration(override)
                                                                 .build()) {
                return client.getItem(r -> r.tableName("t")).join();
            }
        }
        MockSyncHttpClient http = new MockSyncHttpClient();
        http.stubResponses(response);
        try (DynamoDbClient client = DynamoDbClient.builder()
                                                   .region(Region.US_WEST_2)
                                                   .credentialsProvider(credentials)
                                                   .httpClient(http)
                                                   .overrideConfiguration(override)
                                                   .build()) {
            return client.getItem(r -> r.tableName("t"));
        }
    }

    private static HttpExecuteResponse gzipResponse(byte[] body, String checksum) {
        return HttpExecuteResponse.builder()
                                  .response(SdkHttpResponse.builder()
                                                           .statusCode(200)
                                                           .putHeader("Content-Encoding", "gzip")
                                                           .putHeader("x-amz-crc32", checksum)
                                                           .build())
                                  .responseBody(AbortableInputStream.create(
                                      new ByteArrayInputStream(body)))
                                  .build();
    }

    private static String crc32(byte[] bytes) {
        CRC32 crc32 = new CRC32();
        crc32.update(bytes, 0, bytes.length);
        return String.valueOf(crc32.getValue());
    }

    private static byte[] gzip(byte[] bytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(bytes);
        }
        return out.toByteArray();
    }

    /**
     * Records the sent requests, the calling thread's stack at {@code beforeTransmission} and while the request is
     * marshalled, and the call's operation and protocol.
     */
    private static final class Recorder implements ExecutionInterceptor {
        private final List<SdkHttpRequest> sent = new CopyOnWriteArrayList<>();
        private final List<String> stacks = new CopyOnWriteArrayList<>();
        private final List<String> marshallingStacks = new CopyOnWriteArrayList<>();
        private volatile MarshallingStackCaptor marshalling;
        private volatile ApiOperation<?, ?> operation;
        private volatile Object protocol;

        @Override
        public void beforeMarshalling(Context.BeforeMarshalling context, ExecutionAttributes attributes) {
            marshalling = new MarshallingStackCaptor(marshallingStacks);
        }

        @Override
        public void afterMarshalling(Context.AfterMarshalling context, ExecutionAttributes attributes) {
            marshalling.close();
        }

        @Override
        public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes attributes) {
            sent.add(context.httpRequest());
            stacks.add(stack());
            operation = attributes.getAttribute(SdkExecutionAttribute.API_OPERATION);
            protocol = attributes.getAttribute(SdkExecutionAttribute.CLIENT_PROTOCOL);
        }

        /**
         * The call ran once through the request pipeline stages, the client protocol adapters marshalled its
         * request, the operation has no generated marshaller, and the interceptors saw the operation and the
         * protocol.
         */
        void assertRanOnTheSharedPipeline(ApiOperation<?, ?> expected) {
            assertThat(stacks).hasSize(1);
            assertThat(stacks.get(0)).contains(PIPELINE_STAGES);
            assertThat(marshallingStacks).hasSize(1);
            assertThat(marshallingStacks.get(0)).contains(CLIENT_PROTOCOL_HANDLERS);
            assertThat(marshallerExists(expected)).as("generated marshaller of %s", expected.name()).isFalse();
            assertThat(operation).isSameAs(expected);
            assertThat(protocol).isInstanceOf(AwsJson1Protocol.class);
        }
    }

    private static boolean marshallerExists(ApiOperation<?, ?> operation) {
        String marshaller = DynamoDbClient.class.getPackage().getName() + ".transform." + operation.name()
                            + "RequestMarshaller";
        try {
            Class.forName(marshaller, false, DynamoDbClient.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private static String stack() {
        StringBuilder stack = new StringBuilder();
        for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
            stack.append(frame.getClassName()).append('\n');
        }
        return stack.toString();
    }

    /**
     * Records the calling thread's stack when the client protocol adapters log, at DEBUG level, the protocol they
     * marshal a request with. Created at {@code beforeMarshalling} and closed at {@code afterMarshalling}.
     */
    private static final class MarshallingStackCaptor extends LogCaptor.LogCaptorTestBase {
        private final List<String> stacks;

        MarshallingStackCaptor(List<String> stacks) {
            super(Level.DEBUG);
            this.stacks = stacks;
        }

        @Override
        public void append(LogEvent event) {
            // The superclass constructor starts capturing before stacks is assigned.
            if (stacks != null && event.getMessage().getFormattedMessage().startsWith("Using protocol ")) {
                stacks.add(stack());
            }
        }
    }
}
