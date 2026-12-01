package software.amazon.awssdk.services.demo;

import static software.amazon.awssdk.utils.FunctionalUtils.runAndLogError;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.annotations.Generated;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.awscore.AwsExecutionAttribute;
import software.amazon.awssdk.awscore.client.handler.AwsAsyncClientHandler;
import software.amazon.awssdk.awscore.endpoints.AwsEndpointAttribute;
import software.amazon.awssdk.awscore.endpoints.AwsEndpointProviderUtils;
import software.amazon.awssdk.awscore.endpoints.authscheme.EndpointAuthScheme;
import software.amazon.awssdk.awscore.internal.AwsProtocolMetadata;
import software.amazon.awssdk.awscore.internal.AwsServiceProtocol;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.RequestOverrideConfiguration;
import software.amazon.awssdk.core.SdkPlugin;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.core.SelectedAuthScheme;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.client.handler.AsyncClientHandler;
import software.amazon.awssdk.core.endpoint.EndpointResolver;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.core.interceptor.trait.HttpChecksumRequired;
import software.amazon.awssdk.core.internal.interceptor.trait.RequestCompression;
import software.amazon.awssdk.core.metrics.CoreMetric;
import software.amazon.awssdk.core.retry.RetryMode;
import software.amazon.awssdk.core.spi.identity.AuthSchemeOptionsResolver;
import software.amazon.awssdk.endpoints.Endpoint;
import software.amazon.awssdk.http.auth.spi.scheme.AuthSchemeOption;
import software.amazon.awssdk.metrics.MetricCollector;
import software.amazon.awssdk.metrics.MetricPublisher;
import software.amazon.awssdk.metrics.NoOpMetricCollector;
import software.amazon.awssdk.protocols.client.http.ClientProtocolHandlers;
import software.amazon.awssdk.protocols.client.http.EventStreamBindings;
import software.amazon.awssdk.retries.api.RetryStrategy;
import software.amazon.awssdk.services.demo.auth.scheme.DemoAuthSchemeParams;
import software.amazon.awssdk.services.demo.auth.scheme.DemoAuthSchemeProvider;
import software.amazon.awssdk.services.demo.auth.scheme.internal.DefaultDemoAuthSchemeProvider;
import software.amazon.awssdk.services.demo.endpoints.DemoEndpointParams;
import software.amazon.awssdk.services.demo.endpoints.DemoEndpointProvider;
import software.amazon.awssdk.services.demo.endpoints.internal.DemoEndpointResolverUtils;
import software.amazon.awssdk.services.demo.internal.DemoServiceClientConfigurationBuilder;
import software.amazon.awssdk.services.demo.internal.ServiceVersionInfo;
import software.amazon.awssdk.services.demo.model.ChatThingsRequest;
import software.amazon.awssdk.services.demo.model.ChatThingsResponseHandler;
import software.amazon.awssdk.services.demo.model.DemoException;
import software.amazon.awssdk.services.demo.model.DemoOperations;
import software.amazon.awssdk.services.demo.model.GetThingRequest;
import software.amazon.awssdk.services.demo.model.GetThingResponse;
import software.amazon.awssdk.services.demo.model.ListThingsRequest;
import software.amazon.awssdk.services.demo.model.ListThingsResponse;
import software.amazon.awssdk.services.demo.model.PutThingRequest;
import software.amazon.awssdk.services.demo.model.PutThingResponse;
import software.amazon.awssdk.services.demo.model.SendThingsRequest;
import software.amazon.awssdk.services.demo.model.SendThingsResponse;
import software.amazon.awssdk.services.demo.model.ThingEvents;
import software.amazon.awssdk.services.demo.model.ThingInputs;
import software.amazon.awssdk.services.demo.model.WatchThingsRequest;
import software.amazon.awssdk.services.demo.model.WatchThingsResponseHandler;
import software.amazon.awssdk.services.demo.model.thingevents.DefaultChanged;
import software.amazon.awssdk.services.demo.model.thinginputs.DefaultAdded;
import software.amazon.awssdk.utils.CompletableFutureUtils;
import software.amazon.awssdk.utils.Validate;

