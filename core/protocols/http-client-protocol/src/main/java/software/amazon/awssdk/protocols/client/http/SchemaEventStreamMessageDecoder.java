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

import static java.util.Collections.singletonList;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.awscore.eventstream.EventStreamMessageDecoder;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.http.HttpResponseHandler;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.protocols.client.http.eventstream.AwsEventDecoderFactory;
import software.amazon.awssdk.protocols.client.http.eventstream.AwsEventFrame;
import software.amazon.awssdk.schema.ApiOperation;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.SerializableStruct;
import software.amazon.awssdk.schema.ShapeBuilder;
import software.amazon.awssdk.schema.ShapeId;
import software.amazon.awssdk.schema.TraitKey;
import software.amazon.awssdk.schema.serde.ShapeDeserializer;
import software.amazon.awssdk.schema.serde.event.EventDecoder;
import software.amazon.awssdk.schema.traits.AwsJson1_0Trait;
import software.amazon.awssdk.schema.traits.AwsJson1_1Trait;
import software.amazon.awssdk.schema.traits.ErrorTrait;
import software.amazon.awssdk.schema.traits.HttpErrorTrait;
import software.amazon.awssdk.schema.traits.Rpcv2CborTrait;
import software.amazon.awssdk.utils.Logger;
import software.amazon.awssdk.utils.StringUtils;

/**
 * Decodes the messages of an operation's output event stream with the client protocol's event decoders, for
 * {@link software.amazon.awssdk.awscore.eventstream.EventStreamAsyncResponseTransformer}. It receives each message with
 * its typed headers.
 *
 * <ul>
 *     <li>The {@code initial-response} message is read into the operation's output builder, which is built with the
 *     protocol's {@link HttpClientProtocol#buildOutput}: the response metadata and {@code sdkHttpResponse} are those of
 *     the message as an HTTP response (status 200, the message headers, and the request IDs of the HTTP response that
 *     carries the stream), as earlier SDK clients attach them.</li>
 *     <li>An event is built with the union member's event builder from the {@link EventStreamBindings}; an event whose
 *     {@code :event-type} is not a member of the union is the bindings' unknown event.</li>
 *     <li>An {@code exception} message whose {@code :exception-type} is an error member of the union is the modeled
 *     exception; any other {@code exception} message, and every {@code error} message, is the service's base
 *     exception. The exception's fields follow earlier SDK clients' JSON error unmarshalling: the error code is the
 *     {@code :error-code} or {@code :exception-type} header; the error message is the {@code :error-message} header,
 *     else the payload's {@code message}, {@code Message} or {@code errorMessage} member, else the modeled message;
 *     the exception message is that message, else {@code Service returned error code <code>}; the status code is the
 *     modeled {@code @httpError} code, else 400 or 500 by the {@code @error} trait for the awsJson and rpcv2Cbor
 *     protocols, else 500; the request IDs come from the HTTP response that carries the stream.</li>
 * </ul>
 *
 * <p>Instances are created per call and are not shared between calls.
 *
 * @param <O> the operation output type
 * @param <E> the base type of the events
 */
@SdkInternalApi
final class SchemaEventStreamMessageDecoder<O extends SerializableStruct, E> implements EventStreamMessageDecoder<O, E> {
    private static final Logger log = Logger.loggerFor(SchemaEventStreamMessageDecoder.class);

    private static final String MESSAGE_TYPE = ":message-type";
    private static final String EXCEPTION_TYPE = ":exception-type";
    private static final String ERROR_CODE = ":error-code";
    private static final String ERROR_MESSAGE = ":error-message";
    private static final int DEFAULT_ERROR_STATUS = 500;
    private static final int CLIENT_ERROR_STATUS = 400;
    // The eventstream library's HeaderType is package-private, so a string header is recognized by its class.
    private static final Class<?> STRING_HEADER_CLASS = HeaderValue.fromString("s").getClass();

    private final HttpClientProtocol protocol;
    private final ApiOperation<?, O> operation;
    private final EventStreamBindings<E> bindings;
    private final AwsEventDecoderFactory decoderFactory;
    private final EventDecoder<AwsEventFrame> eventDecoder;
    private final Schema eventStream;
    private final boolean defaultsStatusCodeByFault;

