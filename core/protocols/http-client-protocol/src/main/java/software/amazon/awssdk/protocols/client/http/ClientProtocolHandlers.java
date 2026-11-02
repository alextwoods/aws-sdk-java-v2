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

package software.amazon.awssdk.protocols.client.http;

import java.net.URI;
import software.amazon.awssdk.annotations.SdkProtectedApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.core.ClientEndpointProvider;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.client.handler.ClientExecutionParams;
import software.amazon.awssdk.core.client.protocol.ClientProtocol;
import software.amazon.awssdk.core.client.protocol.HttpMessageExchange;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.exception.SdkServiceException;
import software.amazon.awssdk.core.http.HttpResponseHandler;
import software.amazon.awssdk.core.http.MetricCollectingHttpResponseHandler;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;
import software.amazon.awssdk.core.metrics.CoreMetric;
import software.amazon.awssdk.core.runtime.transform.Marshaller;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.protocols.client.http.internal.IdempotencyTokens;
import software.amazon.awssdk.schema.ApiOperation;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.SerializableStruct;
import software.amazon.awssdk.schema.ShapeType;
import software.amazon.awssdk.schema.TraitKey;
import software.amazon.awssdk.schema.traits.MediaTypeTrait;
import software.amazon.awssdk.utils.FunctionalUtils;
import software.amazon.awssdk.utils.Logger;
import software.amazon.awssdk.utils.StringUtils;
import software.amazon.awssdk.utils.Validate;

/**
 * Adapts a {@link ClientProtocol} that exchanges SDK HTTP messages ({@link HttpMessageExchange}) to the request
 * pipeline's {@link Marshaller} and {@link HttpResponseHandler} interfaces, so that a client generated with
 * schema-based serialization passes the same {@code ClientExecutionParams} to its client handler as a client with
 * generated marshallers: only the marshaller and the response handlers differ. The request pipeline is unchanged.
 *
 * <ul>
 *     <li>{@link #marshaller} fills an unset idempotency token, then serializes the input with
 *     {@link ClientProtocol#serializeRequest} against the client endpoint, as the generated marshallers do. A
 *     {@link Marshaller} does not see the call's execution attributes, so it passes an empty set. For a
 *     streaming blob input with a {@code @mediaType}, it sets that media type as the {@code Content-Type}; generated
 *     code wraps this marshaller in a streaming marshaller that binds the request body. The request pipeline then
 *     applies the resolved endpoint, host prefix, checksums, compression and signing.</li>
 *     <li>{@link #responseHandler} deserializes a successful response with {@link ClientProtocol#deserializeResponse},
 *     then closes the response body. For an {@link HttpClientProtocol}, a deserialization failure is thrown as the
 *     protocol's codec reports it, without the protocol's {@code Unable to unmarshall <operation>} wrapper: the request
 *     pipeline wraps it, as it wraps a failure of a generated unmarshaller. If the protocol
 *     {@linkplain HttpClientProtocol#retriesUnreadableResponse() retries unreadable responses}, the failure is an
 *     {@link java.io.UncheckedIOException} with the codec's message, which the default retry conditions retry. It
 *     leaves the connection open when the operation output has a stream member, for the response transformer. An
 *     {@link HttpResponseHandler} receives the call's execution attributes but not the request that was sent, so this
 *     handler and {@link #errorResponseHandler} pass a null request.</li>
 *     <li>{@link #errorResponseHandler} returns the exception the protocol creates for an error response. The request
 *     pipeline sends a response to the error handler when its status code is not 2xx. An {@link HttpClientProtocol}
 *     creates the exception directly; for any other protocol the handler calls
 *     {@link ClientProtocol#deserializeResponse} and returns the {@link SdkServiceException} it throws.</li>
 *     <li>{@link #executionParams} combines the three for one operation and adds the operation, the protocol and the
 *     operation's error registry to the call's execution attributes
 *     ({@link SdkExecutionAttribute#API_OPERATION}, {@link SdkExecutionAttribute#CLIENT_PROTOCOL},
 *     {@link SdkExecutionAttribute#ERROR_REGISTRY}), where interceptors can read them.</li>
 * </ul>
 *
 * <p>Both response handlers report their duration as the attempt's {@code UnmarshallingDuration} metric, as the legacy
 * protocol factories' handlers do.
 *
 * <p>A client creates one instance, in its constructor, from the protocol its configuration selects. Instances are
 * immutable and safe to use from multiple threads.
 */
@SdkProtectedApi
@ThreadSafe
public final class ClientProtocolHandlers {
    private static final Logger REQUEST_LOG = Logger.loggerFor("software.amazon.awssdk.request");
    private static final String CONTENT_TYPE = "Content-Type";

