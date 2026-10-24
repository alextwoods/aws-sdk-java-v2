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

package software.amazon.awssdk.codegen.maven.plugin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import software.amazon.awssdk.utils.BinaryUtils;

/**
 * A SHA-256 digest fed with framed values, so that different sequences of values never produce the same input bytes.
 * A string is framed as a 4-byte big-endian length followed by its UTF-8 bytes. Content is framed as an 8-byte length
 * followed by the bytes, streamed through a 64 KiB buffer.
 */
final class FramedDigest {
    private static final int BUFFER_SIZE = 64 * 1024;

    private final MessageDigest digest;
    private final byte[] buffer = new byte[BUFFER_SIZE];

    FramedDigest() {
        try {
            this.digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available in this JVM", e);
        }
    }

    static String sha256Hex(String value) {
        FramedDigest d = new FramedDigest();
        d.digest.update(value.getBytes(StandardCharsets.UTF_8));
        return d.hex();
    }

    FramedDigest putString(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        putInt(bytes.length);
        digest.update(bytes);
        return this;
    }

    FramedDigest putLong(long value) {
        digest.update(ByteBuffer.allocate(Long.BYTES).putLong(value).array());
        return this;
    }

    FramedDigest putFile(Path file) throws IOException {
        long size = Files.size(file);
        try (InputStream in = Files.newInputStream(file)) {
            return putContent(in, size);
        }
    }

    /**
     * Frames the content of a stream. If {@code size} is negative (unknown), the content is buffered to find its length.
     */
    FramedDigest putContent(InputStream in, long size) throws IOException {
        if (size < 0) {
            ByteArrayOutputStream content = new ByteArrayOutputStream();
            int read;
            while ((read = in.read(buffer)) != -1) {
                content.write(buffer, 0, read);
            }
            byte[] bytes = content.toByteArray();
            putLong(bytes.length);
            digest.update(bytes);
            return this;
        }
        putLong(size);
        long total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            digest.update(buffer, 0, read);
            total += read;
        }
        if (total != size) {
            throw new IOException("Expected " + size + " bytes but read " + total);
        }
        return this;
    }

    String hex() {
        return BinaryUtils.toHex(digest.digest());
    }

    private void putInt(int value) {
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(value).array());
    }
}
