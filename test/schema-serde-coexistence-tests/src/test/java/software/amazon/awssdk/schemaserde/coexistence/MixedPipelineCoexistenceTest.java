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

package software.amazon.awssdk.schemaserde.coexistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import java.util.stream.Stream;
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
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.acm.AcmAsyncClient;
import software.amazon.awssdk.services.acm.AcmClient;
import software.amazon.awssdk.services.acm.model.ListCertificatesResponse;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlResponse;
import software.amazon.awssdk.services.sqs.model.SqsOperations;
import software.amazon.awssdk.testutils.service.http.MockAsyncHttpClient;
import software.amazon.awssdk.testutils.service.http.MockSyncHttpClient;
import software.amazon.awssdk.utils.FunctionalUtils;
import software.amazon.awssdk.utils.IoUtils;
import software.amazon.awssdk.utils.StringInputStream;

/**
 * A client with schema-based serialization (SQS, {@code "schemaSerde": true}, awsJson1_0) and a client with generated
 * marshallers (ACM, awsJson1_1) in one JVM: both send through the same request pipeline stages, each with its own
 * serialization.
 */
class MixedPipelineCoexistenceTest {
    private static final String PIPELINE_STAGES = "software.amazon.awssdk.core.internal.http.pipeline.stages.";
    private static final String CERTIFICATE_ARN = "arn:aws:acm:us-west-2:123456789012:certificate/c1";
    private static final StaticCredentialsProvider CREDENTIALS =
        StaticCredentialsProvider.create(AwsBasicCredentials.create("ak", "sk"));

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sqsWithSchemaSerde_andAcmWithMarshallers_shareThePipeline(boolean async) {
        Recorder sqsRecorder = new Recorder();
        Recorder acmRecorder = new Recorder();

        GetQueueUrlResponse queueUrl = getQueueUrl(async, sqsRecorder);
        ListCertificatesResponse certificates = listCertificates(async, acmRecorder);

        assertThat(queueUrl.queueUrl()).isEqualTo("https://sqs.us-west-2.amazonaws.com/123456789012/q");
        SdkHttpRequest sqs = sqsRecorder.request();
        assertThat(sqs.firstMatchingHeader("X-Amz-Target")).hasValue("AmazonSQS.GetQueueUrl");
        assertThat(sqs.firstMatchingHeader("Content-Type")).hasValue("application/x-amz-json-1.0");
        assertThat(sqs.firstMatchingHeader("x-amzn-query-mode")).hasValue("true");
        assertThat(sqsRecorder.body()).isEqualTo("{\"QueueName\":\"q\"}");
        assertThat(sqsRecorder.stack()).contains(PIPELINE_STAGES);
        assertThat(sqsRecorder.operation()).isSameAs(SqsOperations.getQueueUrl());
        assertThat(sqsRecorder.protocol()).isNotNull();

        assertThat(certificates.certificateSummaryList()).singleElement()
                                                         .satisfies(c -> assertThat(c.certificateArn())
                                                             .isEqualTo(CERTIFICATE_ARN));
        SdkHttpRequest acm = acmRecorder.request();
        assertThat(acm.firstMatchingHeader("X-Amz-Target")).hasValue("CertificateManager.ListCertificates");
        assertThat(acm.firstMatchingHeader("Content-Type")).hasValue("application/x-amz-json-1.1");
        assertThat(acmRecorder.body()).isEqualTo("{\"MaxItems\":10}");
        assertThat(acmRecorder.stack()).contains(PIPELINE_STAGES);
        // The schema attributes come from the client protocol adapters, which a client with marshallers does not use.
        assertThat(acmRecorder.operation()).isNull();
        assertThat(acmRecorder.protocol()).isNull();

        // SQS has no generated marshallers; ACM keeps its generated marshallers.
        assertThat(transformMarshallers(SqsClient.class)).isEmpty();
        assertThat(transformMarshallers(AcmClient.class)).contains("ListCertificatesRequestMarshaller");
        assertThat(classExists("software.amazon.awssdk.services.acm.transform.ListCertificatesRequestMarshaller")).isTrue();
    }

    private static GetQueueUrlResponse getQueueUrl(boolean async, Recorder recorder) {
        HttpExecuteResponse response = response("{\"QueueUrl\":\"https://sqs.us-west-2.amazonaws.com/123456789012/q\"}");
        if (async) {
            MockAsyncHttpClient http = new MockAsyncHttpClient();
            http.stubResponses(response);
            try (SqsAsyncClient client = SqsAsyncClient.builder().region(Region.US_WEST_2).credentialsProvider(CREDENTIALS)
                                                       .httpClient(http)
                                                       .overrideConfiguration(o -> o.addExecutionInterceptor(recorder))
                                                       .build()) {
                return client.getQueueUrl(r -> r.queueName("q")).join();
            } finally {
                http.getStreamingPayload().ifPresent(recorder::asyncBody);
            }
        }
        MockSyncHttpClient http = new MockSyncHttpClient();
        http.stubResponses(response);
        try (SqsClient client = SqsClient.builder().region(Region.US_WEST_2).credentialsProvider(CREDENTIALS)
                                         .httpClient(http)
                                         .overrideConfiguration(o -> o.addExecutionInterceptor(recorder))
                                         .build()) {
            return client.getQueueUrl(r -> r.queueName("q"));
        }
    }