    SchemaEventStreamMessageDecoder(HttpClientProtocol protocol, ApiOperation<?, O> operation,
                                    EventStreamBindings<E> bindings) {
        this.protocol = protocol;
        this.operation = operation;
        this.bindings = bindings;
        AwsEventDecoderFactory factory = protocol.outputEventDecoderFactory(operation)
                                                 .withEventBuilders(name -> eventBuilder(bindings, name));
        E unknownEvent = bindings.unknownEvent();
        if (unknownEvent != null) {
            factory = factory.withUnknownEvent(() -> unknownEvent);
        }
        this.decoderFactory = factory;
        this.eventDecoder = factory.newEventDecoder();
        this.eventStream = operation.outputStreamMember().memberTarget();
        ShapeId protocolId = protocol.id();
        // As the generated clients, which give modeled errors without an HTTP status code 400 or 500 for AWS JSON and
        // rpcv2Cbor only.
        this.defaultsStatusCodeByFault = AwsJson1_0Trait.ID.equals(protocolId) || AwsJson1_1Trait.ID.equals(protocolId)
                                         || Rpcv2CborTrait.ID.equals(protocolId);
    }

    @Override
    @SuppressWarnings("unchecked")
    public O decodeInitialResponse(Message message, Context context) {
        SdkHttpFullResponse response = adaptMessageToResponse(message, context, true);
        EventDecoder<AwsEventFrame> decoder =
            decoderFactory.withInitialEventBuilder(() -> new OutputBuilder<>(protocol, operation.outputBuilder(),
                                                                             response))
                          .newEventDecoder();
        return (O) decoder.decodeInitialEvent(new AwsEventFrame(message));
    }

    @Override
    @SuppressWarnings("unchecked")
    public E decodeEvent(Message message, Context context) {
        return (E) eventDecoder.decode(new AwsEventFrame(message));
    }

    @Override
    public Throwable decodeError(Message message, Context context) {
        Map<String, HeaderValue> headers = message.getHeaders();
        SdkHttpFullResponse response = adaptMessageToResponse(message, context, false);
        String errorCode = stringHeader(headers, ERROR_CODE);
        if (errorCode == null) {
            errorCode = stringHeader(headers, EXCEPTION_TYPE);
        }
        Schema errorMember = "exception".equals(stringHeader(headers, MESSAGE_TYPE))
                             ? errorMember(stringHeader(headers, EXCEPTION_TYPE))
                             : null;
        AwsServiceException.Builder exception = errorMember != null
                                                ? decodeModeledException(message).toBuilder()
                                                : bindings.baseException().get();

        String errorMessage = stringHeader(headers, ERROR_MESSAGE);
        if (errorMessage == null) {
            errorMessage = payloadMessage(message.getPayload());
        }
        if (errorMessage == null) {
            errorMessage = exception.message();
        }
        exception.awsErrorDetails(AwsErrorDetails.builder()
                                                 .errorCode(errorCode)
                                                 .errorMessage(errorMessage)
                                                 .serviceName(context.executionAttributes()
                                                                     .getAttribute(SdkExecutionAttribute.SERVICE_NAME))
                                                 .sdkHttpResponse(response)
                                                 .rawResponse(SdkBytes.fromByteArray(message.getPayload()))
                                                 .build())
                 .message(exceptionMessage(errorMessage, errorCode, response.statusCode()))
                 .statusCode(errorMember != null ? modeledStatusCode(errorMember.memberTarget()) : DEFAULT_ERROR_STATUS)
                 .requestId(response.firstMatchingHeader(HttpResponseHandler.X_AMZN_REQUEST_ID_HEADERS).orElse(null))
                 .extendedRequestId(response.firstMatchingHeader(HttpResponseHandler.X_AMZ_ID_2_HEADER).orElse(null));
        return exception.build();
    }

    private Schema errorMember(String exceptionType) {
        if (exceptionType == null) {
            return null;
        }
        Schema member = eventStream.member(exceptionType);
        return member != null && member.hasTrait(TraitKey.ERROR_TRAIT) ? member : null;
    }

    /**
     * The protocol's event decoder throws the modeled exception of an {@code exception} message whose
     * {@code :exception-type} is an error member of the union.
     */
    private AwsServiceException decodeModeledException(Message message) {
        Object decoded;
        try {
            decoded = eventDecoder.decode(new AwsEventFrame(message));
        } catch (AwsServiceException e) {
            return e;
        }
        throw new IllegalStateException("The event decoder returned " + decoded + " for an exception message");
    }

