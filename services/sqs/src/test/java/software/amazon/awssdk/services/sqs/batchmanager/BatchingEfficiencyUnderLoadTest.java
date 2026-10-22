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

package software.amazon.awssdk.services.sqs.batchmanager;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.common.FileSource;
import com.github.tomakehurst.wiremock.extension.Parameters;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformer;
import com.github.tomakehurst.wiremock.http.Request;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.google.common.util.concurrent.RateLimiter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.RegisterExtension;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.testutils.TestDurations;
import software.amazon.awssdk.testutils.retry.RetryableTest;
import software.amazon.awssdk.utils.BinaryUtils;
import software.amazon.awssdk.utils.Md5Utils;


/**
 * Tests the batching efficiency of {@link SqsAsyncBatchManager} under various load scenarios.
 */
public class BatchingEfficiencyUnderLoadTest {

    private static final String QUEUE_URL = "https://sqs.us-east-1.amazonaws.com/123456789012/MyQueue";
    private static final int CONCURRENT_THREADS = 50;
    private static final int MAX_BATCH_SIZE = 10;
    private static final int SEND_FREQUENCY_MILLIS = 5;

    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
                                                         .options(wireMockConfig().dynamicPort()
                                                                                  .extensions(new SuccessfulBatchTransformer()))
                                                         .configureStaticDsl(true)
                                                         .build();

    /**
     * One client for the class: closing it shuts down the shared Netty event loop group, which waits a 2 second quiet
     * period.
     */
    private static SqsAsyncClient client;
    private ScheduledExecutorService scheduledExecutor;
    private SqsAsyncBatchManager batchManager;

    @BeforeAll
    static void createClient() {
        client = SqsAsyncClient.builder()
                               .endpointOverride(URI.create("http://localhost:" + wireMock.getPort()))
                               .checksumValidationEnabled(false)
                               .credentialsProvider(StaticCredentialsProvider.create(
                                   AwsBasicCredentials.create("key", "secret")))
                               .build();
    }

    @AfterAll
    static void closeClient() {
        client.close();
    }

    @BeforeEach
    void setUp() {
        scheduledExecutor = Executors.newScheduledThreadPool(10);
        batchManager = SqsAsyncBatchManager.builder()
                                           .client(client)
                                           .scheduledExecutor(scheduledExecutor)
                                           .overrideConfiguration(config -> config
                                               .sendRequestFrequency(Duration.ofMillis(SEND_FREQUENCY_MILLIS))
                                               .maxBatchSize(MAX_BATCH_SIZE))
                                           .build();
    }

    @AfterEach
    void tearDown() {
        batchManager.close();
        scheduledExecutor.shutdownNow();
    }

    /**
     * The number of messages for a load scenario: 2 seconds at {@code rateLimit}, or 1 second when
     * {@code awssdk.test.shortDurations} is set (dev profile). The assertions are ratios, so they hold for both.
     */
    private static int messageCount(int rateLimit) {
        return TestDurations.select(rateLimit * 2, rateLimit);
    }

    /**
     * Test runs heavy load and expects average batch sizes to be close to max.
     */
    @RetryableTest(maxRetries = 3)
    void sendMessage_whenHighLoadScenario_shouldEfficientlyBatchMessages() throws Exception {
        int expectedBatchSize = 25; // more than double the actual max of 10
        int rateLimit = 1000 / SEND_FREQUENCY_MILLIS * expectedBatchSize;
        int messageCount = messageCount(rateLimit);
        runThroughputTest(messageCount, rateLimit);

        // Then: Verify messages were efficiently batched
        List<LoggedRequest> batchRequests = findAll(postRequestedFor(anyUrl()));

        // Calculate batching metrics
        List<Integer> batchSizes = batchRequests.stream()
                                                .map(req -> req.getBodyAsString().split("\"Id\"").length - 1)
                                                .collect(Collectors.toList());

        double avgBatchSize = batchSizes.stream()
                                        .mapToInt(Integer::intValue)
                                        .average()
                                        .orElse(0);

        double fullBatchRatio = batchSizes.stream()
                                          .filter(size -> size >= 9)
                                          .count() / (double) batchSizes.size();
        
        // Assert efficient batching
        assertThat(avgBatchSize)
            .as("Average batch size")
            .isGreaterThan(8.0);


        assertThat(fullBatchRatio)
            .as("Ratio of nearly full batches (9-10 messages)")
            .isGreaterThan(0.8);

        assertThat((double)batchRequests.size())
            .as("Total batch requests for %d messages", messageCount)
            .isLessThan(messageCount / 5d);
    }

    /**
     * Test runs a load that should cause an average batch size of 5.
     */
    @RetryableTest(maxRetries = 3)
    void sendMessage_whenMediumLoadScenario_shouldCreateHalfSizeBatches() throws Exception {
        int expectedBatchSize = 5;
        int rateLimit = 1000 / SEND_FREQUENCY_MILLIS * expectedBatchSize;
        int messageCount = messageCount(rateLimit);
        runThroughputTest(messageCount, rateLimit);

        // Then: Verify batches were roughly half max size
        List<LoggedRequest> batchRequests = findAll(postRequestedFor(anyUrl()));

        // Calculate batching metrics
        List<Integer> batchSizes = batchRequests.stream()
                                                .map(req -> req.getBodyAsString().split("\"Id\"").length - 1)
                                                .collect(Collectors.toList());

        double avgBatchSize = batchSizes.stream()
                                        .mapToInt(Integer::intValue)
                                        .average()
                                        .orElse(0);
        
        // Assert batch expected range
        assertThat(avgBatchSize)
            .as("Average batch size")
            .isLessThan(7.0)
            .isGreaterThan(3.0);

        assertThat((double)batchRequests.size())
            .as("Total batch requests for %d messages", messageCount)
            .isLessThan(messageCount / 3d);
    }