/**
 * Internal implementation of {@link DemoAsyncClient}.
 *
 * @see DemoAsyncClient#builder()
 */
@Generated("software.amazon.awssdk:codegen")
@SdkInternalApi
final class DefaultDemoAsyncClient implements DemoAsyncClient {
    private static final Logger log = LoggerFactory.getLogger(DefaultDemoAsyncClient.class);

    private static final AwsProtocolMetadata protocolMetadata = AwsProtocolMetadata.builder()
            .serviceProtocol(AwsServiceProtocol.SMITHY_RPC_V2_CBOR).build();

    private final AsyncClientHandler clientHandler;

    private final SdkClientConfiguration clientConfiguration;

    private final ClientProtocolHandlers clientProtocol;

    private final ConcurrentHashMap<String, List<AuthSchemeOption>> authSchemeCache = new ConcurrentHashMap<>();

    private final AuthSchemeOptionsResolver authSchemeOptionsResolver = this::resolveAuthSchemeOptions;

    private final EndpointResolver endpointResolver = this::resolveEndpoint;

    protected DefaultDemoAsyncClient(SdkClientConfiguration clientConfiguration) {
        this.clientHandler = new AwsAsyncClientHandler(clientConfiguration);
        this.clientConfiguration = clientConfiguration.toBuilder().option(SdkClientOption.SDK_CLIENT, this)
                .option(SdkClientOption.API_METADATA, "Demo" + "#" + ServiceVersionInfo.VERSION).build();
        this.clientProtocol = ClientProtocolHandlers.create(this.clientConfiguration.option(SdkClientOption.CLIENT_PROTOCOL),
                this.clientConfiguration);
    }

    /**
     * A bidirectional event-stream operation whose input also has a member of the initial request.
     *
     * @param chatThingsRequest
     * @return A Java Future containing the result of the ChatThings operation returned by the service.<br/>
     *         The CompletableFuture returned by this method can be completed exceptionally with the following
     *         exceptions. The exception returned is wrapped with CompletionException, so you need to invoke
     *         {@link Throwable#getCause} to retrieve the underlying exception.
     *         <ul>
     *         <li>InternalException</li>
     *         <li>SdkException Base class for all exceptions that can be thrown by the SDK (both service and client).
     *         Can be used for catch all scenarios.</li>
     *         <li>SdkClientException If any client side error occurs such as an IO related failure, failure to get
     *         credentials, etc.</li>
     *         <li>DemoException Base class for all service exceptions. Unknown exceptions will be thrown as an instance
     *         of this type.</li>
     *         </ul>
     * @sample DemoAsyncClient.ChatThings
     * @see <a href="https://docs.aws.amazon.com/goto/WebAPI/demo-2024-01-01/ChatThings" target="_top">AWS API
     *      Documentation</a>
     */
    @Override
    public CompletableFuture<Void> chatThings(ChatThingsRequest chatThingsRequest, Publisher<ThingInputs> requestStream,
            ChatThingsResponseHandler asyncResponseHandler) {
        SdkClientConfiguration clientConfiguration = updateSdkClientConfiguration(chatThingsRequest, this.clientConfiguration);
        List<MetricPublisher> metricPublishers = resolveMetricPublishers(clientConfiguration, chatThingsRequest
                .overrideConfiguration().orElse(null));
        MetricCollector apiCallMetricCollector = metricPublishers.isEmpty() ? NoOpMetricCollector.create() : MetricCollector
                .create("ApiCall");
        try {
            apiCallMetricCollector.reportMetric(CoreMetric.SERVICE_ID, "Demo");
            apiCallMetricCollector.reportMetric(CoreMetric.OPERATION_NAME, "ChatThings");
            CompletableFuture<Void> future = new CompletableFuture<>();
            AsyncResponseTransformer<SdkResponse, Void> asyncResponseTransformer = clientProtocol.eventStreamResponseTransformer(
                    DemoOperations.chatThings(), thingEventsBindings(), asyncResponseHandler, future, serviceName());

            CompletableFuture<Void> executeFuture = clientHandler.execute(
                    clientProtocol
                            .eventStreamExecutionParams(DemoOperations.chatThings())
                            .withProtocolMetadata(protocolMetadata)
                            .withRequestConfiguration(clientConfiguration)
                            .withInput(chatThingsRequest)
                            .withMetricCollector(apiCallMetricCollector)
                            .withAuthSchemeOptionsResolver(authSchemeOptionsResolver)
                            .withEndpointResolver(endpointResolver)
                            .withAsyncRequestBody(
                                    AsyncRequestBody.fromPublisher(clientProtocol.encodeEvents(DemoOperations.chatThings(),
                                            thingInputsBindings(), requestStream))).withFullDuplex(true),
                    asyncResponseTransformer);
            CompletableFuture<Void> whenCompleted = executeFuture.whenComplete((r, e) -> {
                if (e != null) {
                    try {
                        asyncResponseHandler.exceptionOccurred(e);
                    } finally {
                        future.completeExceptionally(e);
                    }
                }
                publishMetrics(metricPublishers, apiCallMetricCollector);
            });
            executeFuture = CompletableFutureUtils.forwardExceptionTo(whenCompleted, executeFuture);
            return CompletableFutureUtils.forwardExceptionTo(future, executeFuture);
        } catch (Throwable t) {
            runAndLogError(log, "Exception thrown in exceptionOccurred callback, ignoring",
                    () -> asyncResponseHandler.exceptionOccurred(t));
            publishMetrics(metricPublishers, apiCallMetricCollector);
            return CompletableFutureUtils.failedFuture(t);
        }
    }