    private static ListCertificatesResponse listCertificates(boolean async, Recorder recorder) {
        HttpExecuteResponse response = response("{\"CertificateSummaryList\":[{\"CertificateArn\":\"" + CERTIFICATE_ARN
                                                + "\",\"DomainName\":\"example.com\"}]}");
        if (async) {
            MockAsyncHttpClient http = new MockAsyncHttpClient();
            http.stubResponses(response);
            try (AcmAsyncClient client = AcmAsyncClient.builder().region(Region.US_WEST_2).credentialsProvider(CREDENTIALS)
                                                       .httpClient(http)
                                                       .overrideConfiguration(o -> o.addExecutionInterceptor(recorder))
                                                       .build()) {
                return client.listCertificates(r -> r.maxItems(10)).join();
            } finally {
                http.getStreamingPayload().ifPresent(recorder::asyncBody);
            }
        }
        MockSyncHttpClient http = new MockSyncHttpClient();
        http.stubResponses(response);
        try (AcmClient client = AcmClient.builder().region(Region.US_WEST_2).credentialsProvider(CREDENTIALS)
                                         .httpClient(http)
                                         .overrideConfiguration(o -> o.addExecutionInterceptor(recorder))
                                         .build()) {
            return client.listCertificates(r -> r.maxItems(10));
        }
    }

    private static HttpExecuteResponse response(String body) {
        return HttpExecuteResponse.builder()
                                  .response(SdkHttpResponse.builder().statusCode(200).build())
                                  .responseBody(AbortableInputStream.create(new StringInputStream(body)))
                                  .build();
    }

    private static boolean classExists(String name) {
        try {
            Class.forName(name, false, MixedPipelineCoexistenceTest.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * The simple names of the {@code *Marshaller} classes in the {@code transform} package of a client, read from the
     * jar or directory the client class was loaded from.
     */
    private static List<String> transformMarshallers(Class<?> client) {
        String prefix = client.getPackage().getName().replace('.', '/') + "/transform/";
        List<String> entries;
        try {
            File location = new File(client.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (location.isDirectory()) {
                Path transform = Paths.get(location.getPath(), prefix);
                if (!Files.isDirectory(transform)) {
                    return new CopyOnWriteArrayList<>();
                }
                try (Stream<Path> files = Files.list(transform)) {
                    entries = files.map(f -> prefix + f.getFileName()).collect(Collectors.toList());
                }
            } else {
                try (JarFile jar = new JarFile(location)) {
                    entries = jar.stream().map(e -> e.getName()).collect(Collectors.toList());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
        return entries.stream()
                      .filter(e -> e.startsWith(prefix) && e.indexOf('/', prefix.length()) < 0)
                      .filter(e -> e.endsWith("Marshaller.class"))
                      .map(e -> e.substring(prefix.length(), e.length() - ".class".length()))
                      .collect(Collectors.toList());
    }

    /**
     * Records the sent request, its body, the calling thread's stack and the schema attributes at
     * {@code beforeTransmission}.
     */
    private static final class Recorder implements ExecutionInterceptor {
        private final List<SdkHttpRequest> requests = new CopyOnWriteArrayList<>();
        private final List<String> bodies = new CopyOnWriteArrayList<>();
        private final List<String> stacks = new CopyOnWriteArrayList<>();
        private volatile Object operation;
        private volatile Object protocol;

        @Override
        public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes attributes) {
            requests.add(context.httpRequest());
            context.requestBody().ifPresent(b -> bodies.add(new String(
                FunctionalUtils.invokeSafely(() -> IoUtils.toByteArray(b.contentStreamProvider().newStream())),
                StandardCharsets.UTF_8)));
            StringBuilder stack = new StringBuilder();
            for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
                stack.append(frame.getClassName()).append('\n');
            }
            stacks.add(stack.toString());
            operation = attributes.getAttribute(SdkExecutionAttribute.API_OPERATION);
            protocol = attributes.getAttribute(SdkExecutionAttribute.CLIENT_PROTOCOL);
        }

        SdkHttpRequest request() {
            assertThat(requests).hasSize(1);
            return requests.get(0);
        }

        /**
         * The body an asynchronous client sent, when the interceptor context had no synchronous view of it.
         */
        void asyncBody(byte[] body) {
            if (bodies.isEmpty()) {
                bodies.add(new String(body, StandardCharsets.UTF_8));
            }
        }

        String body() {
            assertThat(bodies).hasSize(1);
            return bodies.get(0);
        }

        String stack() {
            assertThat(stacks).hasSize(1);
            return stacks.get(0);
        }

        Object operation() {
            return operation;
        }

        Object protocol() {
            return protocol;
        }
    }
}
