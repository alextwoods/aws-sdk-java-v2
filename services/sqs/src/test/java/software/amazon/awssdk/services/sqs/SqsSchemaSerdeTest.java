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

package software.amazon.awssdk.services.sqs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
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
import software.amazon.awssdk.services.sqs.model.QueueDoesNotExistException;
import software.amazon.awssdk.services.sqs.model.SendMessageResponse;
import software.amazon.awssdk.services.sqs.model.SqsOperations;
import software.amazon.awssdk.testutils.LogCaptor;
import software.amazon.awssdk.testutils.service.http.MockAsyncHttpClient;
import software.amazon.awssdk.testutils.service.http.MockSyncHttpClient;
import software.amazon.awssdk.utils.StringInputStream;

/**
 * The generated SQS clients serialize with the awsJson1_0 client protocol, through the request pipeline that
 * clients with generated marshallers use, have no generated marshallers, and keep the legacy awsQueryCompatible
 * behavior: every request carries {@code x-amzn-query-mode: true}, and the error
 * code of {@code x-amzn-query-error} is the reported error code while the modeled class comes from {@code __type}.
 */
class SqsSchemaSerdeTest {
    private static final String PIPELINE_STAGES = "software.amazon.awssdk.core.internal.http.pipeline.stages.";
    private static final String CLIENT_PROTOCOL_HANDLERS =
        "software.amazon.awssdk.protocols.client.http.ClientProtocolHandlers";
    private static final String QUEUE_URL = "https://sqs.us-west-2.amazonaws.com/123456789012/q";

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sendMessage_runsOnTheSharedPipelineWithQueryMode(boolean async) {
        Recorder recorder = new Recorder();
        // MessageMD5ChecksumInterceptor checks the MD5 of "hello" against the response with schema serde too.
        SendMessageResponse response = call(async, recorder, response(
            200, "{\"MessageId\":\"id-1\",\"MD5OfMessageBody\":\"5d41402abc4b2a76b9719d911017c592\"}", null));

        assertThat(response.messageId()).isEqualTo("id-1");
        recorder.assertRanOnTheSharedPipeline(SqsOperations.sendMessage());
        SdkHttpRequest sent = recorder.sent.get(0);
        assertThat(sent.firstMatchingHeader("x-amzn-query-mode")).hasValue("true");
        assertThat(sent.firstMatchingHeader("X-Amz-Target")).hasValue("AmazonSQS.SendMessage");
        assertThat(sent.firstMatchingHeader("Content-Type")).hasValue("application/x-amz-json-1.0");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sendMessage_withQueryError_reportsTheQueryCodeOnTheModeledException(boolean async) {
        Recorder recorder = new Recorder();
        Throwable failure = catchThrowable(() -> call(async, recorder, response(
            400, "{\"__type\":\"com.amazonaws.sqs#QueueDoesNotExist\",\"message\":\"no queue\"}",
            "AWS.SimpleQueueService.NonExistentQueue;Sender")));
        if (failure instanceof CompletionException) {
            failure = failure.getCause();
        }

        assertThat(failure).isInstanceOf(QueueDoesNotExistException.class).hasMessageContaining("no queue");
        QueueDoesNotExistException error = (QueueDoesNotExistException) failure;
        assertThat(error.awsErrorDetails().errorCode()).isEqualTo("AWS.SimpleQueueService.NonExistentQueue");
        assertThat(error.statusCode()).isEqualTo(400);
        recorder.assertRanOnTheSharedPipeline(SqsOperations.sendMessage());
    }

    private static SendMessageResponse call(boolean async, Recorder recorder, HttpExecuteResponse response) {
        StaticCredentialsProvider credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create("ak", "sk"));
        if (async) {
            MockAsyncHttpClient http = new MockAsyncHttpClient();
            http.stubResponses(response);
            try (SqsAsyncClient client = SqsAsyncClient.builder()
                                                       .region(Region.US_WEST_2)
                                                       .credentialsProvider(credentials)
                                                       .httpClient(http)
                                                       .overrideConfiguration(o -> o.addExecutionInterceptor(recorder)
                                                                                    .retryStrategy(r -> r.maxAttempts(1)))
                                                       .build()) {
                return client.sendMessage(r -> r.queueUrl(QUEUE_URL).messageBody("hello")).join();
            }
        }
        MockSyncHttpClient http = new MockSyncHttpClient();
        http.stubResponses(response);
        try (SqsClient client = SqsClient.builder()
                                         .region(Region.US_WEST_2)
                                         .credentialsProvider(credentials)
                                         .httpClient(http)
                                         .overrideConfiguration(o -> o.addExecutionInterceptor(recorder)
                                                                      .retryStrategy(r -> r.maxAttempts(1)))
                                         .build()) {
            return client.sendMessage(r -> r.queueUrl(QUEUE_URL).messageBody("hello"));
        }
    }

    private static HttpExecuteResponse response(int status, String body, String queryError) {
        SdkHttpResponse.Builder http = SdkHttpResponse.builder().statusCode(status);
        if (queryError != null) {
            http.putHeader("x-amzn-query-error", queryError);
        }
        return HttpExecuteResponse.builder()
                                  .response(http.build())
                                  .responseBody(AbortableInputStream.create(new StringInputStream(body)))
                                  .build();
    }

    /**
     * Records the sent request, the calling thread's stack at {@code beforeTransmission} and while the request is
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
        String marshaller = SqsClient.class.getPackage().getName() + ".transform." + operation.name()
                            + "RequestMarshaller";
        try {
            Class.forName(marshaller, false, SqsClient.class.getClassLoader());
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
