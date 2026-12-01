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
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.AwsExecutionAttribute;
import software.amazon.awssdk.awscore.AwsRequest;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.awscore.client.config.AwsClientOption;
import software.amazon.awssdk.awscore.client.http.NoopTestAwsRequest;
import software.amazon.awssdk.awscore.internal.identity.AwsRequestIdentityProviderResolver;
import software.amazon.awssdk.core.SdkClient;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.core.client.config.ClientOption;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.client.handler.ClientExecutionParams;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.core.internal.interceptor.ExecutionAttributesTemplate;
import software.amazon.awssdk.endpoints.EndpointProvider;
import software.amazon.awssdk.http.auth.spi.scheme.AuthSchemeProvider;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
import software.amazon.awssdk.identity.spi.IdentityProviders;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.utils.AttributeMap;
import software.amazon.awssdk.utils.AttributeMap.LazyValueSource;

/**
 * Tests that {@link AwsExecutionContextBuilder} seeds the client-constant execution attributes from
 * {@link AwsInternalClientOption#CLIENT_EXECUTION_ATTRIBUTES}, with the same result and precedence as the per-call puts it
 * replaces, and that request-level overrides still apply.
 */
class ClientConstantExecutionAttributesTest {
    private static final EndpointProvider CLIENT_ENDPOINT_PROVIDER = mock(EndpointProvider.class);
    private static final AuthSchemeProvider CLIENT_AUTH_SCHEME_PROVIDER = mock(AuthSchemeProvider.class);
    private static final StaticCredentialsProvider CLIENT_CREDENTIALS =
        StaticCredentialsProvider.create(AwsBasicCredentials.create("akid", "skid"));
    private static final IdentityProviders CLIENT_IDENTITY_PROVIDERS =
        IdentityProviders.builder().putIdentityProvider(CLIENT_CREDENTIALS).build();

    private static SdkClientConfiguration.Builder baseConfig() {
        return SdkClientConfiguration.builder()
                                     .option(SdkClientOption.EXECUTION_INTERCEPTORS, Collections.emptyList())
                                     .option(SdkClientOption.SERVICE_NAME, "svc")
                                     .option(AwsClientOption.AWS_REGION, Region.EU_WEST_2)
                                     .option(AwsClientOption.SERVICE_SIGNING_NAME, "svc")
                                     .option(AwsClientOption.SIGNING_REGION, Region.EU_WEST_2)
                                     .option(AwsClientOption.FIPS_ENDPOINT_ENABLED, true)
                                     .option(SdkClientOption.ENDPOINT_PROVIDER, CLIENT_ENDPOINT_PROVIDER)
                                     .option(SdkClientOption.AUTH_SCHEME_PROVIDER, CLIENT_AUTH_SCHEME_PROVIDER)
                                     .option(SdkClientOption.AUTH_SCHEMES, Collections.emptyMap())
                                     .option(SdkClientOption.IDENTITY_PROVIDERS, CLIENT_IDENTITY_PROVIDERS)
                                     .option(SdkClientOption.EXECUTION_ATTRIBUTES, new ExecutionAttributes());
    }

    private static SdkClientConfiguration.Builder withTemplate(SdkClientConfiguration.Builder config) {
        return config.lazyOption(AwsInternalClientOption.CLIENT_EXECUTION_ATTRIBUTES,
                                 AwsExecutionContextBuilder::clientConstantExecutionAttributes);
    }

    private static ExecutionAttributes attributesFor(SdkClientConfiguration config, AwsRequest request) {
        ClientExecutionParams<SdkRequest, SdkResponse> params =
            new ClientExecutionParams<SdkRequest, SdkResponse>().withInput(request)
                                                                .withFullDuplex(false)
                                                                .withOperationName("TestOperation");
        return AwsExecutionContextBuilder.invokeInterceptorsAndCreateExecutionContext(params, config)
                                         .executionAttributes();
    }

    private static AwsRequest request() {
        return NoopTestAwsRequest.builder().build();
    }

    private static AwsRequest requestWith(AwsRequestOverrideConfiguration override) {
        return NoopTestAwsRequest.builder().overrideConfiguration(override).build();
    }

