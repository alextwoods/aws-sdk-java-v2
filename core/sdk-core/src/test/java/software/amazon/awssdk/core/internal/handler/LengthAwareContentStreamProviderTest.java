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

package software.amazon.awssdk.core.internal.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.utils.IoUtils;

class LengthAwareContentStreamProviderTest {
    private static final byte[] BODY = "{\"TableName\":\"t\"}".getBytes(StandardCharsets.UTF_8);

    @Test
    void contentAsByteBufferOrNull_exactLength_returnsTheDelegateBufferOverTheSameArray() {
        byte[] backing = new byte[BODY.length + 6];
        System.arraycopy(BODY, 0, backing, 3, BODY.length);
        ByteBuffer slice = ((ByteBuffer) ByteBuffer.wrap(backing).position(3).limit(3 + BODY.length)).slice();
        ContentStreamProvider delegate = bufferProvider(slice, BODY);

        ByteBuffer buffer = new LengthAwareContentStreamProvider(delegate, BODY.length).contentAsByteBufferOrNull();

        assertThat(buffer).isNotNull();
        assertThat(buffer.array()).isSameAs(backing);
        assertThat(buffer.arrayOffset()).isEqualTo(3);
        assertThat(buffer.position()).isZero();
        assertThat(buffer.limit()).isEqualTo(BODY.length);
    }

    @Test
    void contentAsByteBufferOrNull_calledTwice_returnsTwoViewsOfTheSameArray() {
        ContentStreamProvider provider = new LengthAwareContentStreamProvider(
            ContentStreamProvider.fromByteArrayUnsafe(BODY), BODY.length);

        ByteBuffer first = provider.contentAsByteBufferOrNull();
        first.position(first.limit());
        ByteBuffer second = provider.contentAsByteBufferOrNull();

        assertThat(second).isNotSameAs(first);
        assertThat(second.array()).isSameAs(BODY);
        assertThat(second.remaining()).isEqualTo(BODY.length);
    }

    @Test
    void contentAsByteBufferOrNull_shorterOrLongerBuffer_returnsNull() {
        ContentStreamProvider delegate = ContentStreamProvider.fromByteArrayUnsafe(BODY);

        assertThat(new LengthAwareContentStreamProvider(delegate, BODY.length - 1).contentAsByteBufferOrNull()).isNull();
        assertThat(new LengthAwareContentStreamProvider(delegate, BODY.length + 1).contentAsByteBufferOrNull()).isNull();
    }

    @Test
    void contentAsByteBufferOrNull_delegateWithoutBuffer_returnsNull() {
        ContentStreamProvider delegate = () -> new ByteArrayInputStream(BODY);

        assertThat(new LengthAwareContentStreamProvider(delegate, BODY.length).contentAsByteBufferOrNull()).isNull();
    }

    @Test
    void contentAsByteBufferOrNull_emptyBody_returnsTheEmptyBuffer() {
        byte[] empty = new byte[0];
        ByteBuffer buffer = new LengthAwareContentStreamProvider(ContentStreamProvider.fromByteArrayUnsafe(empty), 0)
            .contentAsByteBufferOrNull();

        assertThat(buffer).isNotNull();
        assertThat(buffer.array()).isSameAs(empty);
        assertThat(buffer.remaining()).isZero();
    }

    @Test
    void newStream_readsTheBodyAndReplays() throws IOException {
        ContentStreamProvider provider = new LengthAwareContentStreamProvider(
            ContentStreamProvider.fromByteArrayUnsafe(BODY), BODY.length);

        assertThat(read(provider)).isEqualTo(BODY);
        assertThat(read(provider)).isEqualTo(BODY);
    }

    @Test
    void newStream_longerDelegate_isTruncatedToTheContentLength() throws IOException {
        ContentStreamProvider provider = new LengthAwareContentStreamProvider(
            ContentStreamProvider.fromByteArrayUnsafe(BODY), 4);

        assertThat(read(provider)).containsExactly(BODY[0], BODY[1], BODY[2], BODY[3]);
    }

    @Test
    void newStream_shorterDelegate_failsAsTheLengthAwareStreamDoes() {
        ContentStreamProvider provider = new LengthAwareContentStreamProvider(
            ContentStreamProvider.fromByteArrayUnsafe(BODY), BODY.length + 1);

        assertThatThrownBy(() -> read(provider)).isInstanceOf(IllegalStateException.class)
                                                .hasMessageContaining("fewer bytes");
    }

    @Test
    void name_isTheDefaultName() {
        ContentStreamProvider provider = new LengthAwareContentStreamProvider(
            ContentStreamProvider.fromByteArrayUnsafe(BODY), BODY.length);

        assertThat(provider.name()).isEqualTo(ContentStreamProvider.ProviderType.UNKNOWN.getName());
    }

    private static byte[] read(ContentStreamProvider provider) throws IOException {
        try (InputStream stream = provider.newStream()) {
            return IoUtils.toByteArray(stream);
        }
    }

    /**
     * A provider whose buffer is a new duplicate of {@code buffer} per call and whose stream reads {@code bytes}.
     */
    private static ContentStreamProvider bufferProvider(ByteBuffer buffer, byte[] bytes) {
        return new ContentStreamProvider() {
            @Override
            public InputStream newStream() {
                return new ByteArrayInputStream(bytes);
            }

            @Override
            public ByteBuffer contentAsByteBufferOrNull() {
                return buffer.duplicate();
            }
        };
    }
}
