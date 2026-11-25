package software.amazon.awssdk.services.demo;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import software.amazon.awssdk.annotations.Generated;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.awscore.auth.AuthSchemePreferenceResolver;
import software.amazon.awssdk.awscore.client.builder.AwsDefaultClientBuilder;
import software.amazon.awssdk.awscore.client.builder.ClientProtocolSupport;
import software.amazon.awssdk.awscore.client.config.AwsClientOption;
import software.amazon.awssdk.awscore.endpoint.AwsClientEndpointProvider;
import software.amazon.awssdk.awscore.endpoints.AwsEndpointAttribute;
import software.amazon.awssdk.awscore.endpoints.authscheme.EndpointAuthScheme;
import software.amazon.awssdk.awscore.endpoints.authscheme.SigV4AuthScheme;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.ClientEndpointProvider;
import software.amazon.awssdk.core.SdkPlugin;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.client.protocol.ClientProtocol;
import software.amazon.awssdk.core.client.protocol.ProtocolSettings;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.interceptor.ClasspathInterceptorChainFactory;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.core.retry.RetryMode;
import software.amazon.awssdk.endpoints.Endpoint;
import software.amazon.awssdk.http.auth.aws.scheme.AwsV4AuthScheme;
import software.amazon.awssdk.http.auth.scheme.NoAuthAuthScheme;
import software.amazon.awssdk.http.auth.spi.scheme.AuthScheme;
import software.amazon.awssdk.identity.spi.IdentityProvider;
import software.amazon.awssdk.identity.spi.IdentityProviders;
import software.amazon.awssdk.protocols.client.rpcv2.RpcV2CborProtocol;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.retries.api.RetryStrategy;
import software.amazon.awssdk.services.demo.auth.scheme.DemoAuthSchemeProvider;
import software.amazon.awssdk.services.demo.endpoints.DemoEndpointParams;
import software.amazon.awssdk.services.demo.endpoints.DemoEndpointProvider;
import software.amazon.awssdk.services.demo.internal.DemoServiceClientConfigurationBuilder;
import software.amazon.awssdk.services.demo.internal.DemoServiceSchemas;
import software.amazon.awssdk.services.demo.model.DemoException;
import software.amazon.awssdk.utils.CollectionUtils;
import software.amazon.awssdk.utils.CompletableFutureUtils;

/**
 * Internal base class for {@link DefaultDemoClientBuilder} and {@link DefaultDemoAsyncClientBuilder}.
 */
@Generated("software.amazon.awssdk:codegen")
@SdkInternalApi
abstract class DefaultDemoBaseClientBuilder<B extends DemoBaseClientBuilder<B, C>, C> extends AwsDefaultClientBuilder<B, C> {
    private final Map<String, AuthScheme<?>> additionalAuthSchemes = new HashMap<>();

    private DemoProtocol serviceProtocol;

    @Override
    protected final String serviceEndpointPrefix() {
        return "demoservice";
    }

    @Override
    protected final String serviceName() {
        return "Demo";
    }

    @Override
    protected final SdkClientConfiguration mergeServiceDefaults(SdkClientConfiguration config) {
        return config.merge(c -> {
            c.option(SdkClientOption.ENDPOINT_PROVIDER, defaultEndpointProvider())
                    .option(SdkClientOption.AUTH_SCHEME_PROVIDER, defaultAuthSchemeProvider(config))
                    .option(SdkClientOption.AUTH_SCHEMES, authSchemes())
                    .option(SdkClientOption.CRC32_FROM_COMPRESSED_DATA_ENABLED, false);
        });
    }

