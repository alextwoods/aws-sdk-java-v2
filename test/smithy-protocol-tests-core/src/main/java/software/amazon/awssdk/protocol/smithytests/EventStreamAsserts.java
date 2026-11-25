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

import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.utils.Validate;

/**
 * Assertions emitted by the protocol test generator for the request events of an {@code @eventStreamTests} case. Each
 * compares an event message the client sent (see {@link EventStreamFrames#events}) with the {@link ExpectedEvent} built
 * from the case event:
 *
 * <ul>
 *     <li>{@code headers}: each header is present with the same type and an equal value. Other headers may be present,
 *     as the Smithy event stream test spec allows.</li>
 *     <li>{@code forbidHeaders} are absent, {@code requireHeaders} are present.</li>
 *     <li>{@code body}: the payload matches through {@link BodyComparators} for {@code bodyMediaType}, byte for byte when
 *     there is no media type. Without a {@code body}, no assertion is made on the payload.</li>
 * </ul>
 *
 * Decoded headers are compared rather than whole frame bytes: the event stream format does not order headers, and the
 * Smithy spec says the case {@code bytes} should not be used to check serialized events. Every method throws
 * {@link AssertionError} with the expected and actual values on failure.
 */
public final class EventStreamAsserts {
    /** Header value types by their class: the eventstream library's {@code HeaderType} is not public. */
    private static final Map<Class<?>, String> TYPE_NAMES = typeNames();

    private EventStreamAsserts() {
    }

    private static Map<Class<?>, String> typeNames() {
        Map<Class<?>, String> names = new HashMap<>();
        names.put(HeaderValue.fromBoolean(true).getClass(), "boolean");
        names.put(HeaderValue.fromByte((byte) 0).getClass(), "byte");
        names.put(HeaderValue.fromShort((short) 0).getClass(), "short");
        names.put(HeaderValue.fromInteger(0).getClass(), "integer");
        names.put(HeaderValue.fromLong(0L).getClass(), "long");
        names.put(HeaderValue.fromByteArray(new byte[0]).getClass(), "blob");
        names.put(HeaderValue.fromString("").getClass(), "string");
        names.put(HeaderValue.fromTimestamp(Instant.EPOCH).getClass(), "timestamp");
        names.put(HeaderValue.fromUuid(new UUID(0, 0)).getClass(), "uuid");
        return names;
    }

    /**
     * {@code actual} holds as many events as {@code expected}, and each matches the expected event at its position
     * ({@link #eventMatches}).
     */
    public static void eventsMatch(List<Message> actual, List<ExpectedEvent> expected) {
        Validate.paramNotNull(actual, "actual");
        Validate.paramNotNull(expected, "expected");
        if (actual.size() != expected.size()) {
            throw new AssertionError("Expected " + expected.size() + " events but the client sent " + actual.size() + ": "
                                     + actual);
        }
        for (int i = 0; i < expected.size(); i++) {
            try {
                eventMatches(actual.get(i), expected.get(i));
            } catch (AssertionError e) {
                throw new AssertionError("Event " + i + ": " + e.getMessage(), e);
            }
        }
    }

    /**
     * {@code actual} matches {@code expected}: the listed headers with their types and values, the forbidden and required
     * header names, and the payload when the case has a body.
     */
    public static void eventMatches(Message actual, ExpectedEvent expected) {
        Validate.paramNotNull(actual, "actual");
        Validate.paramNotNull(expected, "expected");
        Map<String, HeaderValue> headers = actual.getHeaders();
        List<String> mismatches = new ArrayList<>();
        expected.headers().forEach((name, value) -> {
            HeaderValue actualValue = headers.get(name);
            if (actualValue == null) {
                mismatches.add(name + ": expected " + describe(value) + " but the header is absent");
            } else if (actualValue.getClass() != value.getClass() || !actualValue.equals(value)) {
                mismatches.add(name + ": expected " + describe(value) + " but was " + describe(actualValue));
            }
        });
        for (String name : expected.forbidHeaders()) {
            if (headers.containsKey(name)) {
                mismatches.add(name + ": expected the header to be absent but was " + describe(headers.get(name)));
            }
        }
        for (String name : expected.requireHeaders()) {
            if (!headers.containsKey(name)) {
                mismatches.add(name + ": expected the header to be present");
            }
        }
        if (!mismatches.isEmpty()) {
            throw new AssertionError("Event header mismatch:\n  " + String.join("\n  ", mismatches) + "\nActual headers: "
                                     + describe(headers));
        }
        expected.body().ifPresent(body -> BodyComparators.assertBodyEquals(body, expected.bodyMediaType(),
                                                                           actual.getPayload()));
    }

    private static String describe(Map<String, HeaderValue> headers) {
        StringBuilder text = new StringBuilder("{");
        headers.forEach((name, value) -> {
            if (text.length() > 1) {
                text.append(", ");
            }
            text.append(name).append('=').append(describe(value));
        });
        return text.append('}').toString();
    }

    private static String describe(HeaderValue value) {
        String type = TYPE_NAMES.getOrDefault(value.getClass(), value.getClass().getSimpleName());
        return type + " " + valueText(type, value);
    }

    private static String valueText(String type, HeaderValue value) {
        if ("blob".equals(type)) {
            ByteBuffer bytes = value.getByteBuffer();
            StringBuilder hex = new StringBuilder("0x");
            while (bytes.hasRemaining()) {
                hex.append(String.format("%02x", bytes.get()));
            }
            return hex.toString();
        }
        if ("string".equals(type)) {
            return "\"" + value.getString() + "\"";
        }
        return value.toString();
    }
}
