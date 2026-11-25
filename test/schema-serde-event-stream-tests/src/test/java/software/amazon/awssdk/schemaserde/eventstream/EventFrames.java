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

package software.amazon.awssdk.schemaserde.eventstream;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.eventstream.MessageDecoder;

/**
 * Builds and reads event-stream messages for the parity tests.
 */
final class EventFrames {
    static final String CHUNK_SIGNATURE = ":chunk-signature";
    // The eventstream library's HeaderType is package-private, so a string header is recognized by its class.
    private static final Class<?> STRING_HEADER_CLASS = HeaderValue.fromString("s").getClass();

    private EventFrames() {
    }

    static MessageBuilder event(String eventType) {
        return new MessageBuilder().header(":message-type", "event").header(":event-type", eventType);
    }

    static MessageBuilder exception(String exceptionType) {
        return new MessageBuilder().header(":message-type", "exception").header(":exception-type", exceptionType);
    }

    static MessageBuilder error(String errorCode, String errorMessage) {
        return new MessageBuilder().header(":message-type", "error")
                                   .header(":error-code", errorCode)
                                   .header(":error-message", errorMessage);
    }

    /**
     * The messages of a request or response body.
     */
    static List<Message> decode(byte[] body) {
        MessageDecoder decoder = new MessageDecoder();
        decoder.feed(body);
        return decoder.getDecodedMessages();
    }

    /**
     * The event messages of a SigV4-signed request body: the payload of each signed envelope, without the final empty
     * envelope. A body without envelopes is returned as it is.
     */
    static List<Message> unwrapSigned(byte[] body) {
        List<Message> inner = new ArrayList<>();
        for (Message message : decode(body)) {
            if (!message.getHeaders().containsKey(CHUNK_SIGNATURE)) {
                inner.add(message);
            } else if (message.getPayload().length > 0) {
                inner.add(Message.decode(ByteBuffer.wrap(message.getPayload())));
            }
        }
        return inner;
    }

    /**
     * A readable form of a message for assertion messages: each header as {@code type:value}, and the payload as
     * UTF-8 text, or as {@code base64:...} when it is not valid UTF-8 (CBOR), so that no payload byte is lost.
     */
    static String describe(Message message) {
        Map<String, String> headers = new TreeMap<>();
        message.getHeaders().forEach((name, value) -> headers.put(name, headerType(value) + ":" + headerValue(value)));
        return headers + " " + payloadText(message.getPayload());
    }

    private static String payloadText(byte[] payload) {
        String text = new String(payload, StandardCharsets.UTF_8);
        if (Arrays.equals(text.getBytes(StandardCharsets.UTF_8), payload)) {
            return text;
        }
        return "base64:" + Base64.getEncoder().encodeToString(payload);
    }

    static List<String> describe(List<Message> messages) {
        List<String> described = new ArrayList<>();
        messages.forEach(m -> described.add(describe(m)));
        return described;
    }

    /**
     * The header's value type: {@code StringValue}, {@code IntegerValue}, {@code TimestampValue}, ...
     */
    static String headerType(HeaderValue value) {
        return value.getClass().getSimpleName();
    }

    static boolean isString(HeaderValue value) {
        return value.getClass() == STRING_HEADER_CLASS;
    }

    private static String headerValue(HeaderValue value) {
        if (isString(value)) {
            return value.getString();
        }
        if ("ByteArrayValue".equals(headerType(value))) {
            return Base64.getEncoder().encodeToString(value.getByteArray());
        }
        return value.toString();
    }

    static final class MessageBuilder {
        private final Map<String, HeaderValue> headers = new LinkedHashMap<>();
        private byte[] payload = new byte[0];

        MessageBuilder header(String name, String value) {
            headers.put(name, HeaderValue.fromString(value));
            return this;
        }

        MessageBuilder header(String name, HeaderValue value) {
            headers.put(name, value);
            return this;
        }

        MessageBuilder payload(String contentType, byte[] payload) {
            headers.put(":content-type", HeaderValue.fromString(contentType));
            this.payload = payload.clone();
            return this;
        }

        Message message() {
            return new Message(headers, payload);
        }

        ByteBuffer frame() {
            return message().toByteBuffer();
        }
    }
}