    @Override
    protected final SdkClientConfiguration finalizeServiceConfiguration(SdkClientConfiguration config) {
        List<ExecutionInterceptor> endpointInterceptors = new ArrayList<>();
        ClasspathInterceptorChainFactory interceptorFactory = new ClasspathInterceptorChainFactory();
        List<ExecutionInterceptor> interceptors = interceptorFactory
                .getInterceptors("software/amazon/awssdk/services/demo/execution.interceptors");
        List<ExecutionInterceptor> additionalInterceptors = new ArrayList<>();
        interceptors = CollectionUtils.mergeLists(endpointInterceptors, interceptors);
        interceptors = CollectionUtils.mergeLists(interceptors, additionalInterceptors);
        interceptors = CollectionUtils.mergeLists(interceptors, config.option(SdkClientOption.EXECUTION_INTERCEPTORS));
        SdkClientConfiguration.Builder builder = config.toBuilder();
        builder.lazyOption(SdkClientOption.IDENTITY_PROVIDERS, c -> {
            IdentityProviders.Builder result = IdentityProviders.builder();
            IdentityProvider<?> credentialsIdentityProvider = c.get(AwsClientOption.CREDENTIALS_IDENTITY_PROVIDER);
            if (credentialsIdentityProvider != null) {
                result.putIdentityProvider(credentialsIdentityProvider);
            }
            return result.build();
        });
        builder.option(SdkClientOption.EXECUTION_INTERCEPTORS, interceptors);
        builder.lazyOptionIfAbsent(
                SdkClientOption.CLIENT_ENDPOINT_PROVIDER,
                c -> {
                    Optional<URI> overrideEndpoint = AwsClientEndpointProvider.builder()
                            .serviceEndpointOverrideEnvironmentVariable("AWS_ENDPOINT_URL_DEMO")
                            .serviceEndpointOverrideSystemProperty("aws.endpointUrlDemo").serviceProfileProperty("demo")
                            .profileFile(c.get(SdkClientOption.PROFILE_FILE_SUPPLIER))
                            .profileName(c.get(SdkClientOption.PROFILE_NAME)).resolveFromOverrides();
                    if (overrideEndpoint.isPresent()) {
                        return ClientEndpointProvider.create(overrideEndpoint.get(), true);
                    }
                    URI clientEndpointUri = null;
                    Region region = c.get(AwsClientOption.AWS_REGION);
                    try {
                        DemoEndpointParams endpointParams = DemoEndpointParams.builder().region(region).build();
                        Endpoint endpoint = CompletableFutureUtils.joinLikeSync(defaultEndpointProvider().resolveEndpoint(
                                endpointParams));
                        clientEndpointUri = endpoint.url();
                    } catch (Exception e) {
                        // Endpoint resolution failed. This is expected for services with required parameters
                        // beyond region, dualstack, and FIPS. Use a placeholder that will be replaced at request time.
                        return ClientEndpointProvider.create(URI.create("https://localhost"), false);
                    }
                    if (clientEndpointUri.getHost() == null) {
                        throw SdkClientException.create("Configured region (" + region + ") resulted in an invalid URI: "
                                + clientEndpointUri + ". This is usually caused by an invalid region configuration.");
                    }
                    return ClientEndpointProvider.create(clientEndpointUri, false);
                });
        builder.lazyOptionIfAbsent(
                AwsClientOption.SIGNING_REGION,
                c -> {
                    Region region = c.get(AwsClientOption.AWS_REGION);
                    try {
                        DemoEndpointParams endpointParams = DemoEndpointParams.builder().region(region).build();
                        Endpoint endpoint = CompletableFutureUtils.joinLikeSync(defaultEndpointProvider().resolveEndpoint(
                                endpointParams));
                        List<EndpointAuthScheme> authSchemes = endpoint.attribute(AwsEndpointAttribute.AUTH_SCHEMES);
                        if (authSchemes != null && !authSchemes.isEmpty()) {
                            EndpointAuthScheme firstScheme = authSchemes.get(0);
                            if (firstScheme instanceof SigV4AuthScheme) {
                                String signingRegion = ((SigV4AuthScheme) firstScheme).signingRegion();
                                if (signingRegion != null) {
                                    return Region.of(signingRegion);
                                }
                            }
                        }
                    } catch (Exception e) {
                        // Endpoint resolution failed. Fall back to using the client region as signing region.
                    }
                    return region;
                });
        if (serviceProtocol != null) {
            ClientProtocolSupport
                    .validateSingleProtocolSelection(serviceProtocol, config.option(SdkClientOption.CLIENT_PROTOCOL));
            builder.option(SdkClientOption.CLIENT_PROTOCOL, ClientProtocolSupport.createDeclaredProtocol(
                    serviceProtocol.factory(), DemoProtocol.protocolIds(), protocolSettings()));
        }
        builder.lazyOptionIfAbsent(SdkClientOption.CLIENT_PROTOCOL,
                c -> ClientProtocolSupport.createProtocol(RpcV2CborProtocol.Factory.INSTANCE, protocolSettings()));
        return builder.build();
    }

    @Override
    protected final String signingName() {
        return "demo";
    }

    private DemoEndpointProvider defaultEndpointProvider() {
        return DemoEndpointProvider.defaultProvider();
    }

    public B authSchemeProvider(DemoAuthSchemeProvider authSchemeProvider) {
        clientConfiguration.option(SdkClientOption.AUTH_SCHEME_PROVIDER, authSchemeProvider);
        return thisBuilder();
    }

    private DemoAuthSchemeProvider defaultAuthSchemeProvider(SdkClientConfiguration config) {
        AuthSchemePreferenceResolver authSchemePreferenceProvider = AuthSchemePreferenceResolver.builder()
                .profileFile(config.option(SdkClientOption.PROFILE_FILE_SUPPLIER))
                .profileName(config.option(SdkClientOption.PROFILE_NAME)).build();
        List<String> preferences = authSchemePreferenceProvider.resolveAuthSchemePreference();
        if (!preferences.isEmpty()) {
            return DemoAuthSchemeProvider.defaultProvider(preferences);
        }
        return DemoAuthSchemeProvider.defaultProvider();
    }

