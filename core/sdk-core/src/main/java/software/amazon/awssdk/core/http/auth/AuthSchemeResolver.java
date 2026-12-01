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

package software.amazon.awssdk.core.http.auth;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import software.amazon.awssdk.annotations.SdkProtectedApi;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.SelectedAuthScheme;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.core.internal.util.MetricUtils;
import software.amazon.awssdk.core.metrics.CoreMetric;
import software.amazon.awssdk.core.spi.identity.AuthSchemeOptionsResolver;
import software.amazon.awssdk.core.spi.identity.RequestIdentityProviderResolver;
import software.amazon.awssdk.http.auth.spi.scheme.AuthScheme;
import software.amazon.awssdk.http.auth.spi.scheme.AuthSchemeOption;
import software.amazon.awssdk.http.auth.spi.signer.HttpSigner;
import software.amazon.awssdk.http.auth.spi.signer.SignerProperty;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
import software.amazon.awssdk.identity.spi.Identity;
import software.amazon.awssdk.identity.spi.IdentityProvider;
import software.amazon.awssdk.identity.spi.IdentityProviders;
import software.amazon.awssdk.identity.spi.ResolveIdentityRequest;
import software.amazon.awssdk.identity.spi.TokenIdentity;
import software.amazon.awssdk.metrics.MetricCollector;
import software.amazon.awssdk.metrics.SdkMetric;
import software.amazon.awssdk.utils.Logger;

/**
 * Shared utility for selecting auth schemes from a list of options.
 */
@SdkProtectedApi
public final class AuthSchemeResolver {

    private static final Logger LOG = Logger.loggerFor(AuthSchemeResolver.class);

    private AuthSchemeResolver() {
    }

    /**
     * Resolve an auth scheme from execution attributes, applying any identity provider overrides.
     * This is a convenience method for use by interceptors that need to resolve an auth scheme
     * outside of the normal pipeline flow (e.g., presign interceptors).
     *
     * @param request The SDK request (may contain credential overrides)
     * @param executionAttributes The execution attributes containing auth scheme resolution inputs
     * @return The selected auth scheme
     */
    public static SelectedAuthScheme<? extends Identity> resolveAuthScheme(
            SdkRequest request, ExecutionAttributes executionAttributes) {
        AuthSchemeOptionsResolver optionsResolver =
            executionAttributes.getAttribute(SdkInternalExecutionAttribute.AUTH_SCHEME_OPTIONS_RESOLVER);
        Map<String, AuthScheme<?>> authSchemes =
            executionAttributes.getAttribute(SdkInternalExecutionAttribute.AUTH_SCHEMES);
        IdentityProviders identityProviders =
            executionAttributes.getAttribute(SdkInternalExecutionAttribute.IDENTITY_PROVIDERS);

        RequestIdentityProviderResolver resolver =
            executionAttributes.getAttribute(SdkInternalExecutionAttribute.IDENTITY_PROVIDER_RESOLVER);
        if (resolver != null) {
            identityProviders = resolver.resolve(request, identityProviders, executionAttributes);
        }

        List<AuthSchemeOption> authOptions = optionsResolver.resolve(request, executionAttributes);
        return selectAuthScheme(authOptions, authSchemes, identityProviders, null);
    }

    /**
     * Select an auth scheme from the given options.
     *
     * @param authOptions List of auth scheme options to try in order
     * @param authSchemes Map of available auth schemes
     * @param identityProviders Identity providers to use for resolving identity
     * @param metricCollector Optional metric collector for recording identity fetch duration
     * @return The selected auth scheme
     * @throws SdkException if no auth scheme could be selected
     */
    public static SelectedAuthScheme<? extends Identity> selectAuthScheme(
            List<AuthSchemeOption> authOptions,
            Map<String, AuthScheme<?>> authSchemes,
            IdentityProviders identityProviders,
            MetricCollector metricCollector) {
        return resolve(authOptions, authSchemes, identityProviders).select(metricCollector);
    }

