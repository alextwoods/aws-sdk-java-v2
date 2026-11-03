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

import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import software.amazon.awssdk.awscore.AwsResponse;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.RequestOverrideConfiguration;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.schema.ApiService;
import software.amazon.awssdk.schema.PreludeSchemas;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.SerializableStruct;
import software.amazon.awssdk.schema.ShapeBuilder;
import software.amazon.awssdk.schema.ShapeId;
import software.amazon.awssdk.schema.SimpleApiOperation;
import software.amazon.awssdk.schema.serde.ShapeDeserializer;
import software.amazon.awssdk.schema.serde.ShapeSerializer;
import software.amazon.awssdk.schema.serde.TypeRegistry;
import software.amazon.awssdk.schema.traits.ErrorTrait;
import software.amazon.awssdk.schema.traits.EventHeaderTrait;
import software.amazon.awssdk.schema.traits.EventPayloadTrait;
import software.amazon.awssdk.schema.traits.HttpErrorTrait;
import software.amazon.awssdk.schema.traits.StreamingTrait;

/**
 * An event stream model shaped like generated classes, for {@link ClientProtocolHandlersEventStreamTest}: an operation
 * {@code Chat} whose input and output hold the event stream union {@code ChatStream}, with one event class per member
 * (as the per-member event classes are generated), a modeled client error and a modeled throttling error with
 * {@code @httpError(429)}.
 */
final class EventStreamShapes {
    static final String NS = TestShapes.NS;

    static final Schema STARTED = Schema.structureBuilder(ShapeId.fromParts(NS, "Started"))
                                        .putMember("count", PreludeSchemas.INTEGER, EventHeaderTrait.INSTANCE)
                                        .putMember("at", PreludeSchemas.TIMESTAMP, EventHeaderTrait.INSTANCE)
                                        .putMember("data", PreludeSchemas.BLOB, EventHeaderTrait.INSTANCE)
                                        .putMember("text", PreludeSchemas.STRING)
                                        .builderSupplier(() -> new EventBuilder(EventStreamShapes.STARTED,
                                                                                StartedEvent::new))
                                        .build();

    static final Schema NOTE = Schema.structureBuilder(ShapeId.fromParts(NS, "Note"))
                                     .putMember("id", PreludeSchemas.STRING, EventHeaderTrait.INSTANCE)
                                     .putMember("data", PreludeSchemas.BLOB, EventPayloadTrait.INSTANCE)
                                     .builderSupplier(() -> new EventBuilder(EventStreamShapes.NOTE, NoteEvent::new))
                                     .build();

    static final Schema CHAT_ERROR = Schema.structureBuilder(ShapeId.fromParts(NS, "ChatError"), new ErrorTrait("client"))
                                           .putMember("message", PreludeSchemas.STRING)
                                           .putMember("reason", PreludeSchemas.STRING)
                                           .builderSupplier(() -> new ChatErrorBuilder(EventStreamShapes.CHAT_ERROR))
                                           .build();

    static final Schema THROTTLED = Schema.structureBuilder(ShapeId.fromParts(NS, "Throttled"), new ErrorTrait("server"),
                                                            new HttpErrorTrait(429))
                                          .putMember("message", PreludeSchemas.STRING)
                                          .putMember("reason", PreludeSchemas.STRING)
                                          .builderSupplier(() -> new ChatErrorBuilder(EventStreamShapes.THROTTLED))
                                          .build();

    static final Schema SERVER_FAULT = Schema.structureBuilder(ShapeId.fromParts(NS, "ServerFault"),
                                                               new ErrorTrait("server"))
                                             .putMember("message", PreludeSchemas.STRING)
                                             .putMember("reason", PreludeSchemas.STRING)
                                             .builderSupplier(() -> new ChatErrorBuilder(EventStreamShapes.SERVER_FAULT))
                                             .build();

    static final Schema CHAT_STREAM =
        Schema.unionBuilder(ShapeId.fromParts(NS, "ChatStream"), StreamingTrait.INSTANCE)
              .putMember("started", STARTED)
              .putMember("note", NOTE)
              .putMember("chatError", CHAT_ERROR, new ErrorTrait("client"))
              .putMember("throttled", THROTTLED, new ErrorTrait("server"))
              .putMember("serverFault", SERVER_FAULT, new ErrorTrait("server"))
              .build();

    static final Schema CHAT_REQUEST = Schema.structureBuilder(ShapeId.fromParts(NS, "ChatRequest"))
                                             .putMember("greeting", PreludeSchemas.STRING)
                                             .putMember("stream", CHAT_STREAM)
                                             .build();

    static final Schema LISTEN_REQUEST = Schema.structureBuilder(ShapeId.fromParts(NS, "ListenRequest"))
                                               .putMember("greeting", PreludeSchemas.STRING)
                                               .build();

    static final Schema CHAT_RESPONSE = Schema.structureBuilder(ShapeId.fromParts(NS, "ChatResponse"))
                                              .putMember("greeting", PreludeSchemas.STRING)
                                              .putMember("stream", CHAT_STREAM)
                                              .builderSupplier(ChatResponse.Builder::new)
                                              .shapeClass(ChatResponse.class)
                                              .build();

