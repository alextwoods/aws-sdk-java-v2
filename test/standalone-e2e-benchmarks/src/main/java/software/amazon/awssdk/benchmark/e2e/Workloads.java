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

package software.amazon.awssdk.benchmark.e2e;

import java.io.PrintStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import com.amazonaws.ClientConfiguration;
import com.amazonaws.auth.AWSStaticCredentialsProvider;
import com.amazonaws.auth.BasicAWSCredentials;
import com.amazonaws.client.builder.AwsClientBuilder;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.retry.RetryMode;
import software.amazon.awssdk.http.crt.AwsCrtAsyncHttpClient;
import software.amazon.awssdk.http.SdkHttpConfigurationOption;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.utils.AttributeMap;

/**
 * One workload per SDK variant: a single client pointed at the mock server, prebuilt request
 * objects, and one method per scenario.
 *
 * <p>Retry parity: every client is explicitly configured for a maximum of 3 attempts, so each pays
 * comparable per-call retry accounting while none actually retries (the server always returns 200):
 * <ul>
 *   <li>V2: standard, token-bucket retries ({@code RetryMode.STANDARD}, 3 attempts)</li>
 *   <li>V1: the default DynamoDB retry policy capped at {@code maxErrorRetry=2} (3 attempts)</li>
 * </ul>
 *
 * <p>Ported from racecar ({@code feature/poc/racecar}) as benchmark tooling only. The smithy-java and
 * bridged arms were removed: this branch compares V2 builds built from git refs, so every arm runs the
 * same {@code v2-sync}/{@code v2-async} code. The {@code v1} client is racecar's, kept as the control:
 * its code and SDK are identical in every jar, so it is the reference for V1 parity and shows any
 * difference between sessions that is not caused by the V2 change under test.
 */
interface Workloads {

    String ACCESS_KEY = "benchmarkAccessKey";
    String SECRET_KEY = "benchmarkSecretKey";

    interface Workload extends AutoCloseable {
        void smallGet() throws Exception;

        void smallPut() throws Exception;

        void batchGet() throws Exception;

        void batchPut() throws Exception;

        /**
         * Structure-heavy read: a DescribeTable response is 46 nested structures and no unions, where the item-based
         * scenarios are the reverse. Both V2 arms implement it; V1 does not, as in racecar.
         */
        default void describeTable() throws Exception {
            throw new UnsupportedOperationException("describe-table is not implemented for this client");
        }

        /**
         * Human-readable transport identity for the run header and the {@code transport} results
         * column. Reported because it has been a silent variable: with several {@code SdkHttpService}
         * implementations on the classpath, V2's default resolution picks by an internal priority
         * table, and this benchmark's classpath resolved to Apache5 while its README claimed Apache
         * 4.x. Every client pins its transport explicitly and records which one it used, so a results
         * file can never leave the question open.
         */
        String transport();

        /**
         * Whether {@code *Async} methods are usable. Async clients can hold many operations in
         * flight from a single thread, which is the workload shape they exist for; a blocking
         * {@code join()} per call measures something else.
         */
        default boolean supportsAsync() {
            return false;
        }

        default CompletableFuture<?> smallGetAsync() {
            throw new UnsupportedOperationException();
        }

        default CompletableFuture<?> smallPutAsync() {
            throw new UnsupportedOperationException();
        }

        default CompletableFuture<?> batchGetAsync() {
            throw new UnsupportedOperationException();
        }

        default CompletableFuture<?> batchPutAsync() {
            throw new UnsupportedOperationException();
        }

        default CompletableFuture<?> describeTableAsync() {
            throw new UnsupportedOperationException("describe-table is not implemented for this client");
        }

        /** BatchWriteItem of 25 {@link BenchmarkItems#largeItem} rows: a request body of at least 100 KB. */
        default void batchPutLarge() throws Exception {
            throw new UnsupportedOperationException("batch-put-large is not implemented for this client");
        }

        default CompletableFuture<?> batchPutLargeAsync() {
            throw new UnsupportedOperationException("batch-put-large is not implemented for this client");
        }

