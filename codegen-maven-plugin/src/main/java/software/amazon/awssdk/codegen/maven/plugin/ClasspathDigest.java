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

import java.io.IOException;
import java.util.List;

/**
 * The digest of the plugin classpath content, with the stat listing taken in the same pass, or the reason why no
 * digest is available.
 */
final class ClasspathDigest {
    private final String digest;
    private final List<String> statListing;
    private final ClasspathStatListing.Lister lister;
    private final String unavailableReason;
    private final boolean logWarning;

    private ClasspathDigest(String digest, List<String> statListing, ClasspathStatListing.Lister lister,
                            String unavailableReason, boolean logWarning) {
        this.digest = digest;
        this.statListing = statListing;
        this.lister = lister;
        this.unavailableReason = unavailableReason;
        this.logWarning = logWarning;
    }

    /**
     * @param lister takes the stat listing again; {@link #statListingMatchesDisk()} compares its result with
     * {@code statListing}.
     */
    static ClasspathDigest available(String digest, List<String> statListing, ClasspathStatListing.Lister lister) {
        return new ClasspathDigest(digest, statListing, lister, null, false);
    }

    /**
     * @param logWarning whether the reason is unexpected and should be logged as a warning.
     */
    static ClasspathDigest unavailable(String reason, boolean logWarning) {
        return new ClasspathDigest(null, null, null, reason, logWarning);
    }

    boolean isAvailable() {
        return digest != null;
    }

    String digest() {
        return digest;
    }

    List<String> statListing() {
        return statListing;
    }

    String unavailableReason() {
        return unavailableReason;
    }

    boolean logWarning() {
        return logWarning;
    }

    /**
     * Takes the stat listing again (no content reads) and compares it with the one taken with the digest.
     */
    boolean statListingMatchesDisk() throws IOException {
        return statListing.equals(lister.take());
    }
}
