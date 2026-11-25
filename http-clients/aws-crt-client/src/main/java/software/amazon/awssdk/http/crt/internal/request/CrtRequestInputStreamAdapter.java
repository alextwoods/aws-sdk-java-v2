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

import static java.lang.Math.min;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.crt.http.HttpRequestBodyStream;
import software.amazon.awssdk.http.ContentStreamProvider;

/**
 * Hands a synchronous request body to CRT, which pulls it into its own buffer with {@link #sendRequestBody}.
 *
 * <p>A body whose {@link ContentStreamProvider#contentAsByteBufferOrNull()} returns a buffer is copied from that buffer
 * directly into CRT's buffer. Any other body is read from {@link ContentStreamProvider#newStream()} through an
 * intermediate array, allocated on the first read. Both send the same bytes. {@link #resetPosition()} restarts the body
 * from its first byte: a new buffer view, or a new stream.
 */
@SdkInternalApi
final class CrtRequestInputStreamAdapter implements HttpRequestBodyStream {
    private static final int READ_BUFFER_SIZE = 16 * 1024;

    private final ContentStreamProvider provider;
    /**
     * The rest of a buffer-backed body, consumed as CRT pulls it, or {@code null} to read the body from a stream.
     */
    private volatile ByteBuffer pendingBody;
    private final Consumer<Throwable> onBodyError;
    private final AtomicBoolean errorSignaled = new AtomicBoolean(false);
    private volatile InputStream providerStream;
    private byte[] readBuffer;

    CrtRequestInputStreamAdapter(ContentStreamProvider provider, Consumer<Throwable> onBodyError) {
        this.provider = provider;
        this.pendingBody = provider.contentAsByteBufferOrNull();
        this.onBodyError = onBodyError;
    }

    @Override
    public boolean sendRequestBody(ByteBuffer bodyBytesOut) {
        ByteBuffer body = pendingBody;
        if (body != null) {
            return sendFromBuffer(body, bodyBytesOut);
        }

        int read;

        try {
            if (providerStream == null) {
                createNewStream();
            }
            if (readBuffer == null) {
                readBuffer = new byte[READ_BUFFER_SIZE];
            }

            int toRead = min(READ_BUFFER_SIZE, bodyBytesOut.remaining());
            read = providerStream.read(readBuffer, 0, toRead);

            if (read > 0) {
                bodyBytesOut.put(readBuffer, 0, read);
            }
        } catch (IOException | RuntimeException e) {
            // This is a native JNI call: an escaping exception is printed to stderr and discarded by CRT (#6715).
            // Fail the request with the original error instead of letting it propagate.
            signalError(e);
            return false;
        }

        return read < 0;
    }

    @Override
    public boolean resetPosition() {
        ByteBuffer body = provider.contentAsByteBufferOrNull();
        pendingBody = body;
        if (body != null) {
            return true;
        }

        try {
            createNewStream();
        } catch (IOException | RuntimeException e) {
            signalError(e);
            return false;
        }

        return true;
    }

    /**
     * Copies as much of {@code body} as fits into {@code out} and returns whether the whole body has been sent.
     */
    private static boolean sendFromBuffer(ByteBuffer body, ByteBuffer out) {
        int count = min(body.remaining(), out.remaining());
        int limit = body.limit();
        body.limit(body.position() + count);
        out.put(body);
        body.limit(limit);
        return !body.hasRemaining();
    }

    private void signalError(Throwable error) {
        if (errorSignaled.compareAndSet(false, true)) {
            onBodyError.accept(error);
        }
    }

    private void createNewStream() throws IOException {
        if (providerStream != null) {
            providerStream.close();
        }
        providerStream = provider.newStream();
    }
}
