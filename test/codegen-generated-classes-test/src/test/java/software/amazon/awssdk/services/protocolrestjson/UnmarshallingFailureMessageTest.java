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

package software.amazon.awssdk.services.protocolrestjson;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.UncheckedIOException;
import java.net.URI;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.testutils.service.http.MockAsyncHttpClient;
import software.amazon.awssdk.testutils.service.http.MockSyncHttpClient;
import software.amazon.awssdk.utils.StringInputStream;

/**
 * A response body that cannot be deserialized fails the call with the message of earlier SDK clients: the request
 * pipeline wraps the codec's failure once, and the client protocol does not add its own "Unable to unmarshall
 * &lt;Operation&gt;" layer. As in earlier SDK restJson1 clients, whose JSON parser reports the failure as an
 * {@code IOException}, the default retry strategy retries it: the call fails after 4 attempts.
 */
public class UnmarshallingFailureMessageTest {
    private static final String CAUSE =
        "Expected '{' for com.amazonaws.amazonprotocolrestjson#AllTypesStructure, found: 'r'";
    private static final int DEFAULT_MAX_ATTEMPTS = 4;

    @Test
    public void sync_malformedBody_isRetriedAndWrappedOnceByTheResponseHandler() {
        MockSyncHttpClient http = new MockSyncHttpClient();
        http.stubResponses(malformedResponses());
        ProtocolRestJsonClient client = ProtocolRestJsonClient.builder()
                                                              .httpClient(http)
                                                              .credentialsProvider(AnonymousCredentialsProvider.create())
                                                              .region(Region.US_WEST_2)
                                                              .endpointOverride(URI.create("http://localhost"))
                                                              .build();

        assertThatThrownBy(() -> client.allTypes(r -> { }))
            .isExactlyInstanceOf(SdkClientException.class)
            .hasMessage("Unable to unmarshall response (" + CAUSE + "). Response Code: 200, Response Text: null "
                        + "(SDK Attempt Count: " + DEFAULT_MAX_ATTEMPTS + ")")
            .hasCauseInstanceOf(UncheckedIOException.class);
        assertThat(http.getRequests()).hasSize(DEFAULT_MAX_ATTEMPTS);
    }

    @Test
    public void async_malformedBody_isRetriedAndWrappedOnceByTheRequestPipeline() {
        MockAsyncHttpClient http = new MockAsyncHttpClient();
        http.stubResponses(malformedResponses());
        ProtocolRestJsonAsyncClient client = ProtocolRestJsonAsyncClient.builder()
                                                                        .httpClient(http)
                                                                        .credentialsProvider(
                                                                            AnonymousCredentialsProvider.create())
                                                                        .region(Region.US_WEST_2)
                                                                        .endpointOverride(URI.create("http://localhost"))
                                                                        .build();

        assertThatThrownBy(() -> client.allTypes(r -> { }).join())
            .isInstanceOf(CompletionException.class)
            .satisfies(e -> assertThat(e.getCause())
                .isExactlyInstanceOf(SdkClientException.class)
                .hasMessage("Unable to execute HTTP request: " + CAUSE + " (SDK Attempt Count: " + DEFAULT_MAX_ATTEMPTS
                            + ")")
                .hasCauseInstanceOf(UncheckedIOException.class));
        assertThat(http.getRequests()).hasSize(DEFAULT_MAX_ATTEMPTS);
    }

    /**
     * One response per attempt, each with its own unread body.
     */
    private static HttpExecuteResponse[] malformedResponses() {
        HttpExecuteResponse[] responses = new HttpExecuteResponse[DEFAULT_MAX_ATTEMPTS];
        for (int i = 0; i < responses.length; i++) {
            responses[i] = HttpExecuteResponse.builder()
                                              .response(SdkHttpResponse.builder().statusCode(200).build())
                                              .responseBody(AbortableInputStream.create(new StringInputStream("response")))
                                              .build();
        }
        return responses;
    }
}
