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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.eventstream.Message;

class EventStreamFramesTest {
    /** The {@code bytes} of the Smithy {@code BooleanHeaderInput} case. */
    private static final String BOOLEAN_HEADER_FRAME =
        "AAAASwAAADv7Cl8VDTptZXNzYWdlLXR5cGUHAAVldmVudAs6ZXZlbnQtdHlwZQcAB2hlYWRlcnMNYm9vbGVhbkhlYWRlcgC4J9Ws";

    @Test
    void decode_readsEveryFrameInOrder() {
        Message first = event("first", "{\"a\":1}");
        Message second = event("second", "");

        List<Message> messages = EventStreamFrames.decode(concat(bytes(first), bytes(second)));

        assertThat(messages).containsExactly(first, second);
    }

    @Test
    void decode_ofASmithyCaseFrame_keepsTheHeaderTypes() {
        List<Message> messages = EventStreamFrames.decode(EventStreamFrames.fromBase64(BOOLEAN_HEADER_FRAME));

        assertThat(messages).hasSize(1);
        assertThat(messages.get(0).getHeaders()).containsEntry(":message-type", HeaderValue.fromString("event"))
                                                .containsEntry(":event-type", HeaderValue.fromString("headers"))
                                                .containsEntry("booleanHeader", HeaderValue.fromBoolean(true));
        assertThat(messages.get(0).getPayload()).isEmpty();
    }

    @Test
    void decode_ofAnEmptyBody_isEmpty() {
        assertThat(EventStreamFrames.decode(new byte[0])).isEmpty();
    }

    @Test
    void decode_ofATruncatedBody_fails() {
        byte[] frame = bytes(event("first", "{}"));

        assertThatThrownBy(() -> EventStreamFrames.decode(Arrays.copyOf(frame, frame.length - 1)))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("total length " + frame.length);
        assertThatThrownBy(() -> EventStreamFrames.decode(concat(frame, new byte[] {0, 0})))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("2 bytes that are not a whole frame");
    }

    @Test
    void decode_ofAFrameWithABadChecksum_fails() {
        byte[] frame = bytes(event("first", "{}"));
        frame[frame.length - 1] ^= 0x01;

        assertThatThrownBy(() -> EventStreamFrames.decode(frame))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("malformed");
    }

    @Test
    void events_unwrapsSignedEnvelopes_andDropsTheEmptySignedEnd() {
        Message first = event("first", "{\"a\":1}");
        Message second = event("second", "{\"b\":2}");

        byte[] body = concat(bytes(signed(bytes(first))), bytes(signed(bytes(second))), bytes(signed(new byte[0])));

        assertThat(EventStreamFrames.events(body)).containsExactly(first, second);
    }

    @Test
    void events_keepsUnsignedMessages() {
        Message first = event("first", "{}");

        assertThat(EventStreamFrames.events(bytes(first))).containsExactly(first);
    }

    @Test
    void events_withAnEnvelopeHoldingTwoMessages_fails() {
        byte[] body = bytes(signed(concat(bytes(event("a", "")), bytes(event("b", "")))));

        assertThatThrownBy(() -> EventStreamFrames.events(body))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("holds 2 messages");
    }

    @Test
    void fromBase64_concatenatesTheFrames() {
        byte[] frame = Base64.getDecoder().decode(BOOLEAN_HEADER_FRAME);

        assertThat(EventStreamFrames.fromBase64(BOOLEAN_HEADER_FRAME, BOOLEAN_HEADER_FRAME)).isEqualTo(concat(frame, frame));
        assertThat(EventStreamFrames.fromBase64()).isEmpty();
    }

    private static Message event(String eventType, String payload) {
        Map<String, HeaderValue> headers = new LinkedHashMap<>();
        headers.put(":message-type", HeaderValue.fromString("event"));
        headers.put(":event-type", HeaderValue.fromString(eventType));
        return new Message(headers, payload.getBytes(StandardCharsets.UTF_8));
    }

    /** A SigV4 event stream envelope, as the event stream signer writes it. */
    private static Message signed(byte[] payload) {
        Map<String, HeaderValue> headers = new LinkedHashMap<>();
        headers.put(":date", HeaderValue.fromTimestamp(Instant.ofEpochSecond(1_700_000_000L)));
        headers.put(EventStreamFrames.CHUNK_SIGNATURE_HEADER, HeaderValue.fromByteArray(new byte[32]));
        return new Message(headers, payload);
    }

    private static byte[] bytes(Message message) {
        ByteBuffer buffer = message.toByteBuffer();
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        return bytes;
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Arrays.stream(parts).forEach(p -> out.write(p, 0, p.length));
        return out.toByteArray();
    }
}
