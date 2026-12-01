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

package software.amazon.awssdk.core.internal.util;

import java.util.function.Function;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.SdkTestInternalApi;
import software.amazon.awssdk.annotations.ThreadSafe;

/**
 * A one-entry cache keyed by object identity, for values that are a pure function of a key that is the same instance on
 * nearly every call, such as the {@code SdkClientConfiguration} a client passes with each request when the request has
 * no plugins.
 *
 * <p>A hit costs one volatile read and one reference comparison. A miss computes the value and retains it, unless the
 * cache has missed {@link #MAX_CONSECUTIVE_MISSES} times in a row. A caller whose key is new on every call would
 * otherwise pay a shared write per call for a cache that never hits, so from then on the cache only computes. A hit
 * resets the count. Once the cache stops retaining, it cannot hit a key it has not retained, so it keeps computing.
 *
 * <p>Racing threads compute equal values for the same key, so a lost write costs one recomputation.
 */
@SdkInternalApi
@ThreadSafe
public final class SingleEntryIdentityCache<K, V> {
    static final int MAX_CONSECUTIVE_MISSES = 8;

    private volatile Entry<K, V> entry;

    /**
     * Written on a miss (at most {@link #MAX_CONSECUTIVE_MISSES} times in a row) and on the first hit after a miss, so a
     * steady run of hits reads it and never writes it.
     */
    private volatile int consecutiveMisses;

    /**
     * Returns the value retained for {@code key} if it was computed for this same instance; otherwise applies
     * {@code compute} and retains the result, subject to the miss limit.
     */
    public V get(K key, Function<? super K, ? extends V> compute) {
        Entry<K, V> cached = entry;
        if (cached != null && cached.key == key) {
            if (consecutiveMisses != 0) {
                consecutiveMisses = 0;
            }
            return cached.value;
        }
        V value = compute.apply(key);
        int misses = consecutiveMisses;
        if (misses < MAX_CONSECUTIVE_MISSES) {
            consecutiveMisses = misses + 1;
            entry = new Entry<>(key, value);
        }
        return value;
    }

    @SdkTestInternalApi
    boolean hasEntry() {
        return entry != null;
    }

    private static final class Entry<K, V> {
        private final K key;
        private final V value;

        private Entry(K key, V value) {
            this.key = key;
            this.value = value;
        }
    }
}
