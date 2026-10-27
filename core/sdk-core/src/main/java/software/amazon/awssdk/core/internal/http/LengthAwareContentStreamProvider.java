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

package software.amazon.awssdk.core.internal.http;

import java.io.InputStream;
import java.nio.ByteBuffer;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.utils.io.LengthAwareInputStream;

/**
 * The content that interceptors see as the request's {@link RequestBody} after marshalling ({@link ProtocolMarshalling}),
 * limited to the request's {@code Content-Length}, as the legacy {@code BaseClientHandler.getBody} limits it.
 *
 * <p>{@link #newStream()} returns a {@link LengthAwareInputStream} over a new stream of the delegate, which truncates a
 * longer body and fails a shorter one: the same stream the legacy lambda returns.
 *
 * <p>Unlike the legacy lambda, the delegate's in-memory buffer stays visible: {@link #contentAsByteBufferOrNull()}
 * returns the delegate's buffer when it holds exactly {@code contentLength} bytes, so a body serialized into a buffer
 * reaches the HTTP client without a copy after {@link RequestMutationStages#marshall} puts the interceptors' body back
 * on the request. A buffer of any other length is not returned ({@code null}), so such a body is sent through
 * {@link #newStream()} with the truncate-or-fail behavior unchanged.
 *
 * <p>{@link #name()} is not overridden, so interceptors see the same provider name as before.
 */
@SdkInternalApi
final class LengthAwareContentStreamProvider implements ContentStreamProvider {
    private final ContentStreamProvider delegate;
    private final long contentLength;

    /**
     * @param delegate the serialized request content
     * @param contentLength the request's {@code Content-Length}
     */
    LengthAwareContentStreamProvider(ContentStreamProvider delegate, long contentLength) {
        this.delegate = delegate;
        this.contentLength = contentLength;
    }

    @Override
    public InputStream newStream() {
        return new LengthAwareInputStream(delegate.newStream(), contentLength);
    }

    /**
     * Returns the delegate's buffer if it holds exactly {@code contentLength} bytes, otherwise {@code null}. The buffer is
     * the delegate's own view, returned unchanged: a new view per call when the delegate follows the
     * {@link ContentStreamProvider#contentAsByteBufferOrNull()} contract.
     */
    @Override
    public ByteBuffer contentAsByteBufferOrNull() {
        ByteBuffer buffer = delegate.contentAsByteBufferOrNull();
        return buffer != null && buffer.remaining() == contentLength ? buffer : null;
    }
}
