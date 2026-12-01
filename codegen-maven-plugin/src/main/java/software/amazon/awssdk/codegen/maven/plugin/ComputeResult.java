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

/**
 * The current inputs fingerprint, or the reason why it is unavailable.
 */
final class ComputeResult {
    private final InputsFingerprint fingerprint;
    private final ClasspathDigest classpathDigest;
    private final String unavailableReason;
    private final boolean logWarning;

    private ComputeResult(InputsFingerprint fingerprint, ClasspathDigest classpathDigest, String unavailableReason,
                          boolean logWarning) {
        this.fingerprint = fingerprint;
        this.classpathDigest = classpathDigest;
        this.unavailableReason = unavailableReason;
        this.logWarning = logWarning;
    }

    static ComputeResult available(InputsFingerprint fingerprint, ClasspathDigest classpathDigest) {
        return new ComputeResult(fingerprint, classpathDigest, null, false);
    }

    static ComputeResult unavailable(String reason, boolean logWarning) {
        return new ComputeResult(null, null, reason, logWarning);
    }

    boolean isAvailable() {
        return fingerprint != null;
    }

    InputsFingerprint fingerprint() {
        return fingerprint;
    }

    /**
     * The session's classpath digest that the fingerprint was computed with; used for the stat re-check before the
     * fingerprint is written.
     */
    ClasspathDigest classpathDigest() {
        return classpathDigest;
    }

    String unavailableReason() {
        return unavailableReason;
    }

    boolean logWarning() {
        return logWarning;
    }
}
