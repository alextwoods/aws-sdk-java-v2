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

package software.amazon.awssdk.protocols.client.http.eventstream;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.eventstream.MessageDecoder;
import software.amazon.awssdk.schema.serde.event.FrameDecoder;
import software.amazon.awssdk.schema.serde.event.FrameEncoder;

/**
 * The frame encoder and decoder of the AWS event stream encoding, over the SDK's {@code eventstream} library: the
 * same {@link Message#toByteBuffer()} and {@link MessageDecoder} the legacy SDK uses, so frames are byte-identical.
 *
 * <p>Ports smithy-java {@code AwsFrameEncoder} and {@code AwsFrameDecoder}, which wrap the same library, without the
 * decoder's {@code FrameProcessor} (the SDK does not transform inbound frames).
 *
 * <p>One exception on the encoding side: eventstream 1.0.1 writes a {@code byte} or {@code short} header as its type tag
 * without the value bytes, which makes the frame malformed (its own decoder rejects it). A message with such a header is
 * framed here instead ({@link #encode}); every other header is still encoded by the library. The legacy SDK sends header
 * members as strings, so it never writes these types.
 */
@SdkInternalApi
final class AwsFrameCodec {
    static final FrameEncoder<AwsEventFrame> ENCODER = frame -> encode(frame.unwrap());

    /** The header value type tags of the event stream format. */
    private static final byte BYTE_TYPE = 2;
    private static final byte SHORT_TYPE = 3;

    /** The library's header value classes are not public, so byte and short values are recognized by their class. */
    private static final Class<?> BYTE_VALUE_CLASS = HeaderValue.fromByte((byte) 0).getClass();
    private static final Class<?> SHORT_VALUE_CLASS = HeaderValue.fromShort((short) 0).getClass();

    /** Total length, headers length and prelude checksum. */
    private static final int PRELUDE_SIZE = 12;
    private static final int CHECKSUM_SIZE = 4;

    private AwsFrameCodec() {
    }

    static FrameDecoder<AwsEventFrame> newDecoder() {
        MessageDecoder decoder = new MessageDecoder();
        return buffer -> {
            decoder.feed(buffer);
            List<Message> messages = decoder.getDecodedMessages();
            List<AwsEventFrame> frames = new ArrayList<>(messages.size());
            for (Message message : messages) {
                frames.add(new AwsEventFrame(message));
            }
            return frames;
        };
    }

    /**
     * The frame of {@code message}: {@link Message#toByteBuffer()}, unless a header is a {@code byte} or {@code short},
     * in which case the frame is laid out here (prelude, headers, payload, checksums) with those values written as one
     * and two bytes, and every other header encoded by {@link Message#encodeHeaders}.
     */
    static ByteBuffer encode(Message message) {
        if (!hasByteOrShortHeader(message)) {
            return message.toByteBuffer();
        }
        ByteArrayOutputStream headers = new ByteArrayOutputStream();
        for (Map.Entry<String, HeaderValue> header : message.getHeaders().entrySet()) {
            Class<?> type = header.getValue().getClass();
            if (type == BYTE_VALUE_CLASS) {
                writeName(headers, header.getKey());
                headers.write(BYTE_TYPE);
                headers.write(header.getValue().getByte());
            } else if (type == SHORT_VALUE_CLASS) {
                writeName(headers, header.getKey());
                headers.write(SHORT_TYPE);
                short value = header.getValue().getShort();
                headers.write(value >> 8);
                headers.write(value);
            } else {
                byte[] encoded = Message.encodeHeaders(Collections.singletonList(header));
                headers.write(encoded, 0, encoded.length);
            }
        }
        byte[] headerBytes = headers.toByteArray();
        byte[] payload = message.getPayload();
        int totalLength = PRELUDE_SIZE + headerBytes.length + payload.length + CHECKSUM_SIZE;
        ByteBuffer frame = ByteBuffer.allocate(totalLength);
        frame.putInt(totalLength);
        frame.putInt(headerBytes.length);
        frame.putInt(checksum(frame.array(), frame.position()));
        frame.put(headerBytes);
        frame.put(payload);
        frame.putInt(checksum(frame.array(), frame.position()));
        frame.flip();
        return frame;
    }

    private static boolean hasByteOrShortHeader(Message message) {
        for (HeaderValue value : message.getHeaders().values()) {
            if (value.getClass() == BYTE_VALUE_CLASS || value.getClass() == SHORT_VALUE_CLASS) {
                return true;
            }
        }
        return false;
    }

    /**
     * A header name: its UTF-8 length as one byte, then its bytes, as {@link Message#encodeHeaders} writes it.
     */
    private static void writeName(ByteArrayOutputStream out, String name) {
        byte[] bytes = name.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 255) {
            throw new IllegalArgumentException("Event stream header names are at most 255 bytes: " + name);
        }
        out.write(bytes.length);
        out.write(bytes, 0, bytes.length);
    }

    private static int checksum(byte[] bytes, int length) {
        CRC32 crc = new CRC32();
        crc.update(bytes, 0, length);
        return (int) crc.getValue();
    }
}