    /**
     * A plain operation with a modeled error and a host prefix.
     *
     * @param getThingRequest
     * @return A Java Future containing the result of the GetThing operation returned by the service.<br/>
     *         The CompletableFuture returned by this method can be completed exceptionally with the following
     *         exceptions. The exception returned is wrapped with CompletionException, so you need to invoke
     *         {@link Throwable#getCause} to retrieve the underlying exception.
     *         <ul>
     *         <li>InternalException</li>
     *         <li>ThingNotFoundException</li>
     *         <li>SdkException Base class for all exceptions that can be thrown by the SDK (both service and client).
     *         Can be used for catch all scenarios.</li>
     *         <li>SdkClientException If any client side error occurs such as an IO related failure, failure to get
     *         credentials, etc.</li>
     *         <li>DemoException Base class for all service exceptions. Unknown exceptions will be thrown as an instance
     *         of this type.</li>
     *         </ul>
     * @sample DemoAsyncClient.GetThing
     * @see <a href="https://docs.aws.amazon.com/goto/WebAPI/demo-2024-01-01/GetThing" target="_top">AWS API
     *      Documentation</a>
     */
    @Override
    public CompletableFuture<GetThingResponse> getThing(GetThingRequest getThingRequest) {
        SdkClientConfiguration clientConfiguration = updateSdkClientConfiguration(getThingRequest, this.clientConfiguration);
        List<MetricPublisher> metricPublishers = resolveMetricPublishers(clientConfiguration, getThingRequest
                .overrideConfiguration().orElse(null));
        MetricCollector apiCallMetricCollector = metricPublishers.isEmpty() ? NoOpMetricCollector.create() : MetricCollector
                .create("ApiCall");
        try {
            apiCallMetricCollector.reportMetric(CoreMetric.SERVICE_ID, "Demo");
            apiCallMetricCollector.reportMetric(CoreMetric.OPERATION_NAME, "GetThing");
            String hostPrefix = "data.";
            String resolvedHostExpression = "data.";

            CompletableFuture<GetThingResponse> executeFuture = clientHandler.execute(clientProtocol
                    .executionParams(DemoOperations.getThing()).withProtocolMetadata(protocolMetadata)
                    .hostPrefixExpression(resolvedHostExpression).withRequestConfiguration(clientConfiguration)
                    .withInput(getThingRequest).withMetricCollector(apiCallMetricCollector)
                    .withAuthSchemeOptionsResolver(authSchemeOptionsResolver).withEndpointResolver(endpointResolver));
            CompletableFuture<GetThingResponse> whenCompleted = publishMetricsWhenComplete(executeFuture, metricPublishers,
                    apiCallMetricCollector);
            executeFuture = CompletableFutureUtils.forwardExceptionTo(whenCompleted, executeFuture);
            return executeFuture;
        } catch (Throwable t) {
            publishMetrics(metricPublishers, apiCallMetricCollector);
            return CompletableFutureUtils.failedFuture(t);
        }
    }