    private final ClientProtocol<SdkHttpFullRequest, SdkHttpFullResponse> protocol;
    private final ClientEndpointProvider clientEndpointProvider;

    private ClientProtocolHandlers(ClientProtocol<SdkHttpFullRequest, SdkHttpFullResponse> protocol,
                                   ClientEndpointProvider clientEndpointProvider) {
        this.protocol = protocol;
        this.clientEndpointProvider = clientEndpointProvider;
    }

    /**
     * Creates the handlers of a client.
     *
     * @param protocol the protocol the client serializes requests and deserializes responses with, normally the
     *     configuration's {@link SdkClientOption#CLIENT_PROTOCOL}
     * @param clientConfiguration the client configuration, whose {@link SdkClientOption#CLIENT_ENDPOINT_PROVIDER} gives
     *     the endpoint requests are serialized against
     * @return the handlers
     * @throws NullPointerException if the client configuration or its client endpoint provider is null
     * @throws IllegalStateException if the protocol is null or its {@link ClientProtocol#messageExchange()} is not
     *     {@link HttpMessageExchange#INSTANCE}; the message names the protocol
     */
    @SuppressWarnings("unchecked")
    public static ClientProtocolHandlers create(ClientProtocol<?, ?> protocol, SdkClientConfiguration clientConfiguration) {
        Validate.paramNotNull(clientConfiguration, "clientConfiguration");
        if (protocol == null) {
            throw new IllegalStateException("The client configuration has no SdkClientOption.CLIENT_PROTOCOL");
        }
        if (!HttpMessageExchange.INSTANCE.equals(protocol.messageExchange())) {
            throw new IllegalStateException("The client protocol " + protocol.id() + " (" + protocol + ") exchanges "
                                            + protocol.messageExchange() + ", not " + HttpMessageExchange.INSTANCE);
        }
        ClientEndpointProvider endpointProvider =
            Validate.notNull(clientConfiguration.option(SdkClientOption.CLIENT_ENDPOINT_PROVIDER),
                             "The client configuration has no SdkClientOption.CLIENT_ENDPOINT_PROVIDER");
        return new ClientProtocolHandlers((ClientProtocol<SdkHttpFullRequest, SdkHttpFullResponse>) protocol,
                                          endpointProvider);
    }

    /**
     * @return the client's protocol
     */
    public ClientProtocol<SdkHttpFullRequest, SdkHttpFullResponse> protocol() {
        return protocol;
    }

    /**
     * Returns the execution parameters of a call of an operation: its name, {@link #marshaller},
     * {@link #responseHandler} and {@link #errorResponseHandler}, and the execution attributes
     * {@link SdkExecutionAttribute#API_OPERATION} (the operation), {@link SdkExecutionAttribute#CLIENT_PROTOCOL} (the
     * client's protocol) and {@link SdkExecutionAttribute#ERROR_REGISTRY} (the operation's error registry). The caller
     * adds the input and the rest of the call's parameters.
     *
     * @param operation the operation
     * @param <I> the operation input type
     * @param <O> the operation output type
     * @return new execution parameters
     */
    public <I extends SdkRequest & SerializableStruct, O extends SerializableStruct> ClientExecutionParams<I, O>
        executionParams(ApiOperation<I, O> operation) {
        Validate.paramNotNull(operation, "operation");
        return new ClientExecutionParams<I, O>()
            .withOperationName(operation.name())
            .withMarshaller(marshaller(operation))
            .withResponseHandler(responseHandler(operation))
            .withErrorResponseHandler(errorResponseHandler(operation))
            .putExecutionAttribute(SdkExecutionAttribute.API_OPERATION, operation)
            .putExecutionAttribute(SdkExecutionAttribute.CLIENT_PROTOCOL, protocol)
            .putExecutionAttribute(SdkExecutionAttribute.ERROR_REGISTRY, operation.errorRegistry());
    }

    /**
     * Returns the marshaller of an operation. Each call of the marshaller logs the protocol and operation shape IDs at
     * DEBUG level on the {@code software.amazon.awssdk.request} logger, without member values.
     *
     * @param operation the operation
     * @param <I> the operation input type
     * @param <O> the operation output type
     * @return a marshaller that serializes the operation input with the client's protocol
     */
    public <I extends SerializableStruct, O extends SerializableStruct> Marshaller<I> marshaller(
        ApiOperation<I, O> operation) {
        Validate.paramNotNull(operation, "operation");
        return input -> serialize(operation, input);
    }

