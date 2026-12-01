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

package software.amazon.awssdk.core.internal.http.pipeline.stages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.SelectedAuthScheme;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.http.ExecutionContext;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.InterceptorContext;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.core.internal.http.HttpClientDependencies;
import software.amazon.awssdk.core.internal.http.RequestExecutionContext;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.auth.spi.scheme.AuthScheme;
import software.amazon.awssdk.http.auth.spi.scheme.AuthSchemeOption;
import software.amazon.awssdk.http.auth.spi.signer.HttpSigner;
import software.amazon.awssdk.http.auth.spi.signer.SignerProperty;
import software.amazon.awssdk.identity.spi.Identity;
import software.amazon.awssdk.identity.spi.IdentityProvider;
import software.amazon.awssdk.identity.spi.IdentityProviders;
import software.amazon.awssdk.identity.spi.ResolveIdentityRequest;

/**
 * Tests that {@link AuthSchemeResolutionStage} reuses the call-independent part of auth scheme resolution while the
 * inputs are the same instances, still resolves the identity on every call, and resolves again when an input changes.
 */
class AuthSchemeResolutionStageCacheTest {
    private static final String SCHEME_ID = "test.scheme";
    private static final SignerProperty<String> REGION = SignerProperty.create(AuthSchemeResolutionStageCacheTest.class,
                                                                               "Region");
    private static final SignerProperty<String> NAME = SignerProperty.create(AuthSchemeResolutionStageCacheTest.class,
                                                                             "Name");

    private CountingIdentityProvider identityProvider;
    private CountingAuthScheme authScheme;
    private Map<String, AuthScheme<?>> authSchemes;
    private IdentityProviders identityProviders;
    private List<AuthSchemeOption> authOptions;
    private AuthSchemeResolutionStage stage;

    @BeforeEach
    void setup() {
        identityProvider = new CountingIdentityProvider();
        authScheme = new CountingAuthScheme(identityProvider);
        authSchemes = Collections.singletonMap(SCHEME_ID, authScheme);
        identityProviders = IdentityProviders.builder().putIdentityProvider(identityProvider).build();
        authOptions = newOptions();
        stage = new AuthSchemeResolutionStage(dependencies());
    }

    @Test
    void execute_whenInputsAreTheSameInstances_resolvesOnceAndFetchesIdentityPerCall() throws Exception {
        SelectedAuthScheme<?> first = execute(stage, newAttributes(authOptions, identityProviders));
        SelectedAuthScheme<?> second = execute(stage, newAttributes(authOptions, identityProviders));

        assertThat(authScheme.signerCalls.get()).isEqualTo(1);
        assertThat(identityProvider.resolveCalls.get()).isEqualTo(2);
        assertThat(second).isNotSameAs(first);
        assertThat(second.identity()).isNotSameAs(first.identity());
        assertThat(second.signer()).isSameAs(first.signer());
        assertThat(second.authSchemeOption()).isSameAs(first.authSchemeOption());
    }

    @Test
    void execute_whenOptionsListIsANewInstance_resolvesAgain() throws Exception {
        execute(stage, newAttributes(authOptions, identityProviders));
        execute(stage, newAttributes(newOptions(), identityProviders));

        assertThat(authScheme.signerCalls.get()).isEqualTo(2);
    }

    @Test
    void execute_whenIdentityProvidersChange_resolvesWithTheNewProviders() throws Exception {
        execute(stage, newAttributes(authOptions, identityProviders));
        CountingIdentityProvider requestProvider = new CountingIdentityProvider();
        IdentityProviders requestProviders = IdentityProviders.builder().putIdentityProvider(requestProvider).build();

        execute(stage, newAttributes(authOptions, requestProviders));

        assertThat(authScheme.signerCalls.get()).isEqualTo(2);
        assertThat(requestProvider.resolveCalls.get()).isEqualTo(1);
    }

    @Test
    void execute_whenPlaceholderIsUnmodified_cachesTheMergedOption() throws Exception {
        SelectedAuthScheme<Identity> placeholder = placeholder("us-west-2");

        SelectedAuthScheme<?> first = execute(stage, withPreExisting(placeholder, placeholder));
        SelectedAuthScheme<?> second = execute(stage, withPreExisting(placeholder, placeholder));

        assertThat(authScheme.signerCalls.get()).isEqualTo(1);
        assertThat(second.authSchemeOption()).isSameAs(first.authSchemeOption());
        assertThat(second.authSchemeOption().signerProperty(REGION)).isEqualTo("us-west-2");
        assertThat(second.authSchemeOption().signerProperty(NAME)).isEqualTo("resolved-name");
    }

    @Test
    void execute_whenInterceptorReplacedThePlaceholder_mergesEveryCallWithTheInterceptorValue() throws Exception {
        SelectedAuthScheme<Identity> before = placeholder("us-west-2");
        SelectedAuthScheme<Identity> modified = placeholder("eu-central-1");

        execute(stage, withPreExisting(before, modified));
        SelectedAuthScheme<?> second = execute(stage, withPreExisting(before, modified));

        assertThat(authScheme.signerCalls.get()).isEqualTo(2);
        assertThat(second.authSchemeOption().signerProperty(REGION)).isEqualTo("eu-central-1");
    }

