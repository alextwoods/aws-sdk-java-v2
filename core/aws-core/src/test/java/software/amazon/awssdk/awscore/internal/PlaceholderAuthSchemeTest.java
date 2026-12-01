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

package software.amazon.awssdk.awscore.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.signer.AwsSignerExecutionAttribute;
import software.amazon.awssdk.awscore.AwsRequest;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.awscore.client.config.AwsClientOption;
import software.amazon.awssdk.awscore.client.http.NoopTestAwsRequest;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.core.SelectedAuthScheme;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.client.handler.ClientExecutionParams;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.http.auth.aws.signer.AwsV4FamilyHttpSigner;
import software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner;
import software.amazon.awssdk.http.auth.spi.scheme.AuthSchemeOption;
import software.amazon.awssdk.http.auth.spi.signer.HttpSigner;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
import software.amazon.awssdk.regions.Region;

/**
 * Tests that {@link AwsExecutionContextBuilder} installs {@link AwsInternalClientOption#PLACEHOLDER_AUTH_SCHEME} in place
 * of the per-call {@code SERVICE_SIGNING_NAME} and {@code SIGNING_REGION} writes, with the same observable result.
 */
class PlaceholderAuthSchemeTest {

    private static final String SIGNING_NAME = "svc";
    private static final Region REGION = Region.EU_WEST_2;

    private static SelectedAuthScheme<?> legacyWritesResult() {
        ExecutionAttributes scratch = new ExecutionAttributes();
        scratch.putAttribute(AwsSignerExecutionAttribute.SERVICE_SIGNING_NAME, SIGNING_NAME)
               .putAttribute(AwsSignerExecutionAttribute.SIGNING_REGION, REGION);
        return scratch.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME);
    }

    private static SdkClientConfiguration.Builder baseConfig() {
        return SdkClientConfiguration.builder()
                                     .option(SdkClientOption.EXECUTION_INTERCEPTORS, Collections.emptyList())
                                     .option(AwsClientOption.SERVICE_SIGNING_NAME, SIGNING_NAME)
                                     .option(AwsClientOption.SIGNING_REGION, REGION)
                                     .option(AwsClientOption.AWS_REGION, REGION)
                                     .option(SdkClientOption.AUTH_SCHEMES, Collections.emptyMap())
                                     .option(SdkClientOption.EXECUTION_ATTRIBUTES, new ExecutionAttributes());
    }

    private static ClientExecutionParams<SdkRequest, SdkResponse> params(AwsRequest request) {
        return new ClientExecutionParams<SdkRequest, SdkResponse>()
            .withInput(request)
            .withFullDuplex(false)
            .withOperationName("TestOperation");
    }

    private static ExecutionAttributes createContext(AwsRequest request, SdkClientConfiguration config) {
        return AwsExecutionContextBuilder.invokeInterceptorsAndCreateExecutionContext(params(request), config)
                                         .executionAttributes();
    }

    @Test
    void createContext_withPlaceholder_readsBackAsTheLegacyWrites() {
        SdkClientConfiguration config = baseConfig()
            .option(AwsInternalClientOption.PLACEHOLDER_AUTH_SCHEME, legacyWritesResult())
            .build();

        ExecutionAttributes attrs = createContext(NoopTestAwsRequest.builder().build(), config);

        assertThat(attrs.getAttribute(AwsSignerExecutionAttribute.SERVICE_SIGNING_NAME)).isEqualTo(SIGNING_NAME);
        assertThat(attrs.getAttribute(AwsSignerExecutionAttribute.SIGNING_REGION)).isEqualTo(REGION);
        AuthSchemeOption option = attrs.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME).authSchemeOption();
        assertThat(option.schemeId()).isEqualTo("unset");
        assertThat(option.signerProperty(AwsV4FamilyHttpSigner.SERVICE_SIGNING_NAME)).isEqualTo(SIGNING_NAME);
        assertThat(option.signerProperty(AwsV4HttpSigner.REGION_NAME)).isEqualTo(REGION.id());
    }

    @Test
    void createContext_withPlaceholder_installsTheSameInstanceOnEveryCall() {
        SelectedAuthScheme<?> placeholder = legacyWritesResult();
        SdkClientConfiguration config = baseConfig()
            .option(AwsInternalClientOption.PLACEHOLDER_AUTH_SCHEME, placeholder)
            .build();

        SelectedAuthScheme<?> first = createContext(NoopTestAwsRequest.builder().build(), config)
            .getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME);
        SelectedAuthScheme<?> second = createContext(NoopTestAwsRequest.builder().build(), config)
            .getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME);

        assertThat(first).isSameAs(placeholder);
        assertThat(second).isSameAs(placeholder);
    }

    @Test
    void createContext_whenRequestSuppliesAuthScheme_layersSigningNameAndRegionOntoIt() {
        SelectedAuthScheme<?> fromRequest = new SelectedAuthScheme<>(
            CompletableFuture.completedFuture(AwsCredentialsIdentity.create("akid", "skid")),
            mock(HttpSigner.class),
            AuthSchemeOption.builder().schemeId("request-supplied").build());
        AwsRequest request = NoopTestAwsRequest.builder()
            .overrideConfiguration(AwsRequestOverrideConfiguration.builder()
                .putExecutionAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME, fromRequest)
                .build())
            .build();
        SdkClientConfiguration config = baseConfig()
            .option(AwsInternalClientOption.PLACEHOLDER_AUTH_SCHEME, legacyWritesResult())
            .build();

        ExecutionAttributes attrs = createContext(request, config);

        SelectedAuthScheme<?> selected = attrs.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME);
        assertThat(selected.authSchemeOption().schemeId()).isEqualTo("request-supplied");
        assertThat(selected.identity()).isSameAs(fromRequest.identity());
        assertThat(attrs.getAttribute(AwsSignerExecutionAttribute.SERVICE_SIGNING_NAME)).isEqualTo(SIGNING_NAME);
        assertThat(attrs.getAttribute(AwsSignerExecutionAttribute.SIGNING_REGION)).isEqualTo(REGION);
    }

    @Test
    void createContext_withoutPlaceholder_performsTheLegacyWrites() {
        SdkClientConfiguration config = baseConfig().build();

        ExecutionAttributes attrs = createContext(NoopTestAwsRequest.builder().build(), config);

        assertThat(attrs.getAttribute(AwsSignerExecutionAttribute.SERVICE_SIGNING_NAME)).isEqualTo(SIGNING_NAME);
        assertThat(attrs.getAttribute(AwsSignerExecutionAttribute.SIGNING_REGION)).isEqualTo(REGION);
        AuthSchemeOption option = attrs.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME).authSchemeOption();
        assertThat(option.schemeId()).isEqualTo("unset");
    }
}