    /**
     * Returns the part of {@link #selectAuthScheme} that does not depend on the call: the selected option, its signer,
     * its identity provider and the identity request built from the option's identity properties. Calling
     * {@link Resolution#select(MetricCollector)} on the result resolves the identity and returns what
     * {@link #selectAuthScheme} returns.
     * <p>
     * The result depends only on the three arguments, so a caller that sees the same argument instances again may keep
     * it and only call {@link Resolution#select(MetricCollector)} per call.
     *
     * @param authOptions List of auth scheme options to try in order
     * @param authSchemes Map of available auth schemes
     * @param identityProviders Identity providers to use for resolving identity
     * @return The resolution for the first option that has an enabled scheme, an identity provider and a signer
     * @throws SdkException if no auth scheme could be selected
     */
    public static Resolution<? extends Identity> resolve(List<AuthSchemeOption> authOptions,
                                                         Map<String, AuthScheme<?>> authSchemes,
                                                         IdentityProviders identityProviders) {

        List<Supplier<String>> discardedReasons = new ArrayList<>();

        for (AuthSchemeOption authOption : authOptions) {
            AuthScheme<?> authScheme = authSchemes.get(authOption.schemeId());
            Resolution<? extends Identity> resolution =
                tryResolve(authOption, authScheme, identityProviders, discardedReasons);

            if (resolution != null) {
                if (!discardedReasons.isEmpty()) {
                    LOG.debug(() -> String.format("%s auth will be used, discarded: '%s'",
                        authOption.schemeId(),
                        discardedReasons.stream().map(Supplier::get).collect(Collectors.joining(", "))));
                }
                return resolution;
            }
        }

        throw SdkException.builder()
            .message("Failed to determine how to authenticate the user: " +
                     discardedReasons.stream().map(Supplier::get).collect(Collectors.joining(", ")))
            .build();
    }

    /**
     * An auth scheme selected by {@link #resolve} whose identity has not been resolved yet.
     *
     * @param <T> The identity type
     */
    public static final class Resolution<T extends Identity> {
        private final AuthSchemeOption authSchemeOption;
        private final HttpSigner<T> signer;
        private final IdentityProvider<T> identityProvider;
        private final ResolveIdentityRequest identityRequest;

        private Resolution(AuthSchemeOption authSchemeOption,
                           HttpSigner<T> signer,
                           IdentityProvider<T> identityProvider,
                           ResolveIdentityRequest identityRequest) {
            this.authSchemeOption = authSchemeOption;
            this.signer = signer;
            this.identityProvider = identityProvider;
            this.identityRequest = identityRequest;
        }

        /**
         * Returns the auth scheme option that {@link #select(MetricCollector)} puts on the selected auth scheme.
         */
        public AuthSchemeOption authSchemeOption() {
            return authSchemeOption;
        }

        /**
         * Returns this resolution with a different auth scheme option, for example the selected option with a
         * pre-existing scheme's properties merged in. The identity request is still the one built from the selected
         * option, as when the merge runs after {@link #selectAuthScheme}.
         */
        public Resolution<T> withAuthSchemeOption(AuthSchemeOption option) {
            if (option == authSchemeOption) {
                return this;
            }
            return new Resolution<>(option, signer, identityProvider, identityRequest);
        }

        /**
         * Resolves the identity and returns the selected auth scheme for this call.
         *
         * @param metricCollector Optional metric collector for recording identity fetch duration
         */
        public SelectedAuthScheme<T> select(MetricCollector metricCollector) {
            CompletableFuture<? extends T> identity = resolveIdentity(identityProvider, identityRequest, metricCollector);
            return new SelectedAuthScheme<>(identity, signer, authSchemeOption);
        }
    }

    /**
     * Merge properties from any pre-existing auth scheme into the selected one.
     *
     * After auth scheme resolution produces a fresh selectedAuthScheme, this method ensures that any signer properties
     * explicitly set by interceptors (e.g., signing region override) take priority over the resolved values.
     */
    public static <T extends Identity> SelectedAuthScheme<T> mergePreExistingAuthSchemeProperties(
            SelectedAuthScheme<T> selectedAuthScheme,
            ExecutionAttributes executionAttributes) {

        // The "existing" auth scheme is what's currently on SELECTED_AUTH_SCHEME - potentially modified by interceptors.
        SelectedAuthScheme<?> existingAuthScheme =
            executionAttributes.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME);