    @Test
    void invokeInterceptors_whenTemplateOptionRegistered_seedsTheClientValues() {
        SdkClientConfiguration config = withTemplate(baseConfig()).build();
        assertThat(config.option(AwsInternalClientOption.CLIENT_EXECUTION_ATTRIBUTES)).isNotNull();

        ExecutionAttributes attrs = attributesFor(config, request());

        assertThat(attrs.getAttribute(AwsExecutionAttribute.AWS_REGION)).isEqualTo(Region.EU_WEST_2);
        assertThat(attrs.getAttribute(SdkExecutionAttribute.SERVICE_NAME)).isEqualTo("svc");
        assertThat(attrs.getAttribute(AwsExecutionAttribute.FIPS_ENDPOINT_ENABLED)).isTrue();
        assertThat(attrs.getAttribute(SdkInternalExecutionAttribute.ENDPOINT_PROVIDER)).isSameAs(CLIENT_ENDPOINT_PROVIDER);
        assertThat(attrs.getAttribute(SdkInternalExecutionAttribute.AUTH_SCHEME_RESOLVER))
            .isSameAs(CLIENT_AUTH_SCHEME_PROVIDER);
        assertThat(attrs.getAttribute(SdkInternalExecutionAttribute.IDENTITY_PROVIDERS)).isSameAs(CLIENT_IDENTITY_PROVIDERS);
        assertThat(attrs.getAttribute(SdkInternalExecutionAttribute.IDENTITY_PROVIDER_RESOLVER))
            .isSameAs(AwsRequestIdentityProviderResolver.create());
    }

    @Test
    void invokeInterceptors_whenTemplateOptionPresent_usesItInsteadOfReadingTheOptions() {
        SdkClientConfiguration other = baseConfig().option(SdkClientOption.SERVICE_NAME, "from-template").build();
        ExecutionAttributesTemplate template = AwsExecutionContextBuilder.clientConstantExecutionAttributes(
            new LazyValueSource() {
                @Override
                public <T> T get(AttributeMap.Key<T> key) {
                    return other.option((ClientOption<T>) key);
                }
            });
        SdkClientConfiguration config =
            baseConfig().option(AwsInternalClientOption.CLIENT_EXECUTION_ATTRIBUTES, template).build();

        assertThat(attributesFor(config, request()).getAttribute(SdkExecutionAttribute.SERVICE_NAME))
            .isEqualTo("from-template");
    }