    /**
     * Invokes the ListThings operation asynchronously.
     *
     * @param listThingsRequest
     * @return A Java Future containing the result of the ListThings operation returned by the service.<br/>
     *         The CompletableFuture returned by this method can be completed exceptionally with the following
     *         exceptions. The exception returned is wrapped with CompletionException, so you need to invoke
     *         {@link Throwable#getCause} to retrieve the underlying exception.
     *         <ul>
     *         <li>InternalException</li>
     *         <li>SdkException Base class for all exceptions that can be thrown by the SDK (both service and client).
     *         Can be used for catch all scenarios.</li>
     *         <li>SdkClientException If any client side error occurs such as an IO related failure, failure to get
     *         credentials, etc.</li>
     *         <li>DemoException Base class for all service exceptions. Unknown exceptions will be thrown as an instance
     *         of this type.</li>
     *         </ul>
     * @sample DemoAsyncClient.ListThings
     * @see <a href="https://docs.aws.amazon.com/goto/WebAPI/demo-2024-01-01/ListThings" target="_top">AWS API
     *      Documentation</a>
     */
    @Override
    public CompletableFuture<ListThingsResponse> listThings(ListThingsRequest listThingsRequest) {
        SdkClientConfiguration clientConfiguration = updateSdkClientConfiguration(listThingsRequest, this.clientConfiguration);
        List<MetricPublisher> metricPublishers = resolveMetricPublishers(clientConfiguration, listThingsRequest
                .overrideConfiguration().orElse(null));
        MetricCollector apiCallMetricCollector = metricPublishers.isEmpty() ? NoOpMetricCollector.create() : MetricCollector
                .create("ApiCall");
        try {
            apiCallMetricCollector.reportMetric(CoreMetric.SERVICE_ID, "Demo");
            apiCallMetricCollector.reportMetric(CoreMetric.OPERATION_NAME, "ListThings");

            CompletableFuture<ListThingsResponse> executeFuture = clientHandler.execute(clientProtocol
                    .executionParams(DemoOperations.listThings()).withProtocolMetadata(protocolMetadata)
                    .withRequestConfiguration(clientConfiguration).withInput(listThingsRequest)
                    .withMetricCollector(apiCallMetricCollector).withAuthSchemeOptionsResolver(authSchemeOptionsResolver)
                    .withEndpointResolver(endpointResolver));
            CompletableFuture<ListThingsResponse> whenCompleted = publishMetricsWhenComplete(executeFuture, metricPublishers,
                    apiCallMetricCollector);
            executeFuture = CompletableFutureUtils.forwardExceptionTo(whenCompleted, executeFuture);
            return executeFuture;
        } catch (Throwable t) {
            publishMetrics(metricPublishers, apiCallMetricCollector);
            return CompletableFutureUtils.failedFuture(t);
        }
    }

