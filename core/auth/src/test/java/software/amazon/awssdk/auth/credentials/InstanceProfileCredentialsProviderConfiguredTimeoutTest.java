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
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import software.amazon.awssdk.core.SdkSystemSetting;
import software.amazon.awssdk.core.useragent.BusinessMetricFeatureId;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;

/**
 * {@link InstanceProfileCredentialsProvider} cases where a configured IMDS timeout above the 1 second default lets a 1.3 second
 * response succeed. Moved out of {@link InstanceProfileCredentialsProviderTest} unchanged so they run in their own class.
 */
public class InstanceProfileCredentialsProviderConfiguredTimeoutTest extends BaseInstanceProfileCredentialsProviderTimeoutTest {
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
    void resolveCredentials_WhenConnectionDelaySetToHighValue() {
        ENVIRONMENT_VARIABLE_HELPER.set(SdkSystemSetting.AWS_METADATA_SERVICE_TIMEOUT, "10");
        stubSecureCredentialsResponse(aResponse().withBody(STUB_CREDENTIALS).withFixedDelay(1300));
        InstanceProfileCredentialsProvider provider = InstanceProfileCredentialsProvider.builder().build();
        AwsCredentials credentials = provider.resolveCredentials();
        assertThat(credentials.accessKeyId()).isEqualTo("ACCESS_KEY_ID");
        assertThat(credentials.secretAccessKey()).isEqualTo("SECRET_ACCESS_KEY");
        assertThat(credentials.providerName()).isPresent().contains(BusinessMetricFeatureId.CREDENTIALS_IMDS.value());
        verifyImdsCallWithToken();
    }

    @Test
    void resolveIdentity_WhenConnectionDelaySetToHighValue() {
        ENVIRONMENT_VARIABLE_HELPER.set(SdkSystemSetting.AWS_METADATA_SERVICE_TIMEOUT, "10");
        stubSecureCredentialsResponse(aResponse().withBody(STUB_CREDENTIALS).withFixedDelay(1300));
        InstanceProfileCredentialsProvider provider = InstanceProfileCredentialsProvider.builder().build();
        AwsCredentialsIdentity credentialsIdentity = provider.resolveIdentity().join();
        assertThat(credentialsIdentity.accessKeyId()).isEqualTo("ACCESS_KEY_ID");
        assertThat(credentialsIdentity.secretAccessKey()).isEqualTo("SECRET_ACCESS_KEY");
        assertThat(credentialsIdentity.providerName()).isPresent().contains(BusinessMetricFeatureId.CREDENTIALS_IMDS.value());
        verifyImdsCallWithToken();
    }
}