        default void resetMetrics() {
        }

        default void printMetrics(PrintStream out) {
        }

        /** Mean of a Duration metric in µs since {@link #resetMetrics()}; -1 without {@code --metrics}. */
        default double metricMeanMicros(String metricName) {
            return -1;
        }

        /** Largest request body in bytes since {@link #resetMetrics()}; -1 without {@code --metrics}. */
        default long maxRequestBodyBytes() {
            return -1;
        }
    }

    /**
     * @param concurrency operations the driver will keep in flight. Every client's connection pool is
     *                    sized to exactly this, so no client is measured waiting on its own pool and
     *                    none is given a larger pool than another.
     */
    static Workload create(String client, URI endpoint, boolean metrics, int concurrency) {
        // Recorded in the transport column so a results file states which stack AND whether it was
        // encrypted, rather than leaving it to be inferred from the run script.
        String tlsSuffix = "https".equalsIgnoreCase(endpoint.getScheme()) ? "+tls" : "";
        switch (client) {
            case "v1":
                return v1(endpoint, metrics, concurrency, "apache4-v1" + tlsSuffix);
            case "v2-sync":
                return v2Sync(endpoint, metrics,
                              software.amazon.awssdk.http.apache5.Apache5HttpClient.builder()
                                                                                   .maxConnections(concurrency),
                              "apache5" + tlsSuffix);
            case "v2-async":
                return v2Async(endpoint, metrics,
                               AwsCrtAsyncHttpClient.builder()
                                                    .maxConcurrency(concurrency)
                                                    .buildWithDefaults(crtTlsDefaults(endpoint)),
                               "crt" + tlsSuffix);
            default:
                throw new IllegalArgumentException("unknown client: " + client);
        }
    }

    /**
     * Trust configuration for the CRT client under {@code --tls}.
     *
     * <p>The sync client does TLS through the JDK, so it picks the benchmark's throwaway certificate up from
     * the {@code javax.net.ssl.trustStore} the launcher sets, and verifies a real chain against a real hostname. CRT
     * does TLS natively (aws-lc) and ignores that truststore, and the SDK's CRT client exposes no hook for a custom
     * CA — only {@link SdkHttpConfigurationOption#TRUST_ALL_CERTIFICATES}, which maps to CRT's
     * {@code withVerifyPeer(false)}. So CRT verifies nothing while the others verify fully.
     *
     * <p>That asymmetry cannot bias what is being measured: certificate verification happens once per handshake, and
     * these runs reuse pooled connections across 200,000 operations, so any per-handshake cost is divided by five
     * orders of magnitude. It would matter for a handshake-per-request workload, which this is not.
     */
    private static AttributeMap crtTlsDefaults(URI endpoint) {
        if (!"https".equalsIgnoreCase(endpoint.getScheme())) {
            return AttributeMap.empty();
        }
        return AttributeMap.builder()
                           .put(SdkHttpConfigurationOption.TRUST_ALL_CERTIFICATES, true)
                           .build();
    }

    // ==================== V1 ====================
    //
    // V1's only sync transport is Apache 4.x, so there is nothing to pin. With --tls it does TLS through
    // the JDK and verifies against the launcher's truststore, as the V2 sync client does.

    private static Workload v1(URI endpoint, boolean metrics, int concurrency, String transportName) {
        PipelineCheck.reportV1();
        MetricsSupport.V1Collector collector = new MetricsSupport.V1Collector();
        var builder = com.amazonaws.services.dynamodbv2.AmazonDynamoDBClientBuilder.standard()
            .withEndpointConfiguration(new AwsClientBuilder.EndpointConfiguration(endpoint.toString(), "us-east-1"))
            .withCredentials(new AWSStaticCredentialsProvider(new BasicAWSCredentials(ACCESS_KEY, SECRET_KEY)))
            // The default DynamoDB policy honors this cap: 2 retries = 3 attempts, matching V2 STANDARD.
            .withClientConfiguration(new ClientConfiguration().withMaxErrorRetry(2)
                                                              .withMaxConnections(concurrency));
        if (metrics) {
            builder.withMetricsCollector(collector);
        }
        var ddb = builder.build();

        var getReq = new com.amazonaws.services.dynamodbv2.model.GetItemRequest()
            .withTableName(BenchmarkItems.TABLE_NAME)
            .withKey(Map.of("pk", new com.amazonaws.services.dynamodbv2.model.AttributeValue()
                .withS(BenchmarkItems.SMALL_KEY)));
        var putReq = new com.amazonaws.services.dynamodbv2.model.PutItemRequest()
            .withTableName(BenchmarkItems.TABLE_NAME)
            .withItem(BenchmarkItems.toV1(BenchmarkItems.smallItem()));
        List<Map<String, com.amazonaws.services.dynamodbv2.model.AttributeValue>> keys = new ArrayList<>();
        List<com.amazonaws.services.dynamodbv2.model.WriteRequest> writes = new ArrayList<>();
        for (int i = 0; i < BenchmarkItems.BATCH_SIZE; i++) {
            keys.add(Map.of("pk", new com.amazonaws.services.dynamodbv2.model.AttributeValue()
                .withS(BenchmarkItems.batchKey(i))));
            writes.add(new com.amazonaws.services.dynamodbv2.model.WriteRequest()
                           .withPutRequest(new com.amazonaws.services.dynamodbv2.model.PutRequest()
                                               .withItem(BenchmarkItems.toV1(BenchmarkItems.mediumItem(i)))));
        }
        var batchGetReq = new com.amazonaws.services.dynamodbv2.model.BatchGetItemRequest()
            .withRequestItems(Map.of(BenchmarkItems.TABLE_NAME,
                                     new com.amazonaws.services.dynamodbv2.model.KeysAndAttributes().withKeys(keys)));
        var batchPutReq = new com.amazonaws.services.dynamodbv2.model.BatchWriteItemRequest()
            .withRequestItems(Map.of(BenchmarkItems.TABLE_NAME, writes));

        return new Workload() {
            public void smallGet() {
                ddb.getItem(getReq);
            }

            public void smallPut() {
                ddb.putItem(putReq);
            }

            public void batchGet() {
                ddb.batchGetItem(batchGetReq);
            }

            public void batchPut() {
                ddb.batchWriteItem(batchPutReq);
            }

            public String transport() {
                return transportName;
            }

            public void resetMetrics() {
                collector.reset();
            }

            public void printMetrics(PrintStream out) {
                collector.print(out);
            }

            public void close() {
                ddb.shutdown();
            }
        };
    }

    // ==================== V2 shared ====================

    static StaticCredentialsProvider v2Creds() {
        return StaticCredentialsProvider.create(AwsBasicCredentials.create(ACCESS_KEY, SECRET_KEY));
    }

    static ClientOverrideConfiguration v2Override(boolean metrics, MetricsSupport.V2Publisher publisher,
                                                  MetricsSupport.RequestSizeInterceptor requestSize) {
        ClientOverrideConfiguration.Builder b = ClientOverrideConfiguration.builder()
                                                                           .retryStrategy(RetryMode.STANDARD);
        if (metrics) {
            b.addMetricPublisher(publisher);
            b.addExecutionInterceptor(requestSize);
        }
        return b.build();
    }

    static software.amazon.awssdk.services.dynamodb.model.GetItemRequest v2GetReq() {
        return software.amazon.awssdk.services.dynamodb.model.GetItemRequest.builder()
            .tableName(BenchmarkItems.TABLE_NAME)
            .key(Map.of("pk", software.amazon.awssdk.services.dynamodb.model.AttributeValue
                .fromS(BenchmarkItems.SMALL_KEY)))
            .build();
    }

    private static software.amazon.awssdk.services.dynamodb.model.PutItemRequest v2PutReq() {
        return software.amazon.awssdk.services.dynamodb.model.PutItemRequest.builder()
            .tableName(BenchmarkItems.TABLE_NAME)
            .item(BenchmarkItems.toV2(BenchmarkItems.smallItem()))
            .build();
    }

    private static software.amazon.awssdk.services.dynamodb.model.BatchGetItemRequest v2BatchGetReq() {
        List<Map<String, software.amazon.awssdk.services.dynamodb.model.AttributeValue>> keys = new ArrayList<>();
        for (int i = 0; i < BenchmarkItems.BATCH_SIZE; i++) {
            keys.add(Map.of("pk", software.amazon.awssdk.services.dynamodb.model.AttributeValue
                .fromS(BenchmarkItems.batchKey(i))));
        }
        return software.amazon.awssdk.services.dynamodb.model.BatchGetItemRequest.builder()
            .requestItems(Map.of(BenchmarkItems.TABLE_NAME,
                                 software.amazon.awssdk.services.dynamodb.model.KeysAndAttributes.builder()
                                                                                                 .keys(keys).build()))
            .build();
    }

    private static software.amazon.awssdk.services.dynamodb.model.BatchWriteItemRequest v2BatchPutReq() {
        return v2BatchPutReq(false);
    }

    private static software.amazon.awssdk.services.dynamodb.model.BatchWriteItemRequest v2BatchPutReq(boolean large) {
        List<software.amazon.awssdk.services.dynamodb.model.WriteRequest> writes = new ArrayList<>();
        for (int i = 0; i < BenchmarkItems.BATCH_SIZE; i++) {
            Map<String, BenchmarkItems.Attr> item = large ? BenchmarkItems.largeItem(i) : BenchmarkItems.mediumItem(i);
            writes.add(software.amazon.awssdk.services.dynamodb.model.WriteRequest.builder()
                .putRequest(software.amazon.awssdk.services.dynamodb.model.PutRequest.builder()
                                .item(BenchmarkItems.toV2(item)).build())
                .build());
        }
        return software.amazon.awssdk.services.dynamodb.model.BatchWriteItemRequest.builder()
            .requestItems(Map.of(BenchmarkItems.TABLE_NAME, writes))
            .build();
    }

    private static software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest v2DescribeReq() {
        return software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest.builder()
            .tableName(BenchmarkItems.TABLE_NAME)
            .build();
    }

    // ==================== V2 sync (Apache5) ====================
    //
    // Apache5 is the transport V2 sync is standardizing on, so it is the one worth measuring. It is
    // pinned rather than resolved from the classpath: `dynamodb` pulls in apache5-client and
    // netty-nio-client transitively, so several SdkHttpService implementations can be present at
    // once and V2 picks by an internal priority table (ClasspathSdkHttpServiceProvider) instead of
    // failing. That made the transport an invisible variable — this module's README claimed Apache
    // 4.x for `v2-sync` while Apache5 was in fact what ran. Naming it here means the priority table,
    // and anything new that lands on the classpath, cannot change what is under test.

    private static Workload v2Sync(URI endpoint,
                                   boolean metrics,
                                   software.amazon.awssdk.http.SdkHttpClient.Builder<?> httpClientBuilder,
                                   String transportName) {
        // Before anything is measured: record which request pipeline this SDK build runs (legacy or the
        // schema path), so a results row can never be attributed to the wrong pipeline.
        PipelineCheck.report(endpoint, PipelineCheck.ClientKind.SYNC);
        MetricsSupport.V2Publisher publisher = new MetricsSupport.V2Publisher();
        MetricsSupport.RequestSizeInterceptor requestSize = new MetricsSupport.RequestSizeInterceptor();
        var ddb = software.amazon.awssdk.services.dynamodb.DynamoDbClient.builder()
            .endpointOverride(endpoint).region(Region.US_EAST_1).credentialsProvider(v2Creds())
            .httpClientBuilder(httpClientBuilder)
            .overrideConfiguration(v2Override(metrics, publisher, requestSize))
            .build();

        var getReq = v2GetReq();
        var putReq = v2PutReq();
        var batchGetReq = v2BatchGetReq();
        var batchPutReq = v2BatchPutReq();
        var batchPutLargeReq = v2BatchPutReq(true);
        var describeReq = v2DescribeReq();

        return new Workload() {
            public void smallGet() {
                ddb.getItem(getReq);
            }

            public void smallPut() {
                ddb.putItem(putReq);
            }

            public void batchGet() {
                ddb.batchGetItem(batchGetReq);
            }

            public void batchPut() {
                ddb.batchWriteItem(batchPutReq);
            }

            public void describeTable() {
                ddb.describeTable(describeReq);
            }

            public void batchPutLarge() {
                ddb.batchWriteItem(batchPutLargeReq);
            }

            public String transport() {
                return transportName;
            }

            public void resetMetrics() {
                publisher.reset();
                requestSize.reset();
            }

            public void printMetrics(PrintStream out) {
                publisher.print(out);
            }

            public double metricMeanMicros(String metricName) {
                return publisher.meanMicros(metricName);
            }

            public long maxRequestBodyBytes() {
                return requestSize.maxBytes();
            }

            public void close() {
                ddb.close();
            }
        };
    }