    /**
     * Reads the message from the payload as earlier SDK clients read it from a JSON error body. As they do, a payload
     * that cannot be read gives no message.
     */
    private String payloadMessage(byte[] payload) {
        if (payload.length == 0) {
            return null;
        }
        try (ShapeDeserializer deserializer = protocol.payloadCodec().createDeserializer(ByteBuffer.wrap(payload))) {
            return ErrorTypeUtils.readMessage(deserializer.readDocument());
        } catch (RuntimeException e) {
            log.debug(() -> "Unable to read the message of an event stream error payload", e);
            return null;
        }
    }

    private int modeledStatusCode(Schema error) {
        HttpErrorTrait httpError = error.getTrait(TraitKey.HTTP_ERROR_TRAIT);
        if (httpError != null) {
            return httpError.getCode();
        }
        ErrorTrait errorTrait = error.getTrait(TraitKey.ERROR_TRAIT);
        if (defaultsStatusCodeByFault && errorTrait != null) {
            return errorTrait.isServerError() ? DEFAULT_ERROR_STATUS : CLIENT_ERROR_STATUS;
        }
        return DEFAULT_ERROR_STATUS;
    }

    private static String exceptionMessage(String errorMessage, String errorCode, int statusCode) {
        if (StringUtils.isNotBlank(errorMessage)) {
            return errorMessage;
        }
        if (StringUtils.isNotBlank(errorCode)) {
            return "Service returned error code " + errorCode;
        }
        return "Service returned HTTP status code " + statusCode;
    }

    private static ShapeBuilder<?> eventBuilder(EventStreamBindings<?> bindings, String memberName) {
        Supplier<?> supplier = bindings.eventBuilder(memberName);
        if (supplier == null) {
            return null;
        }
        Object builder = supplier.get();
        if (!(builder instanceof ShapeBuilder)) {
            throw new IllegalStateException("The event builder of union member " + memberName + " is not a ShapeBuilder: "
                                            + builder.getClass().getName());
        }
        return (ShapeBuilder<?>) builder;
    }

    private static String stringHeader(Map<String, HeaderValue> headers, String name) {
        HeaderValue value = headers.get(name);
        return value == null ? null : value.getString();
    }

    /**
     * The message as an HTTP response, as {@code EventStreamAsyncResponseTransformer} adapts it for the response
     * handlers of earlier SDK clients: the message headers (a typed header as its string form) and the request IDs of
     * the HTTP response that carries the stream, the payload as the content, and status 200 for an event.
     */
    private static SdkHttpFullResponse adaptMessageToResponse(Message message, Context context, boolean isEvent) {
        Map<String, List<String>> headers = new HashMap<>();
        message.getHeaders().forEach((name, value) -> headers.put(name, singletonList(headerString(value))));
        if (context.requestId() != null) {
            headers.put(HttpResponseHandler.X_AMZN_REQUEST_ID_HEADER, singletonList(context.requestId()));
        }
        if (context.extendedRequestId() != null) {
            headers.put(HttpResponseHandler.X_AMZ_ID_2_HEADER, singletonList(context.extendedRequestId()));
        }
        SdkHttpFullResponse.Builder response =
            SdkHttpFullResponse.builder()
                               .content(AbortableInputStream.create(new ByteArrayInputStream(message.getPayload())))
                               .headers(headers);
        if (isEvent) {
            response.statusCode(200);
        }
        return response.build();
    }

    private static String headerString(HeaderValue value) {
        // toString() quotes a string value; other values are their decimal, base64 or ISO-8601 form.
        return value.getClass() == STRING_HEADER_CLASS ? value.getString() : value.toString();
    }

    /**
     * Builds the operation output with the protocol's {@link HttpClientProtocol#buildOutput}, as for a response without
     * an event stream.
     */
    private static final class OutputBuilder<O extends SerializableStruct> implements ShapeBuilder<O> {
        private final HttpClientProtocol protocol;
        private final ShapeBuilder<O> delegate;
        private final SdkHttpFullResponse response;

        private OutputBuilder(HttpClientProtocol protocol, ShapeBuilder<O> delegate, SdkHttpFullResponse response) {
            this.protocol = protocol;
            this.delegate = delegate;
            this.response = response;
        }

        @Override
        public O build() {
            delegate.errorCorrection();
            return protocol.buildOutput(delegate, response);
        }

        @Override
        public OutputBuilder<O> deserialize(ShapeDeserializer decoder) {
            delegate.deserialize(decoder);
            return this;
        }

        @Override
        public void setMemberValue(Schema member, Object value) {
            delegate.setMemberValue(member, value);
        }

        @Override
        public Schema sdkSchema() {
            return delegate.sdkSchema();
        }
    }
}