        if (existingAuthScheme == null) {
            return selectedAuthScheme;
        }

        // Snapshot taken before interceptors ran — used to detect what interceptors changed.
        SelectedAuthScheme<?> authSchemeBeforeInterceptors =
            executionAttributes.getAttribute(SdkInternalExecutionAttribute.AUTH_SCHEME_SNAPSHOT_PRE_INTERCEPTORS);

        return new SelectedAuthScheme<>(
            selectedAuthScheme.identity(),
            selectedAuthScheme.signer(),
            mergePreExistingProperties(selectedAuthScheme.authSchemeOption(), existingAuthScheme,
                                       authSchemeBeforeInterceptors)
        );
    }

    /**
     * Returns {@code selectedOption} with the properties of a pre-existing auth scheme merged in, as
     * {@link #mergePreExistingAuthSchemeProperties} does. The result depends only on the arguments.
     *
     * @param selectedOption The freshly resolved auth scheme option
     * @param existingAuthScheme The auth scheme on the execution attributes before resolution, potentially modified by
     * interceptors, or null
     * @param authSchemeBeforeInterceptors The snapshot of that auth scheme taken before interceptors ran, or null
     * @return The merged option, or {@code selectedOption} if there is no pre-existing auth scheme
     */
    public static AuthSchemeOption mergePreExistingProperties(AuthSchemeOption selectedOption,
                                                              SelectedAuthScheme<?> existingAuthScheme,
                                                              SelectedAuthScheme<?> authSchemeBeforeInterceptors) {
        if (existingAuthScheme == null) {
            return selectedOption;
        }

        // If no interceptor modified the auth scheme option, skip the diff logic. Still merge existing properties with
        // putIfAbsent so that properties from the initial placeholder (e.g., REGION_NAME) carry over to the
        // freshly resolved scheme.
        if (authSchemeBeforeInterceptors != null &&
            authSchemeBeforeInterceptors.authSchemeOption() == existingAuthScheme.authSchemeOption()) {
            AuthSchemeOption.Builder mergedOption = selectedOption.toBuilder();
            existingAuthScheme.authSchemeOption().forEachSignerProperty(mergedOption::putSignerPropertyIfAbsent);
            existingAuthScheme.authSchemeOption().forEachIdentityProperty(mergedOption::putIdentityPropertyIfAbsent);
            return mergedOption.build();
        }

        // Start with the freshly resolved auth scheme as the base.
        AuthSchemeOption.Builder mergedOption = selectedOption.toBuilder();

        // For each signer property on the interceptor-modified scheme:
        // If the interceptor changed it (differs from pre-interceptor snapshot), apply interceptor override
        // If unchanged (same as before interceptors) only add if not already on the resolved scheme
        existingAuthScheme.authSchemeOption().forEachSignerProperty(new AuthSchemeOption.SignerPropertyConsumer() {
            @Override
            public <S> void accept(SignerProperty<S> key, S value) {
                if (wasModifiedByInterceptor(authSchemeBeforeInterceptors, key, value)) {
                    mergedOption.putSignerProperty(key, value);
                } else {
                    mergedOption.putSignerPropertyIfAbsent(key, value);
                }
            }
        });

        existingAuthScheme.authSchemeOption().forEachIdentityProperty(mergedOption::putIdentityPropertyIfAbsent);

        return mergedOption.build();
    }

    /**
     * Returns true if the given property value differs from what it was before interceptors ran,
     * meaning an interceptor explicitly changed it.
     */
    private static <T> boolean wasModifiedByInterceptor(SelectedAuthScheme<?> authSchemeBeforeInterceptors,
                                                         SignerProperty<T> key, T currentValue) {
        if (authSchemeBeforeInterceptors == null) {
            return false;
        }
        T originalValue = authSchemeBeforeInterceptors.authSchemeOption().signerProperty(key);
        return !Objects.equals(originalValue, currentValue);
    }

    /**
     * Re-applies interceptor-modified signer properties onto the current auth scheme.
     * Called after endpoint resolution, which may have overwritten properties that interceptors set.
     */
    public static void applyInterceptorModifiedProperties(SelectedAuthScheme<?> currentScheme,
                                                          SelectedAuthScheme<?> authSchemeBeforeInterceptors,
                                                          SelectedAuthScheme<?> afterInterceptors,
                                                          ExecutionAttributes attrs) {
        if (afterInterceptors == null) {
            return;
        }
        doApplyInterceptorModifiedProperties(currentScheme, authSchemeBeforeInterceptors, afterInterceptors, attrs);
    }

    @SuppressWarnings("unchecked")
    private static <T extends Identity> void doApplyInterceptorModifiedProperties(
            SelectedAuthScheme<T> currentScheme,
            SelectedAuthScheme<?> authSchemeBeforeInterceptors,
            SelectedAuthScheme<?> afterInterceptors,
            ExecutionAttributes attrs) {

        // Start with the current endpoint resolved auth scheme as the base.
        AuthSchemeOption.Builder mergedOption = currentScheme.authSchemeOption().toBuilder();
        boolean[] changed = {false};

        // For each property on the post-interceptor scheme, check if the interceptor changed it.
        // If yes, apply it onto the current scheme.
        afterInterceptors.authSchemeOption().forEachSignerProperty(new AuthSchemeOption.SignerPropertyConsumer() {
            @Override
            public <S> void accept(SignerProperty<S> key, S value) {
                if (wasModifiedByInterceptor(authSchemeBeforeInterceptors, key, value)) {
                    mergedOption.putSignerProperty(key, value);
                    changed[0] = true;
                }
            }
        });

        // Only update SELECTED_AUTH_SCHEME if at least one property was re-applied.
        if (changed[0]) {
            attrs.putAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME,
                               new SelectedAuthScheme<>(currentScheme.identity(),
                                                        currentScheme.signer(),
                                                        mergedOption.build()));
        }
    }

    private static <T extends Identity> Resolution<T> tryResolve(
            AuthSchemeOption authOption,
            AuthScheme<T> authScheme,
            IdentityProviders identityProviders,
            List<Supplier<String>> discardedReasons) {

        if (authScheme == null) {
            discardedReasons.add(() -> String.format("'%s' is not enabled for this request.", authOption.schemeId()));
            return null;
        }

        IdentityProvider<T> identityProvider = authScheme.identityProvider(identityProviders);
        if (identityProvider == null) {
            discardedReasons.add(() -> String.format("'%s' does not have an identity provider configured.",
                authOption.schemeId()));
            return null;
        }

        HttpSigner<T> signer;
        try {
            signer = authScheme.signer();
        } catch (RuntimeException e) {
            discardedReasons.add(() -> String.format("'%s' signer could not be retrieved: %s",
                authOption.schemeId(), e.getMessage()));
            return null;
        }

        ResolveIdentityRequest.Builder identityRequestBuilder = ResolveIdentityRequest.builder();
        authOption.forEachIdentityProperty(identityRequestBuilder::putProperty);

        return new Resolution<>(authOption, signer, identityProvider, identityRequestBuilder.build());
    }

    private static <T extends Identity> CompletableFuture<? extends T> resolveIdentity(
            IdentityProvider<T> identityProvider,
            ResolveIdentityRequest request,
            MetricCollector metricCollector) {

        SdkMetric<Duration> metric = getIdentityMetric(identityProvider);
        if (metric == null || metricCollector == null) {
            return identityProvider.resolveIdentity(request);
        }
        return MetricUtils.reportDuration(() -> identityProvider.resolveIdentity(request), metricCollector, metric);
    }

    private static SdkMetric<Duration> getIdentityMetric(IdentityProvider<?> identityProvider) {
        Class<?> identityType = identityProvider.identityType();
        if (identityType == AwsCredentialsIdentity.class) {
            return CoreMetric.CREDENTIALS_FETCH_DURATION;
        }
        if (identityType == TokenIdentity.class) {
            return CoreMetric.TOKEN_FETCH_DURATION;
        }
        return null;
    }
}
