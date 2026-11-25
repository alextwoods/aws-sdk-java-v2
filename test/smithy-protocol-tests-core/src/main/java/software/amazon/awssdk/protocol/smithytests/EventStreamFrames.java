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

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.utils.Validate;

/**
 * Reads and writes the {@code application/vnd.amazon.eventstream} frames of event stream protocol tests.
 *
 * <p>{@link #events} turns a captured request body into the event messages the client published. A client that signs
 * with SigV4 wraps each event in a signed envelope: a message with {@code :date} and {@code :chunk-signature} headers
 * whose payload is the encoded event. The stream ends with one more signed message whose payload is empty.
 * {@link #events} unwraps the envelopes and drops that final message; unsigned messages are returned as they are.
 *
 * <p>{@link #fromBase64} builds a response body from the base64 {@code bytes} of the test case events.
 */
public final class EventStreamFrames {
    /** The header that marks a SigV4 event stream envelope. */
    static final String CHUNK_SIGNATURE_HEADER = ":chunk-signature";

    /** The size of the total-length field that starts every frame. */
    private static final int LENGTH_FIELD_SIZE = 4;

    private EventStreamFrames() {
    }

    /**
     * Decodes {@code body} into its messages, in order. Each frame's prelude and message checksums are verified.
     *
     * @throws AssertionError if the body does not end on a frame boundary or a frame is malformed
     */
    public static List<Message> decode(byte[] body) {
        Validate.paramNotNull(body, "body");
        ByteBuffer buffer = ByteBuffer.wrap(body);
        List<Message> messages = new ArrayList<>();
        while (buffer.hasRemaining()) {
            int offset = buffer.position();
            if (buffer.remaining() < LENGTH_FIELD_SIZE) {
                throw new AssertionError("The event stream ends with " + buffer.remaining()
                                         + " bytes that are not a whole frame, at offset " + offset);
            }
            int length = buffer.getInt(offset);
            if (length < LENGTH_FIELD_SIZE || length > buffer.remaining()) {
                throw new AssertionError("The event stream frame at offset " + offset + " has total length " + length
                                         + ", but " + buffer.remaining() + " bytes remain");
            }
            ByteBuffer frame = buffer.duplicate();
            frame.limit(offset + length);
            try {
                messages.add(Message.decode(frame));
            } catch (RuntimeException e) {
                throw new AssertionError("The event stream frame at offset " + offset + " is malformed: " + e.getMessage(),
                                         e);
            }
            buffer.position(offset + length);
        }
        return Collections.unmodifiableList(messages);
    }

    /**
     * The event messages in a request body: {@link #decode} with SigV4 envelopes unwrapped and the final, empty signed
     * message dropped.
     *
     * @throws AssertionError if the body or an envelope's payload is not a sequence of whole frames, or an envelope does
     *                        not hold exactly one message
     */
    public static List<Message> events(byte[] body) {
        List<Message> events = new ArrayList<>();
        for (Message message : decode(body)) {
            if (!message.getHeaders().containsKey(CHUNK_SIGNATURE_HEADER)) {
                events.add(message);
                continue;
            }
            byte[] payload = message.getPayload();
            if (payload.length == 0) {
                // The signed end of the stream.
                continue;
            }
            List<Message> inner = decode(payload);
            if (inner.size() != 1) {
                throw new AssertionError("A signed event stream envelope holds " + inner.size()
                                         + " messages instead of one");
            }
            events.add(inner.get(0));
        }
        return Collections.unmodifiableList(events);
    }

    /**
     * The concatenation of the given base64-encoded frames, for example the {@code bytes} of each test case event.
     */
    public static byte[] fromBase64(String... frames) {
        Validate.paramNotNull(frames, "frames");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String frame : frames) {
            byte[] bytes = Base64.getDecoder().decode(Validate.paramNotNull(frame, "frame"));
            out.write(bytes, 0, bytes.length);
        }
        return out.toByteArray();
    }
}
