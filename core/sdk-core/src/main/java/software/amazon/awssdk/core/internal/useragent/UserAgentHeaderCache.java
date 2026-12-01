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

package software.amazon.awssdk.core.internal.useragent;

import static software.amazon.awssdk.core.internal.useragent.UserAgentConstant.SPACE;
import static software.amazon.awssdk.utils.StringUtils.trim;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.SdkTestInternalApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.core.client.config.SdkAdvancedClientOption;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.useragent.AdditionalMetadata;
import software.amazon.awssdk.utils.Logger;
import software.amazon.awssdk.utils.StringUtils;

/**
 * Per-client state for building the {@code User-Agent} header: the parts of it that depend only on a client
 * configuration, and the last header value built from them.
 *
 * <p>For a given client the header is nearly always the same from one call to the next: the prefix and suffix come from
 * the client configuration, and the body/transformer metadata and business metrics in between are decided by the
 * configuration and the operation. A {@link Snapshot} retains the last value with the metric list and the metadata
 * list it was built from, so a call whose lists equal those can reuse it.
 *
 * <p>The constants are derived from the configuration a stage graph is built over: the client's own, or a new instance
 * for a request with plugins. They are keyed on that instance's identity. After {@link #MAX_CONSECUTIVE_MISSES} different
 * configurations in a row the cache stops retaining snapshots, so a client whose requests all carry plugins does not
 * write a shared field on every call. A hit resets the count.
 *
 * <p>Racing threads compute equal values for equal inputs, so a lost write costs one rebuild.
 */
@SdkInternalApi
@ThreadSafe
public final class UserAgentHeaderCache {
    public static final String HEADER_USER_AGENT = "User-Agent";

    static final int MAX_CONSECUTIVE_MISSES = 8;

    private static final Logger log = Logger.loggerFor(UserAgentHeaderCache.class);

    private volatile Snapshot snapshot;

    /**
     * Written on a miss (at most {@link #MAX_CONSECUTIVE_MISSES} times in a row) and on the first hit after a miss, so a
     * steady run of hits reads it and never writes it.
     */
    private volatile int consecutiveMisses;

    /**
     * Returns the snapshot retained for this configuration instance, or a new one derived from it, retained unless the
     * cache has missed {@link #MAX_CONSECUTIVE_MISSES} times in a row.
     */
    public Snapshot forConfiguration(SdkClientConfiguration clientConfig) {
        Snapshot cached = snapshot;
        if (cached != null && cached.clientConfig == clientConfig) {
            if (consecutiveMisses != 0) {
                consecutiveMisses = 0;
            }
            return cached;
        }
        Snapshot fresh = new Snapshot(clientConfig);
        int misses = consecutiveMisses;
        if (misses < MAX_CONSECUTIVE_MISSES) {
            consecutiveMisses = misses + 1;
            snapshot = fresh;
        }
        return fresh;
    }

    @SdkTestInternalApi
    boolean hasSnapshot() {
        return snapshot != null;
    }

    /**
     * The user agent constants of one client configuration, and the last header value built from them.
     */
    @ThreadSafe
    public static final class Snapshot {
        private final SdkClientConfiguration clientConfig;
        private final String prefix;
        private final String suffix;
        private final boolean userAgentInAdditionalHeaders;

        private volatile Entry entry;

        private Snapshot(SdkClientConfiguration clientConfig) {
            this.clientConfig = clientConfig;
            this.prefix = buildPrefix(clientConfig);
            String userSuffix = trim(clientConfig.option(SdkAdvancedClientOption.USER_AGENT_SUFFIX));
            this.suffix = StringUtils.isEmpty(userSuffix) ? null : userSuffix;
            Map<String, List<String>> additionalHeaders = clientConfig.option(SdkClientOption.ADDITIONAL_HTTP_HEADERS);
            this.userAgentInAdditionalHeaders = additionalHeaders != null && additionalHeaders.containsKey(HEADER_USER_AGENT);
        }

        private static String buildPrefix(SdkClientConfiguration clientConfig) {
            String clientUserAgent = clientConfig.option(SdkClientOption.CLIENT_USER_AGENT);
            if (clientUserAgent == null) {
                log.warn(() -> "Client user agent configuration is missing, so request user agent will be incomplete.");
                clientUserAgent = "";
            }

            String userPrefix = trim(clientConfig.option(SdkAdvancedClientOption.USER_AGENT_PREFIX));
            if (StringUtils.isEmpty(userPrefix)) {
                return clientUserAgent;
            }
            return userPrefix + SPACE + clientUserAgent;
        }

        /**
         * Returns the optional user prefix followed by the client user agent, which every header value starts with.
         */
        public String prefix() {
            return prefix;
        }

        /**
         * Returns the trimmed user agent suffix, or null if none is configured.
         */
        public String suffix() {
            return suffix;
        }

        /**
         * Returns whether the client's additional HTTP headers already carry a {@code User-Agent}.
         */
        public boolean userAgentInAdditionalHeaders() {
            return userAgentInAdditionalHeaders;
        }

        /**
         * Returns the header value retained for these business metrics and this metadata if both equal the lists it was
         * built from, or null.
         */
        public String headerValue(List<String> businessMetrics, List<AdditionalMetadata> metadata) {
            Entry cached = entry;
            if (cached != null
                && cached.businessMetrics.equals(businessMetrics)
                && Objects.equals(cached.metadata, metadata)) {
                return cached.value;
            }
            return null;
        }

        /**
         * Retains a header value built from these business metrics and this metadata. The lists are copied, because the
         * callers' lists belong to the call.
         */
        public void retainHeaderValue(List<String> businessMetrics, List<AdditionalMetadata> metadata, String value) {
            entry = new Entry(new ArrayList<>(businessMetrics),
                              metadata == null ? null : new ArrayList<>(metadata),
                              value);
        }
    }

    private static final class Entry {
        private final List<String> businessMetrics;
        private final List<AdditionalMetadata> metadata;
        private final String value;

        private Entry(List<String> businessMetrics, List<AdditionalMetadata> metadata, String value) {
            this.businessMetrics = businessMetrics;
            this.metadata = metadata;
            this.value = value;
        }
    }
}
