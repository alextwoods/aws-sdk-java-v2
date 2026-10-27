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

package software.amazon.awssdk.http.crt.internal.request;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.http.ContentStreamProvider;

class CrtRequestInputStreamAdapterTest {
    private static final byte[] BODY = body(40_000);

    @ParameterizedTest
    @ValueSource(ints = {7, 16 * 1024, 64 * 1024})
    void bufferBackedBody_isSentFromTheBufferWithoutOpeningAStream(int outputSize) {
        CrtRequestInputStreamAdapter adapter = new CrtRequestInputStreamAdapter(bufferOnly(BODY));

        assertThat(drain(adapter, outputSize)).isEqualTo(BODY);
    }

    @Test
    void bufferBackedBody_afterReset_isSentAgainFromTheFirstByte() {
        CrtRequestInputStreamAdapter adapter = new CrtRequestInputStreamAdapter(bufferOnly(BODY));
        ByteBuffer out = ByteBuffer.allocate(1000);
        adapter.sendRequestBody(out);

        assertThat(adapter.resetPosition()).isTrue();

        assertThat(drain(adapter, 1000)).isEqualTo(BODY);
    }

    @Test
    void bufferBackedBody_doesNotMoveTheProvidersBuffer() {
        ByteBuffer source = ByteBuffer.wrap(BODY);
        ContentStreamProvider provider = new ContentStreamProvider() {
            @Override
            public InputStream newStream() {
                throw new AssertionError("must not be called");
            }

            @Override
            public ByteBuffer contentAsByteBufferOrNull() {
                return source.duplicate();
            }
        };

        drain(new CrtRequestInputStreamAdapter(provider), 1000);

        assertThat(source.position()).isZero();
        assertThat(source.limit()).isEqualTo(BODY.length);
    }

    @Test
    void emptyBufferBackedBody_isCompleteOnTheFirstCall() {
        CrtRequestInputStreamAdapter adapter = new CrtRequestInputStreamAdapter(bufferOnly(new byte[0]));
        ByteBuffer out = ByteBuffer.allocate(16);

        assertThat(adapter.sendRequestBody(out)).isTrue();
        assertThat(out.position()).isZero();
    }

    @Test
    void streamOnlyBody_isReadFromAStreamPerReset() {
        AtomicInteger streams = new AtomicInteger();
        ContentStreamProvider provider = () -> {
            streams.incrementAndGet();
            return new ByteArrayInputStream(BODY);
        };
        CrtRequestInputStreamAdapter adapter = new CrtRequestInputStreamAdapter(provider);

        assertThat(drain(adapter, 7000)).isEqualTo(BODY);
        assertThat(streams.get()).isEqualTo(1);

        assertThat(adapter.resetPosition()).isTrue();
        assertThat(drain(adapter, 7000)).isEqualTo(BODY);
        assertThat(streams.get()).isEqualTo(2);
    }

    /**
     * Pulls the body as CRT does, into an output buffer of {@code outputSize} bytes per call, until the adapter reports
     * that the body is complete.
     */
    private static byte[] drain(CrtRequestInputStreamAdapter adapter, int outputSize) {
        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        for (int calls = 0; calls < 1_000_000; calls++) {
            ByteBuffer out = ByteBuffer.allocate(outputSize);
            boolean done = adapter.sendRequestBody(out);
            out.flip();
            byte[] chunk = new byte[out.remaining()];
            out.get(chunk);
            sent.write(chunk, 0, chunk.length);
            if (done) {
                return sent.toByteArray();
            }
        }
        throw new AssertionError("The adapter never reported the end of the body");
    }

    /**
     * A provider whose body is only available as a buffer: {@link ContentStreamProvider#newStream()} fails.
     */
    private static ContentStreamProvider bufferOnly(byte[] bytes) {
        return new ContentStreamProvider() {
            @Override
            public InputStream newStream() {
                throw new AssertionError("The buffer-backed body must not be read through a stream");
            }

            @Override
            public ByteBuffer contentAsByteBufferOrNull() {
                return ByteBuffer.wrap(bytes);
            }
        };
    }

    private static byte[] body(int size) {
        byte[] bytes = new byte[size];
        new Random(7).nextBytes(bytes);
        return bytes;
    }
}