    @Test
    void invokeInterceptors_whenNoTemplateOption_producesTheSameAttributes() {
        ExecutionAttributes withTemplate = attributesFor(withTemplate(baseConfig()).build(), request());
        ExecutionAttributes without = attributesFor(baseConfig().build(), request());

        // Per-call values that are new objects on every call, with no equals. Without PLACEHOLDER_AUTH_SCHEME the
        // signing name and region writes build a new auth scheme per call.
        for (ExecutionAttributes attrs : new ExecutionAttributes[] {withTemplate, without}) {
            attrs.putAttribute(SdkInternalExecutionAttribute.BUSINESS_METRICS, null);
            attrs.putAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME, null);
            attrs.putAttribute(SdkInternalExecutionAttribute.AUTH_SCHEME_SNAPSHOT_PRE_INTERCEPTORS, null);
            attrs.putAttribute(SdkInternalExecutionAttribute.SIGNING_METHOD_UPDATER, null);
            attrs.putAttribute(SdkExecutionAttribute.API_CALL_METRIC_COLLECTOR, null);
        }
        assertThat(withTemplate).isEqualTo(without);
    }

    @Test
    void invokeInterceptors_whenExecutionAttributeOverridesSetClientConstants_templateWinsAsThePutsDid() {
        ExecutionAttributes clientOverrides =
            new ExecutionAttributes().putAttribute(SdkExecutionAttribute.SERVICE_NAME, "client-override");
        SdkClientConfiguration config =
            withTemplate(baseConfig().option(SdkClientOption.EXECUTION_ATTRIBUTES, clientOverrides)).build();
        AwsRequest request = requestWith(AwsRequestOverrideConfiguration.builder()
                                                                        .putExecutionAttribute(AwsExecutionAttribute.AWS_REGION,
                                                                                               Region.US_EAST_1)
                                                                        .build());

        ExecutionAttributes attrs = attributesFor(config, request);

        assertThat(attrs.getAttribute(SdkExecutionAttribute.SERVICE_NAME)).isEqualTo("svc");
        assertThat(attrs.getAttribute(AwsExecutionAttribute.AWS_REGION)).isEqualTo(Region.EU_WEST_2);
    }

    @Test
    void invokeInterceptors_whenRequestOverridesEndpointAndAuthSchemeProviders_usesTheRequestValues() {
        EndpointProvider requestEndpointProvider = mock(EndpointProvider.class);
        AuthSchemeProvider requestAuthSchemeProvider = mock(AuthSchemeProvider.class);
        AwsRequest request = requestWith(AwsRequestOverrideConfiguration.builder()
                                                                        .endpointProvider(requestEndpointProvider)
                                                                        .authSchemeProvider(requestAuthSchemeProvider)
                                                                        .build());

        ExecutionAttributes attrs = attributesFor(withTemplate(baseConfig()).build(), request);

        assertThat(attrs.getAttribute(SdkInternalExecutionAttribute.ENDPOINT_PROVIDER)).isSameAs(requestEndpointProvider);
        assertThat(attrs.getAttribute(SdkInternalExecutionAttribute.AUTH_SCHEME_RESOLVER))
            .isSameAs(requestAuthSchemeProvider);
    }

    @Test
    void invokeInterceptors_whenRequestOverridesCredentials_addsThemToACopyOfTheClientProviders() {
        StaticCredentialsProvider requestCredentials =
            StaticCredentialsProvider.create(AwsBasicCredentials.create("request-akid", "request-skid"));
        AwsRequest request = requestWith(AwsRequestOverrideConfiguration.builder()
                                                                        .credentialsProvider(requestCredentials)
                                                                        .build());

        IdentityProviders resolved = attributesFor(withTemplate(baseConfig()).build(), request)
            .getAttribute(SdkInternalExecutionAttribute.IDENTITY_PROVIDERS);

        assertThat(resolved).isNotSameAs(CLIENT_IDENTITY_PROVIDERS);
        assertThat(resolved.identityProvider(AwsCredentialsIdentity.class)).isSameAs(requestCredentials);
        assertThat(CLIENT_IDENTITY_PROVIDERS.identityProvider(AwsCredentialsIdentity.class)).isSameAs(CLIENT_CREDENTIALS);
    }

    @Test
    void invokeInterceptors_whenRequestHasOverrideWithoutCredentials_stillCopiesTheClientProviders() {
        AwsRequest request = requestWith(AwsRequestOverrideConfiguration.builder().putHeader("h", "v").build());

        IdentityProviders resolved = attributesFor(withTemplate(baseConfig()).build(), request)
            .getAttribute(SdkInternalExecutionAttribute.IDENTITY_PROVIDERS);

        assertThat(resolved).isNotSameAs(CLIENT_IDENTITY_PROVIDERS);
        assertThat(resolved.identityProvider(AwsCredentialsIdentity.class)).isSameAs(CLIENT_CREDENTIALS);
    }

    @Test
    void templateOption_whenADependedOnOptionChanges_isDerivedAgain() {
        SdkClientConfiguration config = withTemplate(baseConfig()).build();
        ExecutionAttributesTemplate before = config.option(AwsInternalClientOption.CLIENT_EXECUTION_ATTRIBUTES);

        // What a request-level plugin does: copy the configuration and change an option.
        SdkClientConfiguration changed = config.toBuilder().option(AwsClientOption.AWS_REGION, Region.US_WEST_2).build();

        assertThat(changed.option(AwsInternalClientOption.CLIENT_EXECUTION_ATTRIBUTES)).isNotSameAs(before);
        assertThat(attributesFor(changed, request()).getAttribute(AwsExecutionAttribute.AWS_REGION))
            .isEqualTo(Region.US_WEST_2);
        assertThat(config.option(AwsInternalClientOption.CLIENT_EXECUTION_ATTRIBUTES)).isSameAs(before);
    }

    @Test
    void templateOption_whenSdkClientIsAddedAfterBuild_carriesIt() {
        // The generated clients add SDK_CLIENT to the configuration the builder produced.
        SdkClientConfiguration built = withTemplate(baseConfig()).build();
        assertThat(attributesFor(built, request()).getAttribute(SdkInternalExecutionAttribute.SDK_CLIENT)).isNull();

        SdkClient sdkClient = mock(SdkClient.class);
        SdkClientConfiguration withClient = built.toBuilder().option(SdkClientOption.SDK_CLIENT, sdkClient).build();

        assertThat(attributesFor(withClient, request()).getAttribute(SdkInternalExecutionAttribute.SDK_CLIENT))
            .isSameAs(sdkClient);
    }

    @Test
    void templateOption_whenUnrelatedOptionIsAdded_isKept() {
        SdkClientConfiguration built = withTemplate(baseConfig()).build();
        ExecutionAttributesTemplate before = built.option(AwsInternalClientOption.CLIENT_EXECUTION_ATTRIBUTES);

        SdkClientConfiguration withMetadata =
            built.toBuilder().option(SdkClientOption.API_METADATA, "svc#1.0").build();

        assertThat(withMetadata.option(AwsInternalClientOption.CLIENT_EXECUTION_ATTRIBUTES)).isSameAs(before);
    }
}
