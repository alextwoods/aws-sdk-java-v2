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

package software.amazon.awssdk.core.internal.http.auth;

import java.util.List;
import java.util.Map;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.SdkTestInternalApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.core.http.auth.AuthSchemeResolver;
import software.amazon.awssdk.http.auth.spi.scheme.AuthScheme;
import software.amazon.awssdk.http.auth.spi.scheme.AuthSchemeOption;
import software.amazon.awssdk.identity.spi.Identity;
import software.amazon.awssdk.identity.spi.IdentityProviders;

/**
 * A one-entry, per-client cache of the part of auth scheme resolution that does not depend on the call: the
 * {@link AuthSchemeResolver.Resolution} for an options list, with the pre-existing auth scheme's properties merged into
 * its option.
 *
 * <p>The key is the identity of the four inputs that result depends on: the auth scheme options list, the auth scheme
 * map, the identity providers and the option of the auth scheme that was on the execution attributes before resolution
 * (normally the client's placeholder scheme). A generated client returns the same options list instance for the same
 * parameters when the default auth scheme provider is in use, and the other three are the same instances on every call
 * of a client. A request-level auth scheme provider or credentials override, a plugin that changes the auth schemes or an
 * interceptor that replaces the pre-existing scheme arrives as a different instance and misses. A miss resolves as
 * before.
 *
 * <p>An endpoint-based auth scheme provider (S3) builds a new options list on every call. After
 * {@link #MAX_CONSECUTIVE_MISSES} misses in a row the cache stops retaining entries, so such a client does not write a
 * shared field on every call. A hit resets the count.
 *
 * <p>Racing threads compute equivalent entries for the same inputs, so a lost write costs one resolution.
 */
@SdkInternalApi
@ThreadSafe
public final class AuthSchemeResolutionCache {
    static final int MAX_CONSECUTIVE_MISSES = 8;

    private volatile Entry entry;

    /**
     * Written on a miss (at most {@link #MAX_CONSECUTIVE_MISSES} times in a row) and on the first hit after a miss, so a
     * steady run of hits reads it and never writes it.
     */
    private volatile int consecutiveMisses;

    /**
     * Returns the resolution retained for these input instances, or null if there is none.
     */
    public AuthSchemeResolver.Resolution<? extends Identity> lookup(List<AuthSchemeOption> authOptions,
                                                                    Map<String, AuthScheme<?>> authSchemes,
                                                                    IdentityProviders identityProviders,
                                                                    AuthSchemeOption existingOption) {
        Entry cached = entry;
        if (cached != null
            && cached.authOptions == authOptions
            && cached.authSchemes == authSchemes
            && cached.identityProviders == identityProviders
            && cached.existingOption == existingOption) {
            if (consecutiveMisses != 0) {
                consecutiveMisses = 0;
            }
            return cached.resolution;
        }
        return null;
    }

    /**
     * Retains a resolution computed for these input instances, unless the cache has missed
     * {@link #MAX_CONSECUTIVE_MISSES} times in a row.
     */
    public void store(List<AuthSchemeOption> authOptions,
                      Map<String, AuthScheme<?>> authSchemes,
                      IdentityProviders identityProviders,
                      AuthSchemeOption existingOption,
                      AuthSchemeResolver.Resolution<? extends Identity> resolution) {
        int misses = consecutiveMisses;
        if (misses >= MAX_CONSECUTIVE_MISSES) {
            return;
        }
        consecutiveMisses = misses + 1;
        entry = new Entry(authOptions, authSchemes, identityProviders, existingOption, resolution);
    }

    @SdkTestInternalApi
    boolean hasEntry() {
        return entry != null;
    }

    private static final class Entry {
        private final List<AuthSchemeOption> authOptions;
        private final Map<String, AuthScheme<?>> authSchemes;
        private final IdentityProviders identityProviders;
        private final AuthSchemeOption existingOption;
        private final AuthSchemeResolver.Resolution<? extends Identity> resolution;

        private Entry(List<AuthSchemeOption> authOptions,
                      Map<String, AuthScheme<?>> authSchemes,
                      IdentityProviders identityProviders,
                      AuthSchemeOption existingOption,
                      AuthSchemeResolver.Resolution<? extends Identity> resolution) {
            this.authOptions = authOptions;
            this.authSchemes = authSchemes;
            this.identityProviders = identityProviders;
            this.existingOption = existingOption;
            this.resolution = resolution;
        }
    }
}
