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

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import software.amazon.awssdk.annotations.SdkProtectedApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.utils.ToString;
import software.amazon.awssdk.utils.Validate;

/**
 * The generated classes of one event stream union, which {@link ClientProtocolHandlers} needs to encode and decode its
 * events: the event class and builder of each union member, the value delivered for an unknown event, and the builder
 * of the service's base exception.
 *
 * <p>A generated client creates the bindings of a union with {@link #builder()}, for example:
 * <pre>{@code
 * EventStreamBindings.<ThingEvents>builder()
 *                    .event("Started", StartedEvent.class, ThingEvents::startedBuilder)
 *                    .unknownEvent(ThingEvents.UNKNOWN)
 *                    .baseException(ExampleException::builder)
 *                    .build();
 * }</pre>
 *
 * <p>Instances are immutable and safe to use from multiple threads.
 *
 * @param <E> the base type of the union's events
 */
@SdkProtectedApi
@ThreadSafe
public final class EventStreamBindings<E> {
    private final Map<Class<?>, String> memberNames;
    private final Map<String, Supplier<?>> eventBuilders;
    private final List<String> eventClassNames;
    private final E unknownEvent;
    private final Supplier<? extends AwsServiceException.Builder> baseException;

    private EventStreamBindings(Builder<E> builder) {
        this.memberNames = Collections.unmodifiableMap(new HashMap<>(builder.memberNames));
        this.eventBuilders = Collections.unmodifiableMap(new HashMap<>(builder.eventBuilders));
        List<String> names = new ArrayList<>(builder.memberNames.size());
        builder.memberNames.keySet().forEach(c -> names.add(c.getSimpleName()));
        this.eventClassNames = Collections.unmodifiableList(names);
        this.unknownEvent = builder.unknownEvent;
        this.baseException = builder.baseException;
    }

    /**
     * Creates a builder.
     *
     * @param <E> the base type of the union's events
     * @return a new builder
     */
    public static <E> Builder<E> builder() {
        return new Builder<>();
    }

    /**
     * Returns the union member name of an event, looked up by the event's exact class: a subclass of a registered event
     * class is not registered.
     */
    String memberName(Class<?> eventClass) {
        return memberNames.get(eventClass);
    }

    /**
     * Returns the event builder supplier of a union member, or null if the member is not registered.
     */
    Supplier<?> eventBuilder(String memberName) {
        return eventBuilders.get(memberName);
    }

    /**
     * Returns the simple names of the registered event classes, in registration order.
     */
    List<String> eventClassNames() {
        return eventClassNames;
    }

    /**
     * Returns the value delivered for an event whose type is not a member of the union, or null if none is set.
     */
    E unknownEvent() {
        return unknownEvent;
    }

    /**
     * Returns the supplier of builders of the service's base exception.
     */
    Supplier<? extends AwsServiceException.Builder> baseException() {
        return baseException;
    }

    @Override
    public String toString() {
        return ToString.builder("EventStreamBindings")
                       .add("events", eventClassNames)
                       .build();
    }

    /**
     * Builds {@link EventStreamBindings}. A builder is not safe for concurrent use.
     *
     * @param <E> the base type of the union's events
     */
    public static final class Builder<E> {
        private final Map<Class<?>, String> memberNames = new LinkedHashMap<>();
        private final Map<String, Supplier<?>> eventBuilders = new HashMap<>();
        private E unknownEvent;
        private Supplier<? extends AwsServiceException.Builder> baseException = AwsServiceException::builder;

        private Builder() {
        }

        /**
         * Registers the event class of a union member.
         *
         * @param memberName the union member name, the {@code :event-type} of its events
         * @param eventClass the class of the member's events, for example the generated per-member event class
         * @param eventBuilder supplies a builder of the member's events, which must also be a
         *     {@link software.amazon.awssdk.schema.ShapeBuilder}
         * @return this builder
         * @throws NullPointerException if an argument is null
         */
        public Builder<E> event(String memberName, Class<? extends E> eventClass, Supplier<?> eventBuilder) {
            Validate.paramNotNull(memberName, "memberName");
            memberNames.put(Validate.paramNotNull(eventClass, "eventClass"), memberName);
            eventBuilders.put(memberName, Validate.paramNotNull(eventBuilder, "eventBuilder"));
            return this;
        }

        /**
         * Sets the value delivered for an event whose {@code :event-type} is not a member of the union, normally the
         * union's {@code UNKNOWN} value. Without it, such an event fails the stream.
         *
         * @param unknownEvent the unknown-event value
         * @return this builder
         */
        public Builder<E> unknownEvent(E unknownEvent) {
            this.unknownEvent = unknownEvent;
            return this;
        }

        /**
         * Sets the supplier of builders of the service's base exception, used for an {@code error} message and for an
         * {@code exception} message whose {@code :exception-type} is not an error member of the union. Defaults to
         * {@code AwsServiceException::builder}.
         *
         * @param baseException the supplier, for example {@code ExampleException::builder}
         * @return this builder
         * @throws NullPointerException if {@code baseException} is null
         */
        public Builder<E> baseException(Supplier<? extends AwsServiceException.Builder> baseException) {
            this.baseException = Validate.paramNotNull(baseException, "baseException");
            return this;
        }

        /**
         * Builds the bindings.
         *
         * @return the bindings
         */
        public EventStreamBindings<E> build() {
            return new EventStreamBindings<>(this);
        }
    }
}
