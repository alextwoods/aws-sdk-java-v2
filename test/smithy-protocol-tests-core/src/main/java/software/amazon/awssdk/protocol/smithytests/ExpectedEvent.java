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

package software.amazon.awssdk.protocol.smithytests;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.utils.ToString;
import software.amazon.awssdk.utils.Validate;

/**
 * The expected form of one event of an event stream test case: the case event's {@code headers} (with their types),
 * {@code forbidHeaders}, {@code requireHeaders}, {@code body} and {@code bodyMediaType}. {@link EventStreamAsserts}
 * compares a {@link software.amazon.awssdk.eventstream.Message} with it.
 */
public final class ExpectedEvent {
    private final Map<String, HeaderValue> headers;
    private final List<String> forbidHeaders;
    private final List<String> requireHeaders;
    private final String body;
    private final String bodyMediaType;

    private ExpectedEvent(Builder builder) {
        this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(builder.headers));
        this.forbidHeaders = Collections.unmodifiableList(new ArrayList<>(builder.forbidHeaders));
        this.requireHeaders = Collections.unmodifiableList(new ArrayList<>(builder.requireHeaders));
        this.body = builder.body;
        this.bodyMediaType = builder.bodyMediaType;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * The headers the event must have, each with this type and value.
     */
    public Map<String, HeaderValue> headers() {
        return headers;
    }

    /**
     * Header names the event must not have.
     */
    public List<String> forbidHeaders() {
        return forbidHeaders;
    }

    /**
     * Header names the event must have, with any type and value.
     */
    public List<String> requireHeaders() {
        return requireHeaders;
    }

    /**
     * The expected payload, compared by {@link #bodyMediaType()}; empty when the case makes no assertion on the payload.
     */
    public Optional<String> body() {
        return Optional.ofNullable(body);
    }

    /**
     * The media type of {@link #body()}, or null.
     */
    public String bodyMediaType() {
        return bodyMediaType;
    }

    @Override
    public String toString() {
        return ToString.builder("ExpectedEvent")
                       .add("headers", headers)
                       .add("forbidHeaders", forbidHeaders)
                       .add("requireHeaders", requireHeaders)
                       .add("body", body)
                       .add("bodyMediaType", bodyMediaType)
                       .build();
    }

    public static final class Builder {
        private final Map<String, HeaderValue> headers = new LinkedHashMap<>();
        private final List<String> forbidHeaders = new ArrayList<>();
        private final List<String> requireHeaders = new ArrayList<>();
        private String body;
        private String bodyMediaType;

        private Builder() {
        }

        public Builder header(String name, HeaderValue value) {
            headers.put(Validate.paramNotNull(name, "name"), Validate.paramNotNull(value, "value"));
            return this;
        }

        public Builder forbidHeaders(List<String> names) {
            forbidHeaders.addAll(Validate.paramNotNull(names, "names"));
            return this;
        }

        public Builder requireHeaders(List<String> names) {
            requireHeaders.addAll(Validate.paramNotNull(names, "names"));
            return this;
        }

        /**
         * @param body      the case event {@code body}
         * @param mediaType the case event {@code bodyMediaType}, or null
         */
        public Builder body(String body, String mediaType) {
            this.body = Validate.paramNotNull(body, "body");
            this.bodyMediaType = mediaType;
            return this;
        }

        public ExpectedEvent build() {
            return new ExpectedEvent(this);
        }
    }
}