    @Test
    void execute_whenEveryCallMisses_stopsRetainingAfterTheMissLimit() throws Exception {
        for (int i = 0; i < 8; i++) {
            execute(stage, newAttributes(newOptions(), identityProviders));
        }
        List<AuthSchemeOption> ninth = newOptions();
        execute(stage, newAttributes(ninth, identityProviders));
        execute(stage, newAttributes(ninth, identityProviders));

        assertThat(authScheme.signerCalls.get()).isEqualTo(10);
    }

    @Test
    void execute_whenStageIsBuiltOverCopiedDependencies_sharesTheCache() throws Exception {
        HttpClientDependencies dependencies = dependencies();
        HttpClientDependencies copy = dependencies.toBuilder()
                                                  .clientConfiguration(SdkClientConfiguration.builder().build())
                                                  .build();

        execute(new AuthSchemeResolutionStage(dependencies), newAttributes(authOptions, identityProviders));
        execute(new AuthSchemeResolutionStage(copy), newAttributes(authOptions, identityProviders));

        assertThat(authScheme.signerCalls.get()).isEqualTo(1);
    }

    private static HttpClientDependencies dependencies() {
        return HttpClientDependencies.builder().clientConfiguration(SdkClientConfiguration.builder().build()).build();
    }

    private static List<AuthSchemeOption> newOptions() {
        return Collections.singletonList(AuthSchemeOption.builder()
                                                         .schemeId(SCHEME_ID)
                                                         .putSignerProperty(NAME, "resolved-name")
                                                         .build());
    }

    @SuppressWarnings("unchecked")
    private static SelectedAuthScheme<Identity> placeholder(String region) {
        AuthSchemeOption option = AuthSchemeOption.builder().schemeId("unset").putSignerProperty(REGION, region).build();
        return new SelectedAuthScheme<>(CompletableFuture.completedFuture(null), mock(HttpSigner.class), option);
    }

    private ExecutionAttributes newAttributes(List<AuthSchemeOption> options, IdentityProviders providers) {
        return new ExecutionAttributes()
            .putAttribute(SdkInternalExecutionAttribute.AUTH_SCHEMES, authSchemes)
            .putAttribute(SdkInternalExecutionAttribute.AUTH_SCHEME_OPTIONS_RESOLVER, (req, attrs) -> options)
            .putAttribute(SdkInternalExecutionAttribute.IDENTITY_PROVIDERS, providers);
    }

    private ExecutionAttributes withPreExisting(SelectedAuthScheme<?> beforeInterceptors,
                                                SelectedAuthScheme<?> afterInterceptors) {
        return newAttributes(authOptions, identityProviders)
            .putAttribute(SdkInternalExecutionAttribute.AUTH_SCHEME_SNAPSHOT_PRE_INTERCEPTORS, beforeInterceptors)
            .putAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME, afterInterceptors);
    }

    private static SelectedAuthScheme<?> execute(AuthSchemeResolutionStage stage, ExecutionAttributes attributes)
        throws Exception {
        SdkRequest request = mock(SdkRequest.class);
        ExecutionContext executionContext =
            ExecutionContext.builder()
                            .interceptorContext(InterceptorContext.builder().request(request).build())
                            .executionAttributes(attributes)
                            .build();
        RequestExecutionContext context = RequestExecutionContext.builder()
                                                                 .executionContext(executionContext)
                                                                 .originalRequest(request)
                                                                 .build();
        stage.execute(SdkHttpFullRequest.builder(), context);
        return attributes.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME);
    }

    private static final class CountingIdentityProvider implements IdentityProvider<Identity> {
        private final AtomicInteger resolveCalls = new AtomicInteger();

        @Override
        public Class<Identity> identityType() {
            return Identity.class;
        }

        @Override
        public CompletableFuture<? extends Identity> resolveIdentity(ResolveIdentityRequest request) {
            resolveCalls.incrementAndGet();
            return CompletableFuture.completedFuture(mock(Identity.class));
        }
    }

    private static final class CountingAuthScheme implements AuthScheme<Identity> {
        private final AtomicInteger signerCalls = new AtomicInteger();
        private final IdentityProvider<Identity> fallbackProvider;

        @SuppressWarnings("unchecked")
        private final HttpSigner<Identity> signer = mock(HttpSigner.class);

        private CountingAuthScheme(IdentityProvider<Identity> fallbackProvider) {
            this.fallbackProvider = fallbackProvider;
        }

        @Override
        public String schemeId() {
            return SCHEME_ID;
        }

        @Override
        public IdentityProvider<Identity> identityProvider(IdentityProviders providers) {
            IdentityProvider<Identity> provider = providers.identityProvider(Identity.class);
            return provider != null ? provider : fallbackProvider;
        }

        @Override
        public HttpSigner<Identity> signer() {
            signerCalls.incrementAndGet();
            return signer;
        }
    }
}
