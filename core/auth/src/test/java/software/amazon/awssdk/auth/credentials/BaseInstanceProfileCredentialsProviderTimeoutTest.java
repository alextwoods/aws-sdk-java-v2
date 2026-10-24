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

package software.amazon.awssdk.auth.credentials;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import software.amazon.awssdk.core.SdkSystemSetting;
import software.amazon.awssdk.core.util.SdkUserAgent;
import software.amazon.awssdk.testutils.EnvironmentVariableHelper;
import software.amazon.awssdk.utils.DateUtils;

/**
 * Fixtures for the {@link InstanceProfileCredentialsProvider} tests that wait for an IMDS timeout. They are copied from
 * {@link InstanceProfileCredentialsProviderTest} and live in separate classes so that the {@code dev} profile's parallel test
 * forks run these waits next to the rest of the provider tests.
 */
abstract class BaseInstanceProfileCredentialsProviderTimeoutTest {
    static final String TOKEN_RESOURCE_PATH = "/latest/api/token";
    static final String CREDENTIALS_RESOURCE_PATH = "/latest/meta-data/iam/security-credentials/";
    static final String STUB_CREDENTIALS = "{\"AccessKeyId\":\"ACCESS_KEY_ID\",\"SecretAccessKey\":\"SECRET_ACCESS_KEY\","
                                           + "\"Expiration\":\""
                                           + DateUtils.formatIso8601Date(Instant.now().plus(Duration.ofDays(1)))
                                           + "\"}";
    static final String PROFILE_NAME = "some-profile";
    static final EnvironmentVariableHelper ENVIRONMENT_VARIABLE_HELPER = new EnvironmentVariableHelper();
    /**
     * The subclasses bind WireMock to this address and point IMDS at it. A server bound to 0.0.0.0 on macOS can share its port
     * with another process's 127.0.0.1 listener, which then receives the requests sent to localhost.
     */
    static final String LOOPBACK_ADDRESS = "127.0.0.1";

    private static final String TOKEN_HEADER = "x-aws-ec2-metadata-token";
    private static final String USER_AGENT_HEADER = "User-Agent";
    private static final String TOKEN_STUB = "some-token";
    private static final String USER_AGENT = SdkUserAgent.create().userAgent();
    private static final String EC2_METADATA_TOKEN_TTL_HEADER = "x-aws-ec2-metadata-token-ttl-seconds";

    /**
     * @return the subclass's WireMock server, registered there as a static {@code @RegisterExtension} field.
     */
    abstract WireMockExtension wireMock();

    @BeforeEach
    public void methodSetup() {
        ENVIRONMENT_VARIABLE_HELPER.reset();
        System.setProperty(SdkSystemSetting.AWS_EC2_METADATA_SERVICE_ENDPOINT.property(),
                           "http://" + LOOPBACK_ADDRESS + ":" + wireMock().getPort());
    }

    @AfterAll
    public static void teardown() {
        System.clearProperty(SdkSystemSetting.AWS_EC2_METADATA_SERVICE_ENDPOINT.property());
        ENVIRONMENT_VARIABLE_HELPER.reset();
    }

    void stubSecureCredentialsResponse(ResponseDefinitionBuilder responseDefinitionBuilder) {
        wireMock().stubFor(put(urlPathEqualTo(TOKEN_RESOURCE_PATH)).willReturn(aResponse().withBody(TOKEN_STUB)));
        stubCredentialsResponse(responseDefinitionBuilder);
    }

    void stubCredentialsResponse(ResponseDefinitionBuilder responseDefinitionBuilder) {
        wireMock().stubFor(get(urlPathEqualTo(CREDENTIALS_RESOURCE_PATH)).willReturn(aResponse().withBody(PROFILE_NAME)));
        wireMock().stubFor(get(urlPathEqualTo(CREDENTIALS_RESOURCE_PATH + PROFILE_NAME)).willReturn(responseDefinitionBuilder));
    }

    void verifyImdsCallWithToken() {
        wireMock().verify(putRequestedFor(urlPathEqualTo(TOKEN_RESOURCE_PATH))
                              .withHeader(USER_AGENT_HEADER, equalTo(USER_AGENT))
                              .withHeader(EC2_METADATA_TOKEN_TTL_HEADER, equalTo("21600")));
        wireMock().verify(getRequestedFor(urlPathEqualTo(CREDENTIALS_RESOURCE_PATH))
                              .withHeader(TOKEN_HEADER, equalTo(TOKEN_STUB))
                              .withHeader(USER_AGENT_HEADER, equalTo(USER_AGENT)));
        wireMock().verify(getRequestedFor(urlPathEqualTo(CREDENTIALS_RESOURCE_PATH + "some-profile"))
                              .withHeader(TOKEN_HEADER, equalTo(TOKEN_STUB))
                              .withHeader(USER_AGENT_HEADER, equalTo(USER_AGENT)));
    }

    void verifyImdsCallInsecure() {
        wireMock().verify(getRequestedFor(urlPathEqualTo(CREDENTIALS_RESOURCE_PATH))
                              .withoutHeader(TOKEN_HEADER)
                              .withHeader(USER_AGENT_HEADER, equalTo(USER_AGENT)));
        wireMock().verify(getRequestedFor(urlPathEqualTo(CREDENTIALS_RESOURCE_PATH + "some-profile"))
                              .withoutHeader(TOKEN_HEADER)
                              .withHeader(USER_AGENT_HEADER, equalTo(USER_AGENT)));
    }
}
