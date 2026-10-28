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

package software.amazon.awssdk.services;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.core.protocol.MarshallLocation;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.protocolrestjson.ProtocolRestJsonAsyncClient;
import software.amazon.awssdk.services.protocolrestjson.ProtocolRestJsonClient;
import software.amazon.awssdk.services.protocolrestxml.ProtocolRestXmlAsyncClient;
import software.amazon.awssdk.services.protocolrestxml.ProtocolRestXmlClient;
import software.amazon.awssdk.testutils.service.http.MockAsyncHttpClient;
import software.amazon.awssdk.testutils.service.http.MockSyncHttpClient;
import software.amazon.awssdk.utils.StringInputStream;

/**
 * A greedy URI label ({@code {GreedyPathParam+}}) on clients that use the legacy marshallers keeps its {@code /}
 * unescaped and escapes other characters, as the SDK did before the Smithy route. The expected path is the one the
 * Baseline_Build sends.
 */
class GreedyLabelLegacyPathTest {
    private static final String EXPECTED_PATH = "/2016-03-11/operationWithGreedyLabel/a%2Fb/c/d%20e";

    private MockSyncHttpClient syncHttp;
    private MockAsyncHttpClient asyncHttp;

    @BeforeEach
    void setup() {
        syncHttp = new MockSyncHttpClient();
        syncHttp.stubNextResponse(ok());
        asyncHttp = new MockAsyncHttpClient();
        asyncHttp.stubNextResponse(ok());
    }

    @Test
    void restXml_sync_expandsGreedyLabel() {
        ProtocolRestXmlClient client = ProtocolRestXmlClient.builder()
                                                            .httpClient(syncHttp)
                                                            .region(Region.US_WEST_2)
                                                            .credentialsProvider(AnonymousCredentialsProvider.create())
                                                            .build();
        client.operationWithGreedyLabel(r -> r.nonGreedyPathParam("a/b").greedyPathParam("c/d e"));
        assertThat(syncHttp.getLastRequest().getUri().getRawPath()).isEqualTo(EXPECTED_PATH);
    }

    @Test
    void restXml_async_expandsGreedyLabel() {
        ProtocolRestXmlAsyncClient client =
            ProtocolRestXmlAsyncClient.builder()
                                      .httpClient(asyncHttp)
                                      .region(Region.US_WEST_2)
                                      .credentialsProvider(AnonymousCredentialsProvider.create())
                                      .build();
        client.operationWithGreedyLabel(r -> r.nonGreedyPathParam("a/b").greedyPathParam("c/d e")).join();
        assertThat(asyncHttp.getLastRequest().getUri().getRawPath()).isEqualTo(EXPECTED_PATH);
    }

    @Test
    void restJson_sync_expandsGreedyLabel() {
        ProtocolRestJsonClient client = ProtocolRestJsonClient.builder()
                                                              .httpClient(syncHttp)
                                                              .region(Region.US_WEST_2)
                                                              .credentialsProvider(AnonymousCredentialsProvider.create())
                                                              .build();
        client.operationWithGreedyLabel(r -> r.nonGreedyPathParam("a/b").greedyPathParam("c/d e"));
        assertThat(syncHttp.getLastRequest().getUri().getRawPath()).isEqualTo(EXPECTED_PATH);
    }

    @Test
    void restJson_async_expandsGreedyLabel() {
        ProtocolRestJsonAsyncClient client =
            ProtocolRestJsonAsyncClient.builder()
                                       .httpClient(asyncHttp)
                                       .region(Region.US_WEST_2)
                                       .credentialsProvider(AnonymousCredentialsProvider.create())
                                       .build();
        client.operationWithGreedyLabel(r -> r.nonGreedyPathParam("a/b").greedyPathParam("c/d e")).join();
        assertThat(asyncHttp.getLastRequest().getUri().getRawPath()).isEqualTo(EXPECTED_PATH);
    }

    @Test
    void greedyLabelField_hasGreedyPathLocation() {
        assertLocations(software.amazon.awssdk.services.protocolrestxml.model.OperationWithGreedyLabelRequest
                            .builder().build().sdkFields());
        assertLocations(software.amazon.awssdk.services.protocolrestjson.model.OperationWithGreedyLabelRequest
                            .builder().build().sdkFields());
    }

    private static void assertLocations(List<SdkField<?>> fields) {
        assertThat(location(fields, "GreedyPathParam")).isEqualTo(MarshallLocation.GREEDY_PATH);
        assertThat(location(fields, "NonGreedyPathParam")).isEqualTo(MarshallLocation.PATH);
    }

    private static MarshallLocation location(List<SdkField<?>> fields, String memberName) {
        return fields.stream()
                     .filter(f -> memberName.equals(f.memberName()))
                     .findFirst()
                     .orElseThrow(() -> new AssertionError("No field " + memberName))
                     .location();
    }

    private static HttpExecuteResponse ok() {
        return HttpExecuteResponse.builder()
                                  .response(SdkHttpResponse.builder().statusCode(200).build())
                                  .responseBody(AbortableInputStream.create(new StringInputStream("")))
                                  .build();
    }
}