    /**
     * An operation with request compression and a required checksum.
     *
     * @param putThingRequest
     * @return A Java Future containing the result of the PutThing operation returned by the service.<br/>
     *         The CompletableFuture returned by this method can be completed exceptionally with the following
     *         exceptions. The exception returned is wrapped with CompletionException, so you need to invoke
     *         {@link Throwable#getCause} to retrieve the underlying exception.
     *         <ul>
     *         <li>InternalException</li>
     *         <li>SdkException Base class for all exceptions that can be thrown by the SDK (both service and client).
     *         Can be used for catch all scenarios.</li>
     *         <li>SdkClientException If any client side error occurs such as an IO related failure, failure to get
     *         credentials, etc.</li>
     *         <li>DemoException Base class for all service exceptions. Unknown exceptions will be thrown as an instance
     *         of this type.</li>
     *         </ul>
     * @sample DemoAsyncClient.PutThing
     * @see <a href="https://docs.aws.amazon.com/goto/WebAPI/demo-2024-01-01/PutThing" target="_top">AWS API
     *      Documentation</a>
     */
    @Override
    public CompletableFuture<PutThingResponse> putThing(PutThingRequest putThingRequest) {
        SdkClientConfiguration clientConfiguration = updateSdkClientConfiguration(putThingRequest, this.clientConfiguration);
        List<MetricPublisher> metricPublishers = resolveMetricPublishers(clientConfiguration, putThingRequest
                .overrideConfiguration().orElse(null));
        MetricCollector apiCallMetricCollector = metricPublishers.isEmpty() ? NoOpMetricCollector.create() : MetricCollector
                .create("ApiCall");
        try {
            apiCallMetricCollector.reportMetric(CoreMetric.SERVICE_ID, "Demo");
            apiCallMetricCollector.reportMetric(CoreMetric.OPERATION_NAME, "PutThing");

            CompletableFuture<PutThingResponse> executeFuture = clientHandler.execute(clientProtocol
                    .executionParams(DemoOperations.putThing())
                    .withProtocolMetadata(protocolMetadata)
                    .withRequestConfiguration(clientConfiguration)
                    .withInput(putThingRequest)
                    .withMetricCollector(apiCallMetricCollector)
                    .withAuthSchemeOptionsResolver(authSchemeOptionsResolver)
                    .withEndpointResolver(endpointResolver)
                    .putExecutionAttribute(SdkInternalExecutionAttribute.HTTP_CHECKSUM_REQUIRED, HttpChecksumRequired.create())
                    .putExecutionAttribute(SdkInternalExecutionAttribute.REQUEST_COMPRESSION,
                            RequestCompression.builder().encodings("gzip").isStreaming(false).build()));
            CompletableFuture<PutThingResponse> whenCompleted = publishMetricsWhenComplete(executeFuture, metricPublishers,
                    apiCallMetricCollector);
            executeFuture = CompletableFutureUtils.forwardExceptionTo(whenCompleted, executeFuture);
            return executeFuture;
        } catch (Throwable t) {
            publishMetrics(metricPublishers, apiCallMetricCollector);
            return CompletableFutureUtils.failedFuture(t);
        }
    }

