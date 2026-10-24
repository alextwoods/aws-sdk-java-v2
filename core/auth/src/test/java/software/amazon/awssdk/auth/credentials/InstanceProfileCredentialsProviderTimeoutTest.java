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
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.net.SocketTimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import software.amazon.awssdk.core.exception.SdkClientException;

/**
 * {@link InstanceProfileCredentialsProvider} cases that wait out the default 1 second IMDS timeout. Moved out of
 * {@link InstanceProfileCredentialsProviderTest} unchanged so they run in their own class.
 */
public class InstanceProfileCredentialsProviderTimeoutTest extends BaseInstanceProfileCredentialsProviderTimeoutTest {
    @RegisterExtension
    static WireMockExtension wireMockServer = WireMockExtension.newInstance()
                                                               .options(wireMockConfig().dynamicPort()
                                                                                        .bindAddress(LOOPBACK_ADDRESS))
                                                               .build();

    @Override
    WireMockExtension wireMock() {
        return wireMockServer;
    }

    @Test
    void resolveCredentialsFails_WhenConnectionDelaySetToHighValue_ForDefaultConnectionTimeoutValue() {

        stubSecureCredentialsResponse(aResponse().withBody(STUB_CREDENTIALS).withFixedDelay(1100));

        InstanceProfileCredentialsProvider provider = InstanceProfileCredentialsProvider.builder().build();

        assertThatExceptionOfType(SdkClientException.class)
            .isThrownBy(provider::resolveCredentials)
            .withRootCauseExactlyInstanceOf(SocketTimeoutException.class);
    }

    @Test
    void resolveIdentityFails_WhenConnectionDelaySetToHighValue_ForDefaultConnectionTimeoutValue() {
        stubSecureCredentialsResponse(aResponse().withBody(STUB_CREDENTIALS).withFixedDelay(1100));
        InstanceProfileCredentialsProvider provider = InstanceProfileCredentialsProvider.builder().build();
        assertThatExceptionOfType(SdkClientException.class).isThrownBy(() -> provider.resolveIdentity().join())
                                                           .withRootCauseExactlyInstanceOf(SocketTimeoutException.class);

    }

    @Test
    void resolveCredentials_queriesTokenResource_socketTimeout_fallbackToInsecure() {
        wireMockServer.stubFor(put(urlPathEqualTo(TOKEN_RESOURCE_PATH)).willReturn(aResponse().withBody("some-token")
                                                                                              .withFixedDelay(Integer.MAX_VALUE)));
        wireMockServer.stubFor(get(urlPathEqualTo(CREDENTIALS_RESOURCE_PATH)).willReturn(aResponse().withBody(PROFILE_NAME)));
        wireMockServer.stubFor(get(urlPathEqualTo(CREDENTIALS_RESOURCE_PATH + PROFILE_NAME))
                                   .willReturn(aResponse().withBody(STUB_CREDENTIALS)));

        InstanceProfileCredentialsProvider provider = InstanceProfileCredentialsProvider.builder().build();
        provider.resolveCredentials();
        verifyImdsCallInsecure();
    }
}