    @Override
    public B putAuthScheme(AuthScheme<?> authScheme) {
        additionalAuthSchemes.put(authScheme.schemeId(), authScheme);
        return thisBuilder();
    }

    private Map<String, AuthScheme<?>> authSchemes() {
        Map<String, AuthScheme<?>> schemes = new HashMap<>(2 + this.additionalAuthSchemes.size());
        AwsV4AuthScheme awsV4AuthScheme = AwsV4AuthScheme.create();
        schemes.put(awsV4AuthScheme.schemeId(), awsV4AuthScheme);
        NoAuthAuthScheme noAuthAuthScheme = NoAuthAuthScheme.create();
        schemes.put(noAuthAuthScheme.schemeId(), noAuthAuthScheme);
        schemes.putAll(this.additionalAuthSchemes);
        return schemes;
    }

    @Override
    protected SdkClientConfiguration invokePlugins(SdkClientConfiguration config) {
        List<SdkPlugin> internalPlugins = internalPlugins(config);
        List<SdkPlugin> externalPlugins = plugins();
        if (internalPlugins.isEmpty() && externalPlugins.isEmpty()) {
            return config;
        }
        List<SdkPlugin> plugins = CollectionUtils.mergeLists(internalPlugins, externalPlugins);
        SdkClientConfiguration.Builder configuration = config.toBuilder();
        DemoServiceClientConfigurationBuilder serviceConfigBuilder = new DemoServiceClientConfigurationBuilder(configuration);
        for (SdkPlugin plugin : plugins) {
            plugin.configureClient(serviceConfigBuilder);
        }
        updateRetryStrategyClientConfiguration(configuration);
        return configuration.build();
    }

    private void updateRetryStrategyClientConfiguration(SdkClientConfiguration.Builder configuration) {
        ClientOverrideConfiguration.Builder builder = configuration.asOverrideConfigurationBuilder();
        RetryMode retryMode = builder.retryMode();
        if (retryMode != null) {
            configuration.option(SdkClientOption.RETRY_STRATEGY, AwsRetryStrategy.forRetryMode(retryMode,
                    configuration.option(SdkClientOption.PROFILE_FILE_SUPPLIER),
                    configuration.option(SdkClientOption.PROFILE_NAME)));
        } else {
            Consumer<RetryStrategy.Builder<?, ?>> configurator = builder.retryStrategyConfigurator();
            if (configurator != null) {
                RetryMode defaultRetryMode = RetryMode.resolver()
                        .profileFile(configuration.option(SdkClientOption.PROFILE_FILE_SUPPLIER))
                        .profileName(configuration.option(SdkClientOption.PROFILE_NAME))
                        .defaultRetryMode(configuration.option(SdkClientOption.DEFAULT_RETRY_MODE)).resolve();
                RetryStrategy.Builder<?, ?> defaultBuilder = AwsRetryStrategy.forRetryMode(defaultRetryMode,
                        configuration.option(SdkClientOption.PROFILE_FILE_SUPPLIER),
                        configuration.option(SdkClientOption.PROFILE_NAME)).toBuilder();
                configurator.accept(defaultBuilder);
                configuration.option(SdkClientOption.RETRY_STRATEGY, defaultBuilder.build());
            } else {
                RetryStrategy retryStrategy = builder.retryStrategy();
                if (retryStrategy != null) {
                    configuration.option(SdkClientOption.RETRY_STRATEGY, retryStrategy);
                }
            }
        }
        configuration.option(SdkClientOption.CONFIGURED_RETRY_MODE, null);
        configuration.option(SdkClientOption.CONFIGURED_RETRY_STRATEGY, null);
        configuration.option(SdkClientOption.CONFIGURED_RETRY_CONFIGURATOR, null);
    }

    private List<SdkPlugin> internalPlugins(SdkClientConfiguration config) {
        return Collections.emptyList();
    }

    protected static void validateClientOptions(SdkClientConfiguration c) {
        ClientProtocolSupport.validateMessageExchange(c);
    }

    public B protocol(ClientProtocol<?, ?> protocol) {
        clientConfiguration.option(SdkClientOption.CLIENT_PROTOCOL, protocol);
        return thisBuilder();
    }

    public B serviceProtocol(DemoProtocol serviceProtocol) {
        this.serviceProtocol = serviceProtocol;
        return thisBuilder();
    }

    private static ProtocolSettings protocolSettings() {
        return ProtocolSettings.builder().serviceSchema(DemoServiceSchemas.SERVICE).serviceVersion("2024-01-01")
                .baseExceptionBuilder(DemoException::builder).build();
    }
}