    /**
     * An operation with an input event stream only.
     *
     * @param sendThingsRequest
     * @return A Java Future containing the result of the SendThings operation returned by the service.<br/>
     *         The CompletableFuture returned by this method can be completed exceptionally with the following
     *         exceptions. The exception returned is wrapped with CompletionException, so you need to invoke
     *         {@link Throwable#getCause} to retrieve the underlying exception.
     *         <ul>
     *         <li>InternalException</li>
     *         <li>SdkException Base class for all exceptions that can be thrown by the SDK (both service and client).
     *         Can be used for catch all scenarios.</li>
     *         <li>SdkClientException If any client side error occurs such as an IO related failure, failure to get
     *         credentials, etc.</li>
     *         <li>DemoException Base class for all service exceptions. Unknown exceptions will be thrown as an instance
     *         of this type.</li>
     *         </ul>
     * @sample DemoAsyncClient.SendThings
     * @see <a href="https://docs.aws.amazon.com/goto/WebAPI/demo-2024-01-01/SendThings" target="_top">AWS API
     *      Documentation</a>
     */
    @Override
    public CompletableFuture<SendThingsResponse> sendThings(SendThingsRequest sendThingsRequest,
            Publisher<ThingInputs> requestStream) {
        SdkClientConfiguration clientConfiguration = updateSdkClientConfiguration(sendThingsRequest, this.clientConfiguration);
        List<MetricPublisher> metricPublishers = resolveMetricPublishers(clientConfiguration, sendThingsRequest
                .overrideConfiguration().orElse(null));
        MetricCollector apiCallMetricCollector = metricPublishers.isEmpty() ? NoOpMetricCollector.create() : MetricCollector
                .create("ApiCall");
        try {
            apiCallMetricCollector.reportMetric(CoreMetric.SERVICE_ID, "Demo");
            apiCallMetricCollector.reportMetric(CoreMetric.OPERATION_NAME, "SendThings");

            CompletableFuture<SendThingsResponse> executeFuture = clientHandler.execute(clientProtocol
                    .executionParams(DemoOperations.sendThings())
                    .withProtocolMetadata(protocolMetadata)
                    .withRequestConfiguration(clientConfiguration)
                    .withInput(sendThingsRequest)
                    .withMetricCollector(apiCallMetricCollector)
                    .withAuthSchemeOptionsResolver(authSchemeOptionsResolver)
                    .withEndpointResolver(endpointResolver)
                    .withAsyncRequestBody(
                            AsyncRequestBody.fromPublisher(clientProtocol.encodeEvents(DemoOperations.sendThings(),
                                    thingInputsBindings(), requestStream)))
                    .withInitialRequestEvent(clientProtocol.sendsInitialRequestEvent(DemoOperations.sendThings())));
            CompletableFuture<SendThingsResponse> whenCompleted = publishMetricsWhenComplete(executeFuture, metricPublishers,
                    apiCallMetricCollector);
            executeFuture = CompletableFutureUtils.forwardExceptionTo(whenCompleted, executeFuture);
            return executeFuture;
        } catch (Throwable t) {
            publishMetrics(metricPublishers, apiCallMetricCollector);
            return CompletableFutureUtils.failedFuture(t);
        }
    }

    /**
     * An operation with an output event stream.
     *
     * @param watchThingsRequest
     * @return A Java Future containing the result of the WatchThings operation returned by the service.<br/>
     *         The CompletableFuture returned by this method can be completed exceptionally with the following
     *         exceptions. The exception returned is wrapped with CompletionException, so you need to invoke
     *         {@link Throwable#getCause} to retrieve the underlying exception.
     *         <ul>
     *         <li>InternalException</li>
     *         <li>SdkException Base class for all exceptions that can be thrown by the SDK (both service and client).
     *         Can be used for catch all scenarios.</li>
     *         <li>SdkClientException If any client side error occurs such as an IO related failure, failure to get
     *         credentials, etc.</li>
     *         <li>DemoException Base class for all service exceptions. Unknown exceptions will be thrown as an instance
     *         of this type.</li>
     *         </ul>
     * @sample DemoAsyncClient.WatchThings
     * @see <a href="https://docs.aws.amazon.com/goto/WebAPI/demo-2024-01-01/WatchThings" target="_top">AWS API
     *      Documentation</a>
     */
    @Override
    public CompletableFuture<Void> watchThings(WatchThingsRequest watchThingsRequest,
            WatchThingsResponseHandler asyncResponseHandler) {
        SdkClientConfiguration clientConfiguration = updateSdkClientConfiguration(watchThingsRequest, this.clientConfiguration);
        List<MetricPublisher> metricPublishers = resolveMetricPublishers(clientConfiguration, watchThingsRequest
                .overrideConfiguration().orElse(null));
        MetricCollector apiCallMetricCollector = metricPublishers.isEmpty() ? NoOpMetricCollector.create() : MetricCollector
                .create("ApiCall");
        try {
            apiCallMetricCollector.reportMetric(CoreMetric.SERVICE_ID, "Demo");
            apiCallMetricCollector.reportMetric(CoreMetric.OPERATION_NAME, "WatchThings");
            CompletableFuture<Void> future = new CompletableFuture<>();
            AsyncResponseTransformer<SdkResponse, Void> asyncResponseTransformer = clientProtocol.eventStreamResponseTransformer(
                    DemoOperations.watchThings(), thingEventsBindings(), asyncResponseHandler, future, serviceName());

            CompletableFuture<Void> executeFuture = clientHandler.execute(
                    clientProtocol.eventStreamExecutionParams(DemoOperations.watchThings())
                            .withProtocolMetadata(protocolMetadata).withRequestConfiguration(clientConfiguration)
                            .withInput(watchThingsRequest).withMetricCollector(apiCallMetricCollector)
                            .withAuthSchemeOptionsResolver(authSchemeOptionsResolver)
                            .withEndpointResolver(endpointResolver), asyncResponseTransformer);
            CompletableFuture<Void> whenCompleted = executeFuture.whenComplete((r, e) -> {
                if (e != null) {
                    try {
                        asyncResponseHandler.exceptionOccurred(e);
                    } finally {
                        future.completeExceptionally(e);
                    }
                }
                publishMetrics(metricPublishers, apiCallMetricCollector);
            });
            executeFuture = CompletableFutureUtils.forwardExceptionTo(whenCompleted, executeFuture);
            return CompletableFutureUtils.forwardExceptionTo(future, executeFuture);
        } catch (Throwable t) {
            runAndLogError(log, "Exception thrown in exceptionOccurred callback, ignoring",
                    () -> asyncResponseHandler.exceptionOccurred(t));
            publishMetrics(metricPublishers, apiCallMetricCollector);
            return CompletableFutureUtils.failedFuture(t);
        }
    }