    @RetryableTest(maxRetries = 3)
    void sendMessage_whenLowLoadScenario_shouldCreateSmallBatches() throws Exception {
        int expectedBatchSize = 1;
        int rateLimit = 1000 / SEND_FREQUENCY_MILLIS * expectedBatchSize;
        int messageCount = messageCount(rateLimit);
        runThroughputTest(messageCount, rateLimit);

        // Then: Verify batches were roughly half max size
        List<LoggedRequest> batchRequests = findAll(postRequestedFor(anyUrl()));

        // Calculate batching metrics
        List<Integer> batchSizes = batchRequests.stream()
                                                .map(req -> req.getBodyAsString().split("\"Id\"").length - 1)
                                                .collect(Collectors.toList());

        double avgBatchSize = batchSizes.stream()
                                        .mapToInt(Integer::intValue)
                                        .average()
                                        .orElse(0);

        // Assert batch expected range
        assertThat(avgBatchSize)
            .as("Average batch size")
            .isLessThan(2.0);

        assertThat((double)batchRequests.size())
            .as("Total batch requests for %d messages", messageCount)
            .isGreaterThan(messageCount * .5);
    }

    private void runThroughputTest(int messageCount, int rateLimit) throws InterruptedException {
        // Given: SQS returns success for every entry of the batch requests (so the batch manager has no pending
        // messages to wait for on close)
        stubFor(post(anyUrl())
                    .willReturn(aResponse()
                                    .withStatus(200)
                                    .withTransformers(SuccessfulBatchTransformer.NAME)));

        // When: Send rateLimit messages per second concurrently (using 50 threads)
        ExecutorService executor = Executors.newFixedThreadPool(CONCURRENT_THREADS);

        // Rate limit to spread it out over a couple seconds; enough time to make
        // any orphaned scheduled flushes obvious.
        RateLimiter rateLimiter = RateLimiter.create(rateLimit);

        for (int i = 0; i < messageCount; i++) {
            String messageBody = String.valueOf(i);
            rateLimiter.acquire();
            executor.execute(() -> {
                try {
                    batchManager.sendMessage(builder ->
                                                 builder.queueUrl(QUEUE_URL)
                                                        .messageBody(messageBody));
                } catch (Exception ignored) {
                    // Test will fail on assertions if messages aren't sent
                }
            });
        }

        executor.shutdown();
        executor.awaitTermination(10, TimeUnit.SECONDS);
        
        // Wait for batch manager to flush all pending batches
        Thread.sleep(SEND_FREQUENCY_MILLIS * 3);
    }

    /**
     * Answers a SendMessageBatch request with a successful result for each of its entries.
     */
    public static final class SuccessfulBatchTransformer extends ResponseDefinitionTransformer {
        static final String NAME = "successful-batch";

        // Entries are flat JSON objects; the message bodies in this test are numbers.
        private static final Pattern ENTRY = Pattern.compile("\\{[^{}]*\\}");
        private static final Pattern ID = Pattern.compile("\"Id\"\\s*:\\s*\"([^\"]*)\"");
        private static final Pattern MESSAGE_BODY = Pattern.compile("\"MessageBody\"\\s*:\\s*\"([^\"]*)\"");

        @Override
        public ResponseDefinition transform(Request request, ResponseDefinition responseDefinition, FileSource files,
                                            Parameters parameters) {
            StringBuilder successful = new StringBuilder();
            Matcher entry = ENTRY.matcher(request.getBodyAsString());
            while (entry.find()) {
                String id = firstGroup(ID, entry.group());
                if (id == null) {
                    continue;
                }
                String body = firstGroup(MESSAGE_BODY, entry.group());
                String md5 = BinaryUtils.toHex(Md5Utils.computeMD5Hash(
                    (body == null ? "" : body).getBytes(StandardCharsets.UTF_8)));
                if (successful.length() > 0) {
                    successful.append(',');
                }
                successful.append("{\"Id\":\"").append(id)
                          .append("\",\"MessageId\":\"m-").append(id)
                          .append("\",\"MD5OfMessageBody\":\"").append(md5).append("\"}");
            }
            return ResponseDefinitionBuilder.like(responseDefinition)
                                            .withBody("{\"Successful\":[" + successful + "],\"Failed\":[]}")
                                            .build();
        }

        private static String firstGroup(Pattern pattern, String input) {
            Matcher matcher = pattern.matcher(input);
            return matcher.find() ? matcher.group(1) : null;
        }

        @Override
        public String getName() {
            return NAME;
        }

        @Override
        public boolean applyGlobally() {
            return false;
        }
    }
}