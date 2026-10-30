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

package software.amazon.awssdk.schemaserde.sourcecompat;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.client.protocol.ClientProtocol;
import software.amazon.awssdk.schemaserde.sourcecompat.MockedCalls.NoNetworkAsyncHttpClient;
import software.amazon.awssdk.schemaserde.sourcecompat.MockedCalls.NoNetworkHttpClient;
import software.amazon.awssdk.schemaserde.sourcecompat.fixtures.ClientSettings;
import software.amazon.awssdk.schemaserde.sourcecompat.fixtures.CloudWatchFixture;
import software.amazon.awssdk.schemaserde.sourcecompat.fixtures.SqsFixture;
import software.amazon.awssdk.services.cloudwatch.CloudWatchAsyncClient;
import software.amazon.awssdk.services.cloudwatch.CloudWatchAsyncClientBuilder;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClientBuilder;
import software.amazon.awssdk.services.cloudwatch.CloudWatchProtocol;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.SqsProtocol;
import software.amazon.awssdk.testutils.mock.MockPlugin;

/**
 * The branch-only protocol-selection builder API compiles and builds working clients (tasks 15.2 and 15.3,
 * Requirements 12.1, 12.8, 16.1): a literal {@code protocol(null)}, {@code protocol(ClientProtocol)} with a variable,
 * {@code serviceProtocol(<Svc>Protocol)} with a constant and with {@code null}.
 *
 * <p>Not a fixture under {@code fixtures/}: those must compile against the Baseline_Build ({@link BaselineCompileTest}),
 * which has neither builder method. This class compiles against the feature build only. Each client makes one call
 * through {@code client-mock-plugin}, which answers with the client's protocol.
 */
class ProtocolSelectionSourceCompatTest {
    private static final String SUMMARY = CloudWatchFixture.summarize(CloudWatchFixture.describeAlarmsResponse());

    @Test
    void literalNullProtocol_buildsTheDefaultProtocol() {
        MockPlugin plugin = MockedCalls.plugin(CloudWatchFixture.describeAlarmsResponse(),
                                               CloudWatchFixture.describeAlarmsResponse());
        try (CloudWatchClient client = cloudWatch(plugin).protocol(null).build();
             CloudWatchAsyncClient asyncClient = cloudWatchAsync(plugin).protocol(null).build()) {
            assertThat(CloudWatchFixture.describeAlarms(client)).isEqualTo(SUMMARY);
            assertThat(CloudWatchFixture.describeAlarmsAsync(asyncClient).join()).isEqualTo(SUMMARY);
        }
        assertThat(plugin.getRequests()).allSatisfy(r -> assertThat(contentType(r.request().firstMatchingHeader(
            "Content-Type").orElse(null))).isEqualTo("application/cbor"));
    }

    @Test
    void protocolInstanceVariable_compilesAndNullMeansTheDefault() {
        ClientProtocol<?, ?> instance = null;
        MockPlugin plugin = MockedCalls.plugin(CloudWatchFixture.describeAlarmsResponse(),
                                               CloudWatchFixture.describeAlarmsResponse());
        try (CloudWatchClient client = cloudWatch(plugin).protocol(instance).build();
             CloudWatchAsyncClient asyncClient = cloudWatchAsync(plugin).protocol(instance).build()) {
            assertThat(CloudWatchFixture.describeAlarms(client)).isEqualTo(SUMMARY);
            assertThat(CloudWatchFixture.describeAlarmsAsync(asyncClient).join()).isEqualTo(SUMMARY);
        }
    }

    @Test
    void serviceProtocolConstant_sendsAndParsesThatProtocol() {
        MockPlugin plugin = MockedCalls.plugin(CloudWatchFixture.describeAlarmsResponse(),
                                               CloudWatchFixture.describeAlarmsResponse());
        try (CloudWatchClient client = cloudWatch(plugin).serviceProtocol(CloudWatchProtocol.AWS_QUERY).build();
             CloudWatchAsyncClient asyncClient = cloudWatchAsync(plugin).serviceProtocol(CloudWatchProtocol.AWS_QUERY)
                                                                         .build()) {
            assertThat(CloudWatchFixture.describeAlarms(client)).isEqualTo(SUMMARY);
            assertThat(CloudWatchFixture.describeAlarmsAsync(asyncClient).join()).isEqualTo(SUMMARY);
        }
        assertThat(plugin.getRequests()).hasSize(2).allSatisfy(r -> assertThat(contentType(
            r.request().firstMatchingHeader("Content-Type").orElse(null))).isEqualTo("application/x-www-form-urlencoded"));
    }

    @Test
    void nullServiceProtocol_buildsTheDefaultProtocol() {
        MockPlugin plugin = MockedCalls.plugin(CloudWatchFixture.describeAlarmsResponse());
        try (CloudWatchClient client = cloudWatch(plugin).serviceProtocol(null).build()) {
            assertThat(CloudWatchFixture.describeAlarms(client)).isEqualTo(SUMMARY);
        }
        assertThat(contentType(plugin.getRequests().get(0).request().firstMatchingHeader("Content-Type").orElse(null)))
            .isEqualTo("application/cbor");
    }

    @Test
    void singleProtocolService_selectsItsOnlyConstant() {
        MockPlugin plugin = MockedCalls.plugin(SqsFixture.receiveMessageResponse());
        try (SqsClient client = SqsClient.builder()
                                         .region(ClientSettings.REGION)
                                         .credentialsProvider(ClientSettings.credentials())
                                         .endpointOverride(ClientSettings.ENDPOINT)
                                         .httpClient(new NoNetworkHttpClient())
                                         .checksumValidationEnabled(false)
                                         .addPlugin(plugin)
                                         .serviceProtocol(SqsProtocol.AWS_JSON_1_0)
                                         .build()) {
            assertThat(SqsFixture.receiveMessage(client)).isEqualTo(SqsFixture.summarize(SqsFixture.receiveMessageResponse()));
        }
    }

    private static CloudWatchClientBuilder cloudWatch(MockPlugin plugin) {
        return CloudWatchClient.builder()
                               .region(ClientSettings.REGION)
                               .credentialsProvider(ClientSettings.credentials())
                               .endpointOverride(ClientSettings.ENDPOINT)
                               .httpClient(new NoNetworkHttpClient())
                               .addPlugin(plugin);
    }

    private static CloudWatchAsyncClientBuilder cloudWatchAsync(MockPlugin plugin) {
        return CloudWatchAsyncClient.builder()
                                    .region(ClientSettings.REGION)
                                    .credentialsProvider(ClientSettings.credentials())
                                    .endpointOverride(ClientSettings.ENDPOINT)
                                    .httpClient(new NoNetworkAsyncHttpClient())
                                    .addPlugin(plugin);
    }

    private static String contentType(String header) {
        return header == null ? null : header.split(";")[0].trim();
    }
}