    @Override
    public final DemoServiceClientConfiguration serviceClientConfiguration() {
        return new DemoServiceClientConfigurationBuilder(this.clientConfiguration.toBuilder()).build();
    }

    @Override
    public final String serviceName() {
        return SERVICE_NAME;
    }

    private static EventStreamBindings<ThingEvents> thingEventsBindings() {
        return EventStreamBindings.<ThingEvents> builder().event("Changed", DefaultChanged.class, ThingEvents::changedBuilder)
                .unknownEvent(ThingEvents.UNKNOWN).baseException(DemoException::builder).build();
    }

    private static EventStreamBindings<ThingInputs> thingInputsBindings() {
        return EventStreamBindings.<ThingInputs> builder().event("Added", DefaultAdded.class, ThingInputs::addedBuilder)
                .baseException(DemoException::builder).build();
    }

    private static List<MetricPublisher> resolveMetricPublishers(SdkClientConfiguration clientConfiguration,
            RequestOverrideConfiguration requestOverrideConfiguration) {
        List<MetricPublisher> publishers = null;
        if (requestOverrideConfiguration != null) {
            publishers = requestOverrideConfiguration.metricPublishers();
        }
        if (publishers == null || publishers.isEmpty()) {
            publishers = clientConfiguration.option(SdkClientOption.METRIC_PUBLISHERS);
        }
        if (publishers == null) {
            publishers = Collections.emptyList();
        }
        return publishers;
    }

    /**
     * Publishes the collected API call metrics to each configured publisher.
     */
    private static void publishMetrics(List<MetricPublisher> metricPublishers, MetricCollector apiCallMetricCollector) {
        for (MetricPublisher metricPublisher : metricPublishers) {
            metricPublisher.publish(apiCallMetricCollector.collect());
        }
    }

    /**
     * Publishes the collected API call metrics once {@code future} completes, normally or exceptionally.
     */
    private static <T> CompletableFuture<T> publishMetricsWhenComplete(CompletableFuture<T> future,
            List<MetricPublisher> metricPublishers, MetricCollector apiCallMetricCollector) {
        return future.whenComplete((r, e) -> publishMetrics(metricPublishers, apiCallMetricCollector));
    }

