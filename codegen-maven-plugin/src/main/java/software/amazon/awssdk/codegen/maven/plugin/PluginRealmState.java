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
import java.io.UncheckedIOException;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import software.amazon.awssdk.utils.Lazy;

/**
 * State shared by every {@link GenerationMojo} execution in one plugin class realm: the per-session classpath digest
 * memo, the same-output owner map, the realm-start stat listing and the realm guard. {@link #INSTANCE} is one per
 * plugin class realm; tests construct their own.
 *
 * <p>The outer class file refers to JDK types and plugin classes only, never to an SDK {@code utils} type, because
 * {@link GenerationMojo#execute()} uses it before taking the realm-start listing. The nested {@link SessionState} uses
 * {@link Lazy} and is a separate class file, loaded only by {@link #session(String, ClasspathHashing)}.
 */
final class PluginRealmState {
    static final PluginRealmState INSTANCE = new PluginRealmState();

    /** Never equals a hex digest. */
    private static final String CHANGED_WHILE_STARTING = "changed-while-starting";

    private final AtomicReference<SessionState> session = new AtomicReference<>();

    /** Stat listing taken by the first execute() in this realm, before any utils class is loaded. */
    private final AtomicReference<List<String>> realmStartListing = new AtomicReference<>();

    /** First classpath digest computed in this realm, or CHANGED_WHILE_STARTING. The realm's classes correspond to it. */
    private final AtomicReference<String> realmClasspathDigest = new AtomicReference<>();

    boolean realmStartRecorded() {
        return realmStartListing.get() != null;
    }

    /**
     * Called first in execute(), with {@link ClasspathStatListing#takeSafely(List)}. Only the first call in the realm
     * records.
     */
    void recordRealmStart(List<String> statListing) {
        realmStartListing.compareAndSet(null, statListing);
    }

    /**
     * Returns the state of the session with the given key, replacing the state of an earlier session. A null key
     * (no session start time, only possible outside Maven) disables the memo: the caller gets a fresh state.
     */
    SessionState session(String key, ClasspathHashing hashing) {
        if (key == null) {
            return new SessionState(null, hashing);
        }
        return session.updateAndGet(s -> s != null && key.equals(s.key) ? s : new SessionState(key, hashing));
    }

    /**
     * Compares an available session digest with the content this realm's classes came from.
     */
    RealmCheck checkRealm(String digest, List<String> digestStatListing) {
        String first = digestStatListing.equals(realmStartListing.get()) ? digest : CHANGED_WHILE_STARTING;
        realmClasspathDigest.compareAndSet(null, first);
        String recorded = realmClasspathDigest.get();
        if (recorded.equals(CHANGED_WHILE_STARTING)) {
            return RealmCheck.CHANGED_WHILE_STARTING;
        }
        return recorded.equals(digest) ? RealmCheck.MATCHES : RealmCheck.CHANGED_SINCE_LOADED;
    }

    /**
     * Hashes the plugin classpath; implemented by {@link InputsFingerprintCalculator}, replaced by a hook in tests.
     */
    interface ClasspathHashing {
        ClasspathDigest hash() throws IOException;
    }

    enum RealmCheck {
        MATCHES,
        CHANGED_WHILE_STARTING,
        CHANGED_SINCE_LOADED
    }

    static final class SessionState {
        /** sessionStartTime.getTime() + "|" + sorted artifact paths. */
        final String key;
        final Lazy<ClasspathDigest> classpathDigest;
        /**
         * Generated-sources path to the owner key (the configuration component digest) of the first execution that
         * claimed it in this session.
         */
        final ConcurrentMap<String, String> outputOwners = new ConcurrentHashMap<>();
        final AtomicBoolean realmWarningLogged = new AtomicBoolean();
        private final AtomicBoolean hashingStarted = new AtomicBoolean();

        SessionState(String key, ClasspathHashing hashing) {
            this.key = key;
            this.classpathDigest = new Lazy<>(() -> hashOnce(hashing));
        }

        /**
         * Total: returns a value for every outcome except an {@link Error}, and runs the hashing at most once per
         * session, so the classpath is never hashed after generator classes have loaded.
         */
        private ClasspathDigest hashOnce(ClasspathHashing hashing) {
            if (!hashingStarted.compareAndSet(false, true)) {
                return ClasspathDigest.unavailable(
                    "an earlier attempt to hash the plugin classpath in this build failed", true);
            }
            try {
                return hashing.hash();
            } catch (IOException | UncheckedIOException e) {
                return ClasspathDigest.unavailable("could not read the plugin classpath: " + e, true);
            } catch (RuntimeException e) {
                return ClasspathDigest.unavailable("unexpected error while hashing the plugin classpath: " + e, true);
            }
        }
    }
}
