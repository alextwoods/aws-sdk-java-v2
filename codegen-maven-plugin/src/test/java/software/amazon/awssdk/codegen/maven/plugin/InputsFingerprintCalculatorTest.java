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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.SDK_GROUP;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.artifact;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.createSymbolicLinkOrSkip;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.entries;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.replaceJar;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.write;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.writeJar;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.maven.artifact.Artifact;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class InputsFingerprintCalculatorTest {
    private static final String DIGEST_A = repeat('a');
    private static final List<String> LISTING = Collections.singletonList("/cp/codegen.jar|10|1000");

    @TempDir
    Path temp;

    private Path resources;
    private Path output;
    private PluginRealmState state;

    @BeforeEach
    void setUp() throws IOException {
        resources = Files.createDirectories(temp.resolve("module").resolve("codegen-resources"));
        output = temp.resolve("module").resolve("target");
        write(resources.resolve("service-2.json"), "{\"model\":1}");
        state = new PluginRealmState();
    }

    @Test
    void codegenResources_sameFilesWrittenInDifferentOrder_sameDigest() throws IOException {
        Path first = Files.createDirectories(temp.resolve("first"));
        write(first.resolve("a.json"), "a");
        write(first.resolve("b.json"), "b");
        Path second = Files.createDirectories(temp.resolve("second"));
        write(second.resolve("b.json"), "b");
        write(second.resolve("a.json"), "a");

        assertThat(resourcesDigest(first)).isEqualTo(resourcesDigest(second));
    }

    @Test
    void codegenResources_fileContentChanged_digestChanges() throws IOException {
        String before = resourcesDigest(resources);
        write(resources.resolve("service-2.json"), "{\"model\":2}");
        assertThat(resourcesDigest(resources)).isNotEqualTo(before);
    }

    @Test
    void codegenResources_fileRenamed_digestChanges() throws IOException {
        String before = resourcesDigest(resources);
        Files.move(resources.resolve("service-2.json"), resources.resolve("service-3.json"));
        assertThat(resourcesDigest(resources)).isNotEqualTo(before);
    }

    @Test
    void codegenResources_fileAdded_digestChanges() throws IOException {
        String before = resourcesDigest(resources);
        write(resources.resolve("waiters-2.json"), "{}");
        assertThat(resourcesDigest(resources)).isNotEqualTo(before);
    }

    @Test
    void codegenResources_nestedModelCustomizationChanged_digestChanges() throws IOException {
        write(resources.resolve("nested").resolve("customization.config"), "{}");
        String before = resourcesDigest(resources);
        write(resources.resolve("nested").resolve("customization.config"), "{\"flag\":true}");
        assertThat(resourcesDigest(resources)).isNotEqualTo(before);
    }

    @Test
    void codegenResources_containsSymlink_fingerprintUnavailable() throws IOException {
        Path target = temp.resolve("outside.config");
        write(target, "{}");
        createSymbolicLinkOrSkip(resources.resolve("customization.config"), target);
        recordRealmStart(LISTING);

        ComputeResult result = calculator(fixedHashing(DIGEST_A, LISTING)).compute();

        assertThat(result.isAvailable()).isFalse();
        assertThat(result.logWarning()).isFalse();
        assertThat(result.unavailableReason())
            .isEqualTo("codegen-resources contains a symbolic link: codegen-resources/customization.config");
    }

    @Test
    void pluginClasspath_sdkJarRepackagedWithDifferentEntryTimesAndOrder_sameDigest() throws IOException {
        Path jar = writeJar(temp.resolve("first.jar"), entries("a/A.class", "A", "b/B.class", "B"), 1_000_000L);
        String before = classpathDigest(artifact(SDK_GROUP, "codegen", "2.0.0-SNAPSHOT", jar.toFile()));
        writeJar(jar, entries("b/B.class", "B", "a/A.class", "A"), 9_000_000L);
        assertThat(classpathDigest(artifact(SDK_GROUP, "codegen", "2.0.0-SNAPSHOT", jar.toFile()))).isEqualTo(before);
    }

    @Test
    void pluginClasspath_sdkJarEntryChanged_digestChanges() throws IOException {
        Path jar = writeJar(temp.resolve("codegen.jar"), entries("a/A.class", "A"), 0L);
        String before = classpathDigest(artifact(SDK_GROUP, "codegen", "2.0.0", jar.toFile()));
        writeJar(jar, entries("a/A.class", "a"), 0L);
        assertThat(classpathDigest(artifact(SDK_GROUP, "codegen", "2.0.0", jar.toFile()))).isNotEqualTo(before);
    }

    @Test
    void pluginClasspath_snapshotThirdPartyJarEntryChanged_digestChanges() throws IOException {
        Path jar = writeJar(temp.resolve("lib.jar"), entries("x/X.class", "X"), 0L);
        String before = classpathDigest(artifact("org.example", "lib", "1.0-SNAPSHOT", jar.toFile()));
        writeJar(jar, entries("x/X.class", "Y"), 0L);
        assertThat(classpathDigest(artifact("org.example", "lib", "1.0-SNAPSHOT", jar.toFile()))).isNotEqualTo(before);
    }

    @Test
    void pluginClasspath_directoryArtifactFileChanged_digestChanges() throws IOException {
        Path classes = Files.createDirectories(temp.resolve("classes"));
        write(classes.resolve("a").resolve("A.class"), "A");
        String before = classpathDigest(artifact(SDK_GROUP, "codegen", "2.0.0-SNAPSHOT", classes.toFile()));
        write(classes.resolve("a").resolve("A.class"), "B");
        assertThat(classpathDigest(artifact(SDK_GROUP, "codegen", "2.0.0-SNAPSHOT", classes.toFile())))
            .isNotEqualTo(before);
    }

    @Test
    void pluginClasspath_releasedThirdPartyVersionChanged_digestChanges() throws IOException {
        Path jar = writeJar(temp.resolve("lib.jar"), entries("x/X.class", "X"), 0L);
        assertThat(classpathDigest(artifact("org.example", "lib", "1.1", jar.toFile())))
            .isNotEqualTo(classpathDigest(artifact("org.example", "lib", "1.0", jar.toFile())));
    }

    @Test
    void pluginClasspath_releasedThirdPartyBytesChanged_digestChanges() throws IOException {
        Path jar = temp.resolve("lib.jar");
        Files.write(jar, new byte[] {1, 2, 3, 4});
        String before = classpathDigest(artifact("org.example", "lib", "1.0", jar.toFile()));
        Files.write(jar, new byte[] {1, 2, 3, 5});
        assertThat(classpathDigest(artifact("org.example", "lib", "1.0", jar.toFile()))).isNotEqualTo(before);
    }

    @Test
    void pluginClasspath_artifactsInDifferentOrder_sameDigest() throws IOException {
        Artifact a = artifact(SDK_GROUP, "codegen", "2.0.0", writeJar(temp.resolve("a.jar"), entries("A", "A"), 0L).toFile());
        Artifact b = artifact("org.example", "lib", "1.0", writeJar(temp.resolve("b.jar"), entries("B", "B"), 0L).toFile());

        String forward = InputsFingerprintCalculator.hashClasspath(ClasspathStatListing.classpathArtifacts(Arrays.asList(a, b)))
                                                    .digest();
        String backward = InputsFingerprintCalculator.hashClasspath(ClasspathStatListing.classpathArtifacts(Arrays.asList(b, a)))
                                                     .digest();

        assertThat(forward).isEqualTo(backward);
    }

    @Test
    void pluginClasspath_unresolvedArtifact_doesNotThrow() throws IOException {
        Artifact noFile = artifact("org.example", "nofile", "1.0", null);
        Artifact missingFile = artifact("org.example", "missing", "1.0", temp.resolve("missing.jar").toFile());

        ClasspathDigest digest = InputsFingerprintCalculator.hashClasspath(
            ClasspathStatListing.classpathArtifacts(Arrays.asList(noFile, missingFile)));

        assertThat(digest.isAvailable()).isTrue();
        assertThat(digest.statListing()).allSatisfy(entry -> assertThat(entry).endsWith("|unresolved"));
    }

    @Test
    void pluginClasspath_directoryContainsSymlink_fingerprintUnavailable() throws IOException {
        Path classes = Files.createDirectories(temp.resolve("classes"));
        write(classes.resolve("A.class"), "A");
        write(temp.resolve("outside.class"), "B");
        createSymbolicLinkOrSkip(classes.resolve("B.class"), temp.resolve("outside.class"));

        ClasspathDigest digest = InputsFingerprintCalculator.hashClasspath(
            Collections.singletonList(artifact(SDK_GROUP, "codegen", "2.0.0-SNAPSHOT", classes.toFile())));

        assertThat(digest.isAvailable()).isFalse();
        assertThat(digest.logWarning()).isFalse();
        assertThat(digest.unavailableReason()).startsWith("plugin-classpath contains a symbolic link: ")
                                              .endsWith("B.class");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6})
    void environment_eachValueChanged_digestChanges(int changed) {
        String[] values = {"1.8.0", "vendor", "os", "\n", "UTF-8", "en_US", "en_US"};
        String before = environment(values).digest();
        values[changed] = values[changed] + "-changed";
        assertThat(environment(values).digest()).isNotEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"codeGenResources", "outputDirectory", "writeIntermediateModel", "writeValidationReport",
                            "projectVersion"})
    void configuration_eachParameterChanged_digestChanges(String parameter) {
        String before = calculatorWith(configuration("g:a:1", resources, output, false, false)).configurationDigest();

        InputsFingerprintCalculator.Configuration changed;
        switch (parameter) {
            case "codeGenResources":
                changed = configuration("g:a:1", temp.resolve("other"), output, false, false);
                break;
            case "outputDirectory":
                changed = configuration("g:a:1", resources, temp.resolve("other"), false, false);
                break;
            case "writeIntermediateModel":
                changed = configuration("g:a:1", resources, output, true, false);
                break;
            case "writeValidationReport":
                changed = configuration("g:a:1", resources, output, false, true);
                break;
            default:
                changed = configuration("g:a:2", resources, output, false, false);
                break;
        }

        assertThat(calculatorWith(changed).configurationDigest()).isNotEqualTo(before);
    }

    @Test
    void configurationDigest_sameParameters_sameValueWithoutFileReads() {
        Path missing = temp.resolve("does-not-exist");
        InputsFingerprintCalculator.Configuration configuration = configuration("g:a:1", missing, missing, false, false);

        assertThat(calculatorWith(configuration).configurationDigest())
            .isEqualTo(calculatorWith(configuration).configurationDigest())
            .matches("[0-9a-f]{64}");
    }

    @Test
    void sessionMemo_sameSessionAndArtifacts_computesClasspathOnce() throws IOException {
        recordRealmStart(LISTING);
        CountingHashing hashing = new CountingHashing(fixedHashing(DIGEST_A, LISTING));

        assertThat(calculator("session-1", hashing).compute().isAvailable()).isTrue();
        assertThat(calculator("session-1", hashing).compute().isAvailable()).isTrue();

        assertThat(hashing.calls.get()).isEqualTo(1);
    }

    @Test
    void sessionMemo_newSession_recomputes() throws IOException {
        recordRealmStart(LISTING);
        CountingHashing hashing = new CountingHashing(fixedHashing(DIGEST_A, LISTING));

        calculator("session-1", hashing).compute();
        calculator("session-2", hashing).compute();

        assertThat(hashing.calls.get()).isEqualTo(2);
    }

    @Test
    void sessionMemo_concurrentCallers_computesClasspathOnce() throws Exception {
        recordRealmStart(LISTING);
        CountingHashing hashing = new CountingHashing(() -> {
            sleep();
            return ClasspathDigest.available(DIGEST_A, LISTING, () -> LISTING);
        });
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                results.add(executor.submit(() -> {
                    start.await();
                    return calculator("session-1", hashing).classpathDigest().digest();
                }));
            }
            start.countDown();
            for (Future<String> result : results) {
                assertThat(result.get(30, TimeUnit.SECONDS)).isEqualTo(DIGEST_A);
            }
        } finally {
            executor.shutdownNow();
        }

        assertThat(hashing.calls.get()).isEqualTo(1);
    }

    @Test
    void sessionMemo_classpathReadFails_unavailableCachedForSession() throws IOException {
        recordRealmStart(LISTING);
        CountingHashing hashing = new CountingHashing(() -> {
            throw new IOException("disk error");
        });

        ComputeResult first = calculator("session-1", hashing).compute();
        ComputeResult second = calculator("session-1", hashing).compute();

        assertThat(first.isAvailable()).isFalse();
        assertThat(first.logWarning()).isTrue();
        assertThat(first.unavailableReason()).isEqualTo("could not read the plugin classpath: java.io.IOException: disk error");
        assertThat(second.unavailableReason()).isEqualTo(first.unavailableReason());
        assertThat(hashing.calls.get()).isEqualTo(1);

        assertThat(calculator("session-2", fixedHashing(DIGEST_A, LISTING)).compute().isAvailable()).isTrue();
    }

    @Test
    void sessionMemo_classpathWalkThrowsUncheckedIOException_unavailableCachedForSession() throws IOException {
        recordRealmStart(LISTING);
        CountingHashing hashing = new CountingHashing(() -> {
            throw new UncheckedIOException(new NoSuchFileException("A.class"));
        });

        ComputeResult first = calculator("session-1", hashing).compute();
        ComputeResult second = calculator("session-1", hashing).compute();

        assertThat(first.unavailableReason()).startsWith("could not read the plugin classpath: ")
                                             .contains("NoSuchFileException");
        assertThat(second.unavailableReason()).isEqualTo(first.unavailableReason());
        assertThat(hashing.calls.get()).isEqualTo(1);
    }

    @Test
    void sessionMemo_classpathHashingThrowsRuntimeException_unavailableCachedForSession() throws IOException {
        recordRealmStart(LISTING);
        CountingHashing hashing = new CountingHashing(() -> {
            throw new IllegalStateException("broken");
        });

        ComputeResult first = calculator("session-1", hashing).compute();
        ComputeResult second = calculator("session-1", hashing).compute();

        assertThat(first.unavailableReason())
            .isEqualTo("unexpected error while hashing the plugin classpath: java.lang.IllegalStateException: broken");
        assertThat(second.unavailableReason()).isEqualTo(first.unavailableReason());
        assertThat(hashing.calls.get()).isEqualTo(1);
    }

    @Test
    void sessionMemo_classpathHashingThrowsError_laterCallersUnavailableWithoutRehash() {
        recordRealmStart(LISTING);
        CountingHashing hashing = new CountingHashing(() -> {
            throw new AssertionError("simulated");
        });

        assertThatThrownBy(() -> calculator("session-1", hashing).classpathDigest()).isInstanceOf(AssertionError.class)
                                                                                     .hasMessage("simulated");
        ClasspathDigest second = calculator("session-1", hashing).classpathDigest();

        assertThat(second.isAvailable()).isFalse();
        assertThat(second.unavailableReason())
            .isEqualTo("an earlier attempt to hash the plugin classpath in this build failed");
        assertThat(hashing.calls.get()).isEqualTo(1);
    }

    @Test
    void sessionMemo_classpathChangedBeforeFirstDigest_fingerprintUnavailable() throws IOException {
        recordRealmStart(Collections.singletonList("/cp/codegen.jar|10|999"));
        PluginRealmState.ClasspathHashing hashing = fixedHashing(DIGEST_A, LISTING);

        ComputeResult first = calculator("session-1", hashing).compute();
        ComputeResult second = calculator("session-1", hashing).compute();
        ComputeResult laterSession = calculator("session-2", hashing).compute();

        String reason = "plugin classpath changed while the plugin was starting; restart the Maven daemon if you use one";
        assertThat(first.unavailableReason()).isEqualTo(reason);
        assertThat(first.logWarning()).isTrue();
        assertThat(second.unavailableReason()).isEqualTo(reason);
        assertThat(second.logWarning()).isFalse();
        assertThat(laterSession.unavailableReason()).isEqualTo(reason);
    }

    @Test
    void sessionMemo_realmStartListingUnreadable_fingerprintUnavailable() throws IOException {
        List<String> unreadable = ClasspathStatListing.takeSafely(() -> {
            throw new UncheckedIOException(new NoSuchFileException("codegen.jar"));
        });
        assertThat(unreadable).hasSize(1);
        assertThat(unreadable.get(0)).startsWith("unreadable|");
        recordRealmStart(unreadable);

        ComputeResult result = calculator("session-1", fixedHashing(DIGEST_A, LISTING)).compute();

        assertThat(result.unavailableReason()).startsWith("plugin classpath changed while the plugin was starting");
        assertThat(state.checkRealm(DIGEST_A, LISTING)).isEqualTo(PluginRealmState.RealmCheck.CHANGED_WHILE_STARTING);
    }

    @Test
    void sessionMemo_realmStartNotRecorded_fingerprintUnavailable() throws IOException {
        ComputeResult result = calculator("session-1", fixedHashing(DIGEST_A, LISTING)).compute();

        assertThat(result.isAvailable()).isFalse();
        assertThat(result.unavailableReason()).startsWith("plugin classpath changed while the plugin was starting");
    }

    @Test
    void recordRealmStart_secondCall_keepsFirstListing() {
        state.recordRealmStart(LISTING);
        state.recordRealmStart(Collections.singletonList("/cp/other.jar|1|1"));

        assertThat(state.checkRealm(DIGEST_A, LISTING)).isEqualTo(PluginRealmState.RealmCheck.MATCHES);
    }

    @Test
    void sessionMemo_classpathUnavailable_cachedForSession() throws IOException {
        Path classes = Files.createDirectories(temp.resolve("classes"));
        write(temp.resolve("outside.class"), "B");
        createSymbolicLinkOrSkip(classes.resolve("B.class"), temp.resolve("outside.class"));
        List<Artifact> artifacts =
            Collections.singletonList(artifact(SDK_GROUP, "codegen", "2.0.0-SNAPSHOT", classes.toFile()));
        recordRealmStart(ClasspathStatListing.takeSafely(artifacts));
        CountingHashing hashing = new CountingHashing(InputsFingerprintCalculator.classpathHashing(artifacts));

        ComputeResult first = calculator("session-1", hashing).compute();
        ComputeResult second = calculator("session-1", hashing).compute();

        assertThat(first.unavailableReason()).startsWith("plugin-classpath contains a symbolic link: ");
        assertThat(first.logWarning()).isFalse();
        assertThat(second.unavailableReason()).isEqualTo(first.unavailableReason());
        assertThat(hashing.calls.get()).isEqualTo(1);
    }

    @Test
    void sessionMemo_classpathChangedUnderSameRealm_fingerprintUnavailable() throws IOException {
        Path jar = writeJar(temp.resolve("codegen.jar"), entries("a/A.class", "A"), 0L);
        List<Artifact> artifacts = Collections.singletonList(artifact(SDK_GROUP, "codegen", "2.0.0", jar.toFile()));
        recordRealmStart(ClasspathStatListing.takeSafely(artifacts));
        PluginRealmState.ClasspathHashing hashing = InputsFingerprintCalculator.classpathHashing(artifacts);
        assertThat(calculator("session-1", hashing).compute().isAvailable()).isTrue();

        replaceJar(jar, entries("a/A.class", "changed"));
        ComputeResult first = calculator("session-2", hashing).compute();
        ComputeResult second = calculator("session-2", hashing).compute();

        String reason = "plugin classes were loaded before the plugin classpath changed; restart the Maven daemon";
        assertThat(first.unavailableReason()).isEqualTo(reason);
        assertThat(first.logWarning()).isTrue();
        assertThat(second.unavailableReason()).isEqualTo(reason);
        assertThat(second.logWarning()).isFalse();
    }

    @Test
    void sessionMemo_sameClasspathInNewSessionSameRealm_available() throws IOException {
        Path jar = writeJar(temp.resolve("codegen.jar"), entries("a/A.class", "A"), 0L);
        List<Artifact> artifacts = Collections.singletonList(artifact(SDK_GROUP, "codegen", "2.0.0", jar.toFile()));
        recordRealmStart(ClasspathStatListing.takeSafely(artifacts));
        PluginRealmState.ClasspathHashing hashing = InputsFingerprintCalculator.classpathHashing(artifacts);

        ComputeResult first = calculator("session-1", hashing).compute();
        ComputeResult second = calculator("session-2", hashing).compute();

        assertThat(first.isAvailable()).isTrue();
        assertThat(second.isAvailable()).isTrue();
        assertThat(second.fingerprint().components()).isEqualTo(first.fingerprint().components());
    }

    @Test
    void claimOutput_sameOwnerTwice_returnsTrue() {
        Path sources = output.resolve("generated-sources").resolve("sdk");
        assertThat(calculator("session-1", fixedHashing(DIGEST_A, LISTING)).claimOutput(sources, "owner-1")).isTrue();
        assertThat(calculator("session-1", fixedHashing(DIGEST_A, LISTING)).claimOutput(sources, "owner-1")).isTrue();
    }

    @Test
    void claimOutput_differentOwnerSameSources_returnsFalse() {
        Path sources = output.resolve("generated-sources").resolve("sdk");
        assertThat(calculator("session-1", fixedHashing(DIGEST_A, LISTING)).claimOutput(sources, "owner-1")).isTrue();
        assertThat(calculator("session-1", fixedHashing(DIGEST_A, LISTING)).claimOutput(sources, "owner-2")).isFalse();
    }

    @Test
    void claimOutput_newSession_returnsTrue() {
        Path sources = output.resolve("generated-sources").resolve("sdk");
        assertThat(calculator("session-1", fixedHashing(DIGEST_A, LISTING)).claimOutput(sources, "owner-1")).isTrue();
        assertThat(calculator("session-2", fixedHashing(DIGEST_A, LISTING)).claimOutput(sources, "owner-2")).isTrue();
    }

    @Test
    void statListing_unchangedClasspath_matchesDisk() throws IOException {
        Path jar = writeJar(temp.resolve("codegen.jar"), entries("a/A.class", "A"), 0L);
        ClasspathDigest digest = InputsFingerprintCalculator.hashClasspath(
            Collections.singletonList(artifact(SDK_GROUP, "codegen", "2.0.0", jar.toFile())));

        assertThat(digest.statListingMatchesDisk()).isTrue();
    }

    @Test
    void statListing_jarRewritten_doesNotMatch() throws IOException {
        Path jar = writeJar(temp.resolve("codegen.jar"), entries("a/A.class", "A"), 0L);
        List<Artifact> artifacts = Collections.singletonList(artifact(SDK_GROUP, "codegen", "2.0.0", jar.toFile()));
        ClasspathStatListing.take(artifacts);
        ClasspathDigest digest = InputsFingerprintCalculator.hashClasspath(artifacts);

        replaceJar(jar, entries("a/A.class", "B"));

        assertThat(digest.statListingMatchesDisk()).isFalse();
    }

    @Test
    void statListing_fileAddedToDirectoryEntry_doesNotMatch() throws IOException {
        Path classes = Files.createDirectories(temp.resolve("classes"));
        write(classes.resolve("A.class"), "A");
        ClasspathDigest digest = InputsFingerprintCalculator.hashClasspath(
            Collections.singletonList(artifact(SDK_GROUP, "codegen", "2.0.0-SNAPSHOT", classes.toFile())));

        write(classes.resolve("B.class"), "B");

        assertThat(digest.statListingMatchesDisk()).isFalse();
    }

    private String resourcesDigest(Path codegenResources) throws IOException {
        PluginRealmState fresh = new PluginRealmState();
        fresh.recordRealmStart(LISTING);
        InputsFingerprintCalculator calculator = new InputsFingerprintCalculator(
            configuration("g:a:1", codegenResources, output, false, false), PluginTestSupport.environment(), fresh,
            "session", fixedHashing(DIGEST_A, LISTING));
        return calculator.compute().fingerprint().components().get(InputsFingerprint.CODEGEN_RESOURCES);
    }

    private static String classpathDigest(Artifact artifact) throws IOException {
        ClasspathDigest digest = InputsFingerprintCalculator.hashClasspath(Collections.singletonList(artifact));
        assertThat(digest.isAvailable()).isTrue();
        return digest.digest();
    }

    private void recordRealmStart(List<String> listing) {
        state.recordRealmStart(listing);
    }

    private InputsFingerprintCalculator calculator(PluginRealmState.ClasspathHashing hashing) {
        return calculator("session-1", hashing);
    }

    private InputsFingerprintCalculator calculator(String sessionKey, PluginRealmState.ClasspathHashing hashing) {
        return new InputsFingerprintCalculator(configuration("g:a:1", resources, output, false, false),
                                               PluginTestSupport.environment(), state, sessionKey, hashing);
    }

    private InputsFingerprintCalculator calculatorWith(InputsFingerprintCalculator.Configuration configuration) {
        return new InputsFingerprintCalculator(configuration, PluginTestSupport.environment(), state, "session-1",
                                               fixedHashing(DIGEST_A, LISTING));
    }

    private InputsFingerprintCalculator.Configuration configuration(String project, Path codegenResources, Path out,
                                                                    boolean writeIntermediateModel,
                                                                    boolean writeValidationReport) {
        return new InputsFingerprintCalculator.Configuration(project, SDK_GROUP + ":codegen-maven-plugin:1",
                                                             codegenResources, out, writeIntermediateModel,
                                                             writeValidationReport, temp.resolve("module"));
    }

    private static InputsFingerprintCalculator.Environment environment(String[] values) {
        return new InputsFingerprintCalculator.Environment(values[0], values[1], values[2], values[3], values[4],
                                                           values[5], values[6]);
    }

    private static PluginRealmState.ClasspathHashing fixedHashing(String digest, List<String> listing) {
        return () -> ClasspathDigest.available(digest, listing, () -> listing);
    }

    private static String repeat(char c) {
        char[] chars = new char[64];
        Arrays.fill(chars, c);
        return new String(chars);
    }

    private static void sleep() {
        try {
            Thread.sleep(50);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class CountingHashing implements PluginRealmState.ClasspathHashing {
        private final PluginRealmState.ClasspathHashing delegate;
        private final AtomicInteger calls = new AtomicInteger();

        private CountingHashing(PluginRealmState.ClasspathHashing delegate) {
            this.delegate = delegate;
        }

        @Override
        public ClasspathDigest hash() throws IOException {
            calls.incrementAndGet();
            return delegate.hash();
        }
    }
}