    /**
     * Returns the success response handler of an operation.
     *
     * @param operation the operation
     * @param <O> the operation output type
     * @return a handler that deserializes the operation output with the client's protocol
     */
    public <O extends SerializableStruct> HttpResponseHandler<O> responseHandler(ApiOperation<?, O> operation) {
        Validate.paramNotNull(operation, "operation");
        boolean streamingOutput = operation.outputStreamMember() != null;
        return timeUnmarshalling(new HttpResponseHandler<O>() {
            @Override
            public O handle(SdkHttpFullResponse response, ExecutionAttributes executionAttributes) {
                try {
                    if (protocol instanceof HttpClientProtocol) {
                        // The request pipeline wraps a deserialization failure, so the protocol does not wrap it too.
                        return ((HttpClientProtocol) protocol).deserializeResponseUnwrapped(
                            operation, executionAttributes, operation.errorRegistry(), null, response);
                    }
                    return protocol.deserializeResponse(operation, executionAttributes, operation.errorRegistry(), null,
                                                        response);
                } finally {
                    if (!streamingOutput) {
                        // As the response handlers of the legacy protocol factories do: closing a body that validates
                        // the x-amz-crc32 checksum checks it, and a mismatch fails the call.
                        response.content().ifPresent(content -> FunctionalUtils.invokeSafely(content::close));
                    }
                }
            }

            @Override
            public boolean needsConnectionLeftOpen() {
                return streamingOutput;
            }
        });
    }

    /**
     * Returns the error response handler of an operation.
     *
     * @param operation the operation
     * @return a handler that returns the modeled exception of an error response, or the service's base exception when
     *     the error is not in the operation's error registry
     */
    public HttpResponseHandler<SdkServiceException> errorResponseHandler(ApiOperation<?, ?> operation) {
        Validate.paramNotNull(operation, "operation");
        if (protocol instanceof HttpClientProtocol) {
            HttpClientProtocol httpProtocol = (HttpClientProtocol) protocol;
            return timeUnmarshalling((response, executionAttributes) ->
                httpProtocol.createError(operation, executionAttributes, operation.errorRegistry(), null, response));
        }
        return timeUnmarshalling((response, executionAttributes) ->
            deserializeError(operation, executionAttributes, response));
    }

    /**
     * Reports the handler's duration as the attempt's {@link CoreMetric#UNMARSHALLING_DURATION}, as the legacy protocol
     * factories do for their response and error handlers.
     */
    private static <T> HttpResponseHandler<T> timeUnmarshalling(HttpResponseHandler<T> handler) {
        return MetricCollectingHttpResponseHandler.create(CoreMetric.UNMARSHALLING_DURATION, handler);
    }

    private SdkServiceException deserializeError(ApiOperation<?, ?> operation, ExecutionAttributes executionAttributes,
                                                 SdkHttpFullResponse response) {
        try {
            protocol.deserializeResponse(operation, executionAttributes, operation.errorRegistry(), null, response);
        } catch (SdkServiceException e) {
            return e;
        }
        throw SdkClientException.create("Protocol " + protocol.id() + " returned an output instead of an error for "
                                        + operation.schema().id() + " with status code " + response.statusCode());
    }

    @SuppressWarnings("unchecked")
    private <I extends SerializableStruct, O extends SerializableStruct> SdkHttpFullRequest serialize(
        ApiOperation<I, O> operation, I input) {
        // Only the two shape IDs are logged, never input values.
        REQUEST_LOG.debug(() -> "Using protocol " + protocol.id() + " for operation " + operation.schema().id());
        I filled = (I) IdempotencyTokens.fill(operation, input);
        URI endpoint = clientEndpointProvider.clientEndpoint();
        SdkHttpFullRequest request = protocol.serializeRequest(operation, filled, new ExecutionAttributes(), endpoint);
        return withStreamingBlobMediaType(operation, request);
    }

    /**
     * The client protocol leaves a streaming blob payload, and its {@code Content-Type}, to the streaming marshaller
     * that wraps this marshaller and binds the caller's request body. That marshaller uses the request body's content
     * type when the request has none; the member's {@code @mediaType}, when it has one, comes first.
     */
    private static SdkHttpFullRequest withStreamingBlobMediaType(ApiOperation<?, ?> operation, SdkHttpFullRequest request) {
        Schema streamMember = operation.inputStreamMember();
        if (streamMember == null || streamMember.type() != ShapeType.BLOB
            || StringUtils.isNotBlank(request.firstMatchingHeader(CONTENT_TYPE).orElse(null))) {
            return request;
        }
        MediaTypeTrait mediaType = streamMember.getTrait(TraitKey.MEDIA_TYPE_TRAIT);
        if (mediaType == null) {
            return request;
        }
        return request.toBuilder().putHeader(CONTENT_TYPE, mediaType.getValue()).build();
    }
}