    static final Schema SEND_RESPONSE = Schema.structureBuilder(ShapeId.fromParts(NS, "SendResponse"))
                                              .putMember("greeting", PreludeSchemas.STRING)
                                              .builderSupplier(ChatResponse.Builder::new)
                                              .shapeClass(ChatResponse.class)
                                              .build();

    static final ApiService SERVICE = () -> Schema.createService(ShapeId.fromParts(NS, "ChatService"));

    /**
     * An operation with an input and an output event stream.
     */
    static final SimpleApiOperation<ChatRequest, ChatResponse> CHAT = operation("Chat", CHAT_REQUEST, CHAT_RESPONSE);

    /**
     * An operation with an output event stream only.
     */
    static final SimpleApiOperation<ChatRequest, ChatResponse> LISTEN = operation("Listen", LISTEN_REQUEST,
                                                                                  CHAT_RESPONSE);

    /**
     * An operation with an input event stream only.
     */
    static final SimpleApiOperation<ChatRequest, ChatResponse> SEND = operation("Send", CHAT_REQUEST, SEND_RESPONSE);

    private EventStreamShapes() {
    }

    private static SimpleApiOperation<ChatRequest, ChatResponse> operation(String name, Schema input, Schema output) {
        return SimpleApiOperation.<ChatRequest, ChatResponse>builder()
                                 .schema(Schema.createOperation(ShapeId.fromParts(NS, name)))
                                 .inputSchema(() -> input)
                                 .outputSchema(() -> output)
                                 .errorRegistry(TypeRegistry.empty())
                                 .service(SERVICE)
                                 .build();
    }

    /**
     * The base type of the union's events, like a generated union interface. Its member values are held in a map by
     * member name.
     */
    static class ChatEvent implements SerializableStruct {
        private final Schema schema;
        private final Map<String, Object> values;

        ChatEvent(Schema schema, Map<String, Object> values) {
            this.schema = schema;
            this.values = values;
        }

        Object get(String member) {
            return values.get(member);
        }

        @Override
        public Schema sdkSchema() {
            return schema;
        }

        @Override
        public void serializeMembers(ShapeSerializer serializer) {
            for (Schema member : schema.members()) {
                Object value = values.get(member.memberName());
                if (value == null) {
                    continue;
                }
                switch (member.type()) {
                    case STRING:
                        serializer.writeString(member, (String) value);
                        break;
                    case INTEGER:
                        serializer.writeInteger(member, (Integer) value);
                        break;
                    case TIMESTAMP:
                        serializer.writeTimestamp(member, (Instant) value);
                        break;
                    case BLOB:
                        serializer.writeBlob(member, ByteBuffer.wrap((byte[]) value));
                        break;
                    default:
                        throw new IllegalArgumentException(member.toString());
                }
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T getMemberValue(Schema member) {
            return (T) values.get(member.memberName());
        }

        @Override
        public String toString() {
            return getClass().getSimpleName() + values;
        }
    }

    static class StartedEvent extends ChatEvent {
        StartedEvent(Map<String, Object> values) {
            super(STARTED, values);
        }
    }

    /**
     * A subclass of a registered event class, which is not registered itself.
     */
    static final class SpecialStartedEvent extends StartedEvent {
        SpecialStartedEvent(Map<String, Object> values) {
            super(values);
        }
    }

    static final class NoteEvent extends ChatEvent {
        NoteEvent(Map<String, Object> values) {
            super(NOTE, values);
        }
    }

    /**
     * The unknown-event value, like a generated union's {@code UNKNOWN}.
     */
    static final ChatEvent UNKNOWN = new ChatEvent(STARTED, Collections.emptyMap()) {
        @Override
        public String toString() {
            return "UNKNOWN";
        }
    };

    static Map<String, Object> values(Object... namesAndValues) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            values.put((String) namesAndValues[i], namesAndValues[i + 1]);
        }
        return values;
    }

    static final class EventBuilder implements ShapeBuilder<ChatEvent> {
        private final Schema schema;
        private final Function<Map<String, Object>, ChatEvent> constructor;
        private final Map<String, Object> values = new LinkedHashMap<>();

        EventBuilder(Schema schema, Function<Map<String, Object>, ChatEvent> constructor) {
            this.schema = schema;
            this.constructor = constructor;
        }

        @Override
        public ChatEvent build() {
            return constructor.apply(new LinkedHashMap<>(values));
        }

        @Override
        public EventBuilder deserialize(ShapeDeserializer decoder) {
            decoder.readStruct(schema, this, (b, member, d) -> b.values.put(member.memberName(), read(member, d)));
            return this;
        }

        private static Object read(Schema member, ShapeDeserializer d) {
            switch (member.type()) {
                case STRING:
                    return d.readString(member);
                case INTEGER:
                    return d.readInteger(member);
                case TIMESTAMP:
                    return d.readTimestamp(member);
                case BLOB:
                    ByteBuffer buffer = d.readBlob(member);
                    byte[] bytes = new byte[buffer.remaining()];
                    buffer.duplicate().get(bytes);
                    return bytes;
                default:
                    return d.readDocument();
            }
        }