    // ==================== V2 async (CRT) ====================
    //
    // CRT is the transport V2 async is standardizing on, so it is the one worth measuring, and it is
    // pinned for the same reason as the sync side. Note that V2's *current* default resolution would
    // pick Netty (priority 1 in ClasspathSdkHttpServiceProvider's async table), so this benchmark is
    // deliberately measuring the intended long-term default rather than today's fallback.

    private static Workload v2Async(URI endpoint,
                                    boolean metrics,
                                    software.amazon.awssdk.http.async.SdkAsyncHttpClient httpClient,
                                    String transportName) {
        PipelineCheck.report(endpoint, PipelineCheck.ClientKind.ASYNC);
        MetricsSupport.V2Publisher publisher = new MetricsSupport.V2Publisher();
        MetricsSupport.RequestSizeInterceptor requestSize = new MetricsSupport.RequestSizeInterceptor();
        var ddb = software.amazon.awssdk.services.dynamodb.DynamoDbAsyncClient.builder()
            .endpointOverride(endpoint).region(Region.US_EAST_1).credentialsProvider(v2Creds())
            .httpClient(httpClient)
            .overrideConfiguration(v2Override(metrics, publisher, requestSize))
            .build();

        var getReq = v2GetReq();
        var putReq = v2PutReq();
        var batchGetReq = v2BatchGetReq();
        var batchPutReq = v2BatchPutReq();
        var batchPutLargeReq = v2BatchPutReq(true);
        var describeReq = v2DescribeReq();

        return new Workload() {
            public void smallGet() {
                ddb.getItem(getReq).join();
            }

            public void smallPut() {
                ddb.putItem(putReq).join();
            }

            public void batchGet() {
                ddb.batchGetItem(batchGetReq).join();
            }

            public void batchPut() {
                ddb.batchWriteItem(batchPutReq).join();
            }

            public void describeTable() {
                ddb.describeTable(describeReq).join();
            }

            public void batchPutLarge() {
                ddb.batchWriteItem(batchPutLargeReq).join();
            }

            public boolean supportsAsync() {
                return true;
            }

            public CompletableFuture<?> smallGetAsync() {
                return ddb.getItem(getReq);
            }

            public CompletableFuture<?> smallPutAsync() {
                return ddb.putItem(putReq);
            }

            public CompletableFuture<?> batchGetAsync() {
                return ddb.batchGetItem(batchGetReq);
            }

            public CompletableFuture<?> batchPutAsync() {
                return ddb.batchWriteItem(batchPutReq);
            }

            public CompletableFuture<?> describeTableAsync() {
                return ddb.describeTable(describeReq);
            }

            public CompletableFuture<?> batchPutLargeAsync() {
                return ddb.batchWriteItem(batchPutLargeReq);
            }

            public String transport() {
                return transportName;
            }

            public void resetMetrics() {
                publisher.reset();
                requestSize.reset();
            }

            public void printMetrics(PrintStream out) {
                publisher.print(out);
            }

            public double metricMeanMicros(String metricName) {
                return publisher.meanMicros(metricName);
            }

            public long maxRequestBodyBytes() {
                return requestSize.maxBytes();
            }

            public void close() {
                ddb.close();
            }
        };
    }

}