    private List<AuthSchemeOption> resolveAuthSchemeOptions(SdkRequest request, ExecutionAttributes executionAttributes) {
        String operationName = executionAttributes.getAttribute(SdkExecutionAttribute.OPERATION_NAME);
        DemoAuthSchemeProvider requestAuthSchemeProvider = request
                .overrideConfiguration()
                .flatMap(c -> c.authSchemeProvider())
                .map(p -> Validate
                        .isInstanceOf(DemoAuthSchemeProvider.class, p, "Expected an instance of DemoAuthSchemeProvider"))
                .orElse(null);
        DemoAuthSchemeProvider authSchemeProvider = requestAuthSchemeProvider != null ? requestAuthSchemeProvider : Validate
                .isInstanceOf(DemoAuthSchemeProvider.class,
                        executionAttributes.getAttribute(SdkInternalExecutionAttribute.AUTH_SCHEME_RESOLVER),
                        "Expected an instance of DemoAuthSchemeProvider");
        boolean useCache = requestAuthSchemeProvider == null && authSchemeProvider instanceof DefaultDemoAuthSchemeProvider;
        String cacheKey = String.valueOf(executionAttributes.getAttribute(AwsExecutionAttribute.AWS_REGION));
        if (useCache) {
            List<AuthSchemeOption> cached = authSchemeCache.get(cacheKey);
            if (cached != null) {
                return cached;
            }
        }
        DemoAuthSchemeParams.Builder paramsBuilder = DemoAuthSchemeParams.builder().operation(operationName);
        paramsBuilder.region(executionAttributes.getAttribute(AwsExecutionAttribute.AWS_REGION));
        List<AuthSchemeOption> options = authSchemeProvider.resolveAuthScheme(paramsBuilder.build());
        if (useCache) {
            options = Collections.unmodifiableList(options);
            authSchemeCache.put(cacheKey, options);
        }
        return options;
    }

    private Endpoint resolveEndpoint(SdkRequest request, ExecutionAttributes executionAttributes) {
        String operationName = executionAttributes.getAttribute(SdkExecutionAttribute.OPERATION_NAME);
        DemoEndpointProvider provider = (DemoEndpointProvider) executionAttributes
                .getAttribute(SdkInternalExecutionAttribute.ENDPOINT_PROVIDER);
        try {
            DemoEndpointParams endpointParams = DemoEndpointResolverUtils.ruleParams(request, executionAttributes);
            Endpoint endpoint = provider.resolveEndpoint(endpointParams).join();
            if (!AwsEndpointProviderUtils.disableHostPrefixInjection(executionAttributes)) {
                Optional<String> hostPrefix = DemoEndpointResolverUtils.hostPrefix(operationName, request);
                if (hostPrefix.isPresent()) {
                    endpoint = AwsEndpointProviderUtils.addHostPrefix(endpoint, hostPrefix.get());
                }
            }
            List<EndpointAuthScheme> endpointAuthSchemes = endpoint.attribute(AwsEndpointAttribute.AUTH_SCHEMES);
            SelectedAuthScheme<?> selectedAuthScheme = executionAttributes
                    .getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME);
            if (endpointAuthSchemes != null && selectedAuthScheme != null) {
                selectedAuthScheme = DemoEndpointResolverUtils.authSchemeWithEndpointSignerProperties(endpointAuthSchemes,
                        selectedAuthScheme);
                executionAttributes.putAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME, selectedAuthScheme);
            }
            DemoEndpointResolverUtils.setMetricValues(endpoint, executionAttributes);
            return endpoint;
        } catch (CompletionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof SdkClientException) {
                throw (SdkClientException) cause;
            }
            throw SdkClientException.create("Endpoint resolution failed: " + cause.getMessage(), cause);
        }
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

    private SdkClientConfiguration updateSdkClientConfiguration(SdkRequest request, SdkClientConfiguration clientConfiguration) {
        List<SdkPlugin> plugins = request.overrideConfiguration().map(c -> c.plugins()).orElse(Collections.emptyList());
        if (plugins.isEmpty()) {
            return clientConfiguration;
        }
        SdkClientConfiguration.Builder configuration = clientConfiguration.toBuilder();
        DemoServiceClientConfigurationBuilder serviceConfigBuilder = new DemoServiceClientConfigurationBuilder(configuration);
        for (SdkPlugin plugin : plugins) {
            plugin.configureClient(serviceConfigBuilder);
        }
        updateRetryStrategyClientConfiguration(configuration);
        return configuration.build();
    }

    @Override
    public void close() {
        clientHandler.close();
    }
}