        @Override
        public Schema sdkSchema() {
            return schema;
        }
    }

    /**
     * The base exception of the service, like a generated {@code <Svc>Exception}.
     */
    static class ChatServiceException extends AwsServiceException {
        private static final long serialVersionUID = 1L;

        ChatServiceException(BuilderImpl builder) {
            super(builder);
        }

        public static Builder builder() {
            return new BuilderImpl();
        }

        @Override
        public Builder toBuilder() {
            return new BuilderImpl(this);
        }

        static class BuilderImpl extends AwsServiceException.BuilderImpl {
            BuilderImpl() {
            }

            BuilderImpl(ChatServiceException ex) {
                super(ex);
            }

            @Override
            public ChatServiceException build() {
                return new ChatServiceException(this);
            }
        }
    }

    /**
     * A modeled error with a {@code message} and a {@code reason} member, like a generated exception class.
     */
    static final class ChatError extends ChatServiceException implements SerializableStruct {
        private static final long serialVersionUID = 1L;

        private final transient Schema schema;
        private final String reason;

        private ChatError(ChatErrorBuilder builder) {
            super(builder);
            this.schema = builder.schema;
            this.reason = builder.reason;
        }

        String reason() {
            return reason;
        }

        @Override
        public ChatErrorBuilder toBuilder() {
            return new ChatErrorBuilder(this);
        }

        @Override
        public Schema sdkSchema() {
            return schema;
        }

        @Override
        public void serializeMembers(ShapeSerializer serializer) {
            if (reason != null) {
                serializer.writeString(schema.member("reason"), reason);
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T getMemberValue(Schema member) {
            return (T) reason;
        }
    }

    static final class ChatErrorBuilder extends ChatServiceException.BuilderImpl implements ShapeBuilder<ChatError> {
        private final Schema schema;
        private String reason;

        ChatErrorBuilder(Schema schema) {
            this.schema = schema;
        }

        private ChatErrorBuilder(ChatError error) {
            super(error);
            this.schema = error.schema;
            this.reason = error.reason;
        }

        @Override
        public ChatError build() {
            return new ChatError(this);
        }

        @Override
        public ChatErrorBuilder deserialize(ShapeDeserializer decoder) {
            decoder.readStruct(schema, this, (builder, member, d) -> {
                if ("message".equals(member.memberName())) {
                    builder.message(d.readString(member));
                } else {
                    builder.reason = d.readString(member);
                }
            });
            return this;
        }

        @Override
        public Schema sdkSchema() {
            return schema;
        }
    }

    /**
     * An operation input shaped like a generated request class, which does not hold its event stream.
     */
    static final class ChatRequest extends SdkRequest implements SerializableStruct {
        private final String greeting;

        ChatRequest(String greeting) {
            this.greeting = greeting;
        }

        @Override
        public Optional<? extends RequestOverrideConfiguration> overrideConfiguration() {
            return Optional.empty();
        }

        @Override
        public Builder toBuilder() {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<SdkField<?>> sdkFields() {
            return Collections.emptyList();
        }

        @Override
        public Schema sdkSchema() {
            return CHAT_REQUEST;
        }

        @Override
        public void serializeMembers(ShapeSerializer serializer) {
            if (greeting != null) {
                serializer.writeString(CHAT_REQUEST.member("greeting"), greeting);
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T getMemberValue(Schema member) {
            return (T) greeting;
        }
    }

    /**
     * An operation output shaped like a generated response class, which does not hold its event stream.
     */
    static final class ChatResponse extends AwsResponse implements SerializableStruct {
        private final String greeting;

        private ChatResponse(Builder builder) {
            super(builder);
            this.greeting = builder.greeting;
        }

        String greeting() {
            return greeting;
        }

        @Override
        public Builder toBuilder() {
            throw new UnsupportedOperationException("Outputs are built once");
        }

        @Override
        public List<SdkField<?>> sdkFields() {
            return Collections.emptyList();
        }

        @Override
        public Schema sdkSchema() {
            return CHAT_RESPONSE;
        }

        @Override
        public void serializeMembers(ShapeSerializer serializer) {
            if (greeting != null) {
                serializer.writeString(CHAT_RESPONSE.member("greeting"), greeting);
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T getMemberValue(Schema member) {
            return (T) greeting;
        }

        static final class Builder extends AwsResponse.BuilderImpl implements ShapeBuilder<ChatResponse> {
            private String greeting;

            @Override
            public ChatResponse build() {
                return new ChatResponse(this);
            }

            @Override
            public Builder deserialize(ShapeDeserializer decoder) {
                decoder.readStruct(CHAT_RESPONSE, this, (builder, member, d) -> builder.greeting = d.readString(member));
                return this;
            }

            @Override
            public Schema sdkSchema() {
                return CHAT_RESPONSE;
            }
        }
    }
}
