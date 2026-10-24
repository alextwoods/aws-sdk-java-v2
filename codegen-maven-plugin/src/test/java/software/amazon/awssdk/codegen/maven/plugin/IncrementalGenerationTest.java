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
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.assumeReadOnlyDirectoryPreventsDelete;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.createSymbolicLinkOrSkip;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.entries;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.makeReadOnly;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.makeWritable;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.read;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.replaceJar;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.touch;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.write;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.writeJar;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.plugin.MojoExecutionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class IncrementalGenerationTest {
    private static final String SPI_FILE = "META-INF/services/software.amazon.awssdk.core.warmup.SdkWarmUpProvider";
    private static final String DIGEST = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @TempDir
    Path temp;

    private Path module;
    private Path target;
    private Path resources;
    private Path jar;
    private List<Artifact> artifacts;
    private PluginTestSupport.RecordingLog log;
    private PluginTestSupport.RecordingSink sink;
    private FakeGeneration generation;
    private PluginRealmState state;
    private String session;
    private int builds;

    enum GenerationPath {
        HIT, MISS, UNAVAILABLE, OUTSIDE_BUILD_DIRECTORY, SAME_OUTPUT_GUARD
    }

    @BeforeEach
    void setUp() throws IOException {
        module = Files.createDirectories(temp.resolve("module"));
        target = module.resolve("target");
        resources = Files.createDirectories(module.resolve("codegen-resources"));
        write(resources.resolve("service-2.json"), "{\"model\":1}");
        jar = writeJar(temp.resolve("cp").resolve("codegen.jar"), entries("a/A.class", "A"), 0L);
        artifacts = ClasspathStatListing.classpathArtifacts(
            Collections.singletonList(artifact(SDK_GROUP, "codegen", "2.0.0-SNAPSHOT", jar.toFile())));
        log = new PluginTestSupport.RecordingLog();
        generation = new FakeGeneration(target);
    }

    @Test
    void run_cleanTree_generatesDeletesNothingAndWritesFingerprint() throws Exception {
        newBuild();
        run();

        assertThat(generation.runs).isEqualTo(1);
        assertThat(log.info()).singleElement().asString()
                              .startsWith("Generating code [reason=no previous fingerprint, deletedPreviousOutput=false, "
                                          + "fingerprint=");
        assertThat(fingerprintFile()).isRegularFile();
        assertThat(log.warnings()).isEmpty();
    }

    @Test
    void run_unchangedInputs_skipsGenerationAndLeavesFileTimestampsUnchanged() throws Exception {
        newBuild();
        run();
        Map<String, FileTime> before = generatedFileTimes();

        newBuild();
        run();

        assertThat(generation.runs).isEqualTo(1);
        assertThat(log.info()).singleElement().asString()
                              .matches("Generated code is up to date; skipping code generation \\[fingerprint=[0-9a-f]{12}, "
                                       + "file=target/codegen-maven-plugin/generate.fingerprint]");
        assertThat(generatedFileTimes()).isEqualTo(before);
        assertThat(sink.compileRoots).containsExactly(outputs().sources().toFile().getAbsolutePath());
        assertThat(sink.testCompileRoots).containsExactly(outputs().tests().toFile().getAbsolutePath());
    }

    @ParameterizedTest
    @EnumSource(GenerationPath.class)
    void run_everyPath_registersBothSourceRoots(GenerationPath path) throws Exception {
        Path output = runOnPath(path, generation);

        GeneratedOutputDirectories expected = new GeneratedOutputDirectories(output);
        assertThat(sink.compileRoots).containsExactly(expected.sources().toFile().getAbsolutePath());
        assertThat(sink.testCompileRoots).containsExactly(expected.tests().toFile().getAbsolutePath());
    }

    @Test
    void run_changedInputs_deletesOnlyTheThreeGeneratorDirectoriesThenRegenerates() throws Exception {
        newBuild();
        run();
        write(resources.resolve("service-2.json"), "{\"model\":2}");
        for (Path directory : outputs().all()) {
            write(directory.resolve("Stale.java"), "stale");
        }
        write(target.resolve("classes").resolve("Kept.class"), "kept");
        write(target.resolve("other").resolve("kept.txt"), "kept");

        newBuild();
        run();

        assertThat(log.info()).singleElement().asString()
                              .startsWith("Generating code [reason=inputs changed: codegen-resources, "
                                          + "deletedPreviousOutput=true, fingerprint=");
        for (Path directory : outputs().all()) {
            assertThat(directory.resolve("Stale.java")).doesNotExist();
        }
        assertThat(target.resolve("classes").resolve("Kept.class")).exists();
        assertThat(target.resolve("other").resolve("kept.txt")).exists();
        assertThat(outputs().sources().resolve("a/A.java")).exists();
        assertThat(generation.runs).isEqualTo(2);
    }

    @Test
    void run_forceGenerate_regenerates() throws Exception {
        newBuild();
        run();
        newBuild();
        generationFor(target, target, false, realHashing()).run(true, generation, sink);

        assertThat(generation.runs).isEqualTo(2);
        assertThat(log.info()).singleElement().asString()
                              .startsWith("Generating code [reason=forced by -Dcodegen.forceGenerate=true, "
                                          + "deletedPreviousOutput=true");
        assertThat(fingerprintFile()).isRegularFile();
    }

    @Test
    void run_corruptFingerprint_regenerates() throws Exception {
        newBuild();
        run();
        write(fingerprintFile(), "garbage");

        newBuild();
        run();

        assertThat(generation.runs).isEqualTo(2);
        assertThat(log.info()).singleElement().asString()
                              .startsWith("Generating code [reason=previous fingerprint unreadable (malformed line)");
        assertThat(InputsFingerprint.read(fingerprintFile()).isPresent()).isTrue();
    }

    @Test
    void run_generatedFileDeleted_regenerates() throws Exception {
        newBuild();
        run();
        Files.delete(outputs().tests().resolve("T.java"));

        newBuild();
        run();

        assertThat(generation.runs).isEqualTo(2);
        assertThat(log.info()).singleElement().asString()
                              .startsWith("Generating code [reason=generated output changed (expected 2/1/1 files, "
                                          + "found 2/0/1)");
        assertThat(outputs().tests().resolve("T.java")).exists();
    }

    @Test
    void run_generatedResourceDeleted_regenerates() throws Exception {
        newBuild();
        run();
        Files.delete(outputs().resources().resolve(SPI_FILE));

        newBuild();
        run();

        assertThat(log.info()).singleElement().asString()
                              .startsWith("Generating code [reason=generated output changed (expected 2/1/1 files, "
                                          + "found 2/1/0)");
        assertThat(outputs().resources().resolve(SPI_FILE)).exists();
    }

    @Test
    void run_versionPropertiesAddedAfterGeneration_stillHits() throws Exception {
        newBuild();
        run();
        write(versionProperties(), "version=1");

        newBuild();
        run();

        assertThat(generation.runs).isEqualTo(1);
        assertThat(log.info()).singleElement().asString().startsWith("Generated code is up to date");
    }

    @Test
    void run_versionPropertiesRewrittenAfterGeneration_stillHits() throws Exception {
        write(versionProperties(), "version=1");
        newBuild();
        run();
        write(versionProperties(), "version=1 rewritten");
        touch(versionProperties());

        newBuild();
        run();

        assertThat(generation.runs).isEqualTo(1);
        assertThat(log.info()).singleElement().asString().startsWith("Generated code is up to date");
    }

    @Test
    void run_generatedFileEdited_regenerates() throws Exception {
        newBuild();
        run();
        Path file = outputs().sources().resolve("a/A.java");
        String generated = read(file);
        write(file, generated + "// edited\n");

        newBuild();
        run();

        assertThat(log.info()).singleElement().asString()
                              .startsWith("Generating code [reason=generated output changed (files added, removed or "
                                          + "modified since the last generation)");
        assertThat(read(file)).isEqualTo(generated);
    }

    @Test
    void run_generatedFileTouched_regenerates() throws Exception {
        newBuild();
        run();
        touch(outputs().sources().resolve("b/B.java"));

        newBuild();
        run();

        assertThat(generation.runs).isEqualTo(2);
        assertThat(log.info()).singleElement().asString()
                              .startsWith("Generating code [reason=generated output changed (files added, removed or "
                                          + "modified since the last generation)");
    }

    @Test
    void run_symlinkInCodegenResources_bothRunsGenerate() throws Exception {
        write(temp.resolve("outside.config"), "{}");
        createSymbolicLinkOrSkip(resources.resolve("customization.config"), temp.resolve("outside.config"));

        newBuild();
        run();
        newBuild();
        run();

        assertThat(generation.runs).isEqualTo(2);
        assertThat(fingerprintFile()).doesNotExist();
        assertThat(log.info()).singleElement().asString()
                              .isEqualTo("Generating code [reason=inputs fingerprint unavailable (codegen-resources contains "
                                         + "a symbolic link: codegen-resources/customization.config), "
                                         + "deletedPreviousOutput=true]");
        assertThat(log.warnings()).isEmpty();
    }

    @Test
    void run_previousFingerprintCannotBeDeleted_failsWithCleanHint() throws Exception {
        assumeReadOnlyDirectoryPreventsDelete(temp);
        newBuild();
        run();
        write(resources.resolve("service-2.json"), "{\"model\":2}");
        Path fingerprintDirectory = fingerprintFile().getParent();
        makeReadOnly(fingerprintDirectory);
        try {
            newBuild();
            assertThatThrownBy(this::run).isInstanceOf(MojoExecutionException.class)
                                         .hasMessageStartingWith("Failed to delete ")
                                         .hasMessageEndingWith("; run mvn clean");
        } finally {
            makeWritable(fingerprintDirectory);
        }
        assertThat(generation.runs).isEqualTo(1);
    }

    @Test
    void run_noFingerprintButOutputExists_deletesAndRegenerates() throws Exception {
        write(outputs().sources().resolve("old/Old.java"), "old");

        newBuild();
        run();

        assertThat(log.info()).singleElement().asString()
                              .startsWith("Generating code [reason=no previous fingerprint, deletedPreviousOutput=true");
        assertThat(outputs().sources().resolve("old/Old.java")).doesNotExist();
        assertThat(fingerprintFile()).isRegularFile();
    }

    @Test
    void run_generationThrows_leavesNoFingerprintAndNextRunRegenerates() throws Exception {
        newBuild();
        run();
        write(resources.resolve("service-2.json"), "{\"model\":2}");

        newBuild();
        assertThatThrownBy(() -> generationFor(target, target, false, realHashing()).run(false, () -> {
            throw new MojoExecutionException("generation failed");
        }, sink)).hasMessage("generation failed");
        assertThat(fingerprintFile()).doesNotExist();

        newBuild();
        run();
        assertThat(log.info()).singleElement().asString()
                              .startsWith("Generating code [reason=no previous fingerprint");
        assertThat(fingerprintFile()).isRegularFile();
    }

    @Test
    void run_fingerprintUnavailable_generatesAndWritesNoFingerprint() throws Exception {
        newBuild();
        generationFor(target, target, false, () -> {
            throw new IOException("disk error");
        }).run(false, generation, sink);

        assertThat(generation.runs).isEqualTo(1);
        assertThat(fingerprintFile()).doesNotExist();
        assertThat(log.warnings()).containsExactly(
            "Could not use the codegen up-to-date check: could not read the plugin classpath: java.io.IOException: disk error");
        assertThat(log.info()).singleElement().asString()
                              .isEqualTo("Generating code [reason=inputs fingerprint unavailable (could not read the plugin "
                                         + "classpath: java.io.IOException: disk error), deletedPreviousOutput=false]");
    }

    @Test
    void run_fingerprintWriteFails_logsWarningAndSucceeds() throws Exception {
        write(fingerprintFile().resolve("keep"), "keep");

        newBuild();
        run();

        assertThat(log.info()).singleElement().asString()
                              .startsWith("Generating code [reason=previous fingerprint unreadable (not a regular file)");
        assertThat(log.warnings()).singleElement().asString()
                                  .startsWith("Could not record the codegen fingerprint in "
                                              + "target/codegen-maven-plugin/generate.fingerprint [cause=")
                                  .endsWith("; the next build will regenerate");
        assertThat(outputs().sources().resolve("a/A.java")).exists();
        assertThat(fingerprintFile().resolve("keep")).exists();
    }

    @Test
    void run_secondExecutionDifferentConfigurationSameOutputInSession_generatesWithoutCheckOrDelete() throws Exception {
        newBuild();
        run();
        FakeGeneration other = new FakeGeneration(target, "extra/E.java");

        log.clear();
        generationFor(target, target, true, realHashing()).run(false, other, sink);

        assertThat(log.warnings()).containsExactly(
            "Another codegen-maven-plugin:generate configuration in this build writes to " + outputs().sources()
            + "; generating without the up-to-date check");
        assertThat(log.info()).containsExactly(
            "Generating code [reason=another codegen-maven-plugin:generate configuration in this build writes to "
            + outputs().sources() + "; up-to-date check disabled, deletedPreviousOutput=false]");
        assertThat(outputs().sources().resolve("a/A.java")).exists();
        assertThat(outputs().sources().resolve("extra/E.java")).exists();
        assertThat(other.runs).isEqualTo(1);
    }

    @Test
    void run_sameExecutionTwiceInSession_secondRunHits() throws Exception {
        newBuild();
        run();
        log.clear();

        run();

        assertThat(generation.runs).isEqualTo(1);
        assertThat(log.info()).singleElement().asString().startsWith("Generated code is up to date");
        assertThat(log.warnings()).isEmpty();
    }

    @Test
    void run_outputDirectoryOutsideBuildDirectory_neverDeletes() throws Exception {
        Path outside = temp.resolve("outside");
        newBuild();
        generationFor(outside, temp, false, realHashing()).run(false, new FakeGeneration(outside), sink);
        Path fingerprint = outside.resolve("codegen-maven-plugin").resolve("generate.fingerprint");
        byte[] fingerprintBytes = Files.readAllBytes(fingerprint);
        FileTime fingerprintTime = Files.getLastModifiedTime(fingerprint);
        GeneratedOutputDirectories outsideOutputs = new GeneratedOutputDirectories(outside);
        for (Path directory : outsideOutputs.all()) {
            write(directory.resolve("Planted.java"), "planted");
        }
        FakeGeneration outsideGeneration = new FakeGeneration(outside);

        newBuild();
        generationFor(outside, target, false, realHashing()).run(false, outsideGeneration, sink);

        assertThat(outsideGeneration.runs).isEqualTo(1);
        for (Path directory : outsideOutputs.all()) {
            assertThat(directory.resolve("Planted.java")).exists();
        }
        assertThat(Files.readAllBytes(fingerprint)).isEqualTo(fingerprintBytes);
        assertThat(Files.getLastModifiedTime(fingerprint)).isEqualTo(fingerprintTime);
        assertThat(log.info()).containsExactly("Generating code [reason=output directory is outside "
                                               + "${project.build.directory}; up-to-date check disabled, "
                                               + "deletedPreviousOutput=false]");
    }

    @ParameterizedTest
    @EnumSource(value = GenerationPath.class, names = {"MISS", "OUTSIDE_BUILD_DIRECTORY", "SAME_OUTPUT_GUARD"})
    void run_everyGeneratingPath_computesSessionDigestBeforeCallback(GenerationPath path) throws Exception {
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        FakeGeneration recording = new FakeGeneration(target) {
            @Override
            public void run() throws MojoExecutionException {
                events.add("generate");
                super.run();
            }
        };
        PluginRealmState.ClasspathHashing real = realHashing();
        PluginRealmState.ClasspathHashing hashing = () -> {
            events.add("digest");
            return real.hash();
        };

        newBuild();
        switch (path) {
            case MISS:
                generationFor(target, target, false, hashing).run(false, recording, sink);
                break;
            case OUTSIDE_BUILD_DIRECTORY:
                generationFor(temp.resolve("outside"), target, false, hashing).run(false, recording, sink);
                break;
            default:
                generationFor(target, target, true, hashing).calculatorClaims(outputs().sources());
                generationFor(target, target, false, hashing).run(false, recording, sink);
                break;
        }

        assertThat(events).containsExactly("digest", "generate");
    }

    @Test
    void run_classpathChangesDuringGeneration_writesNoFingerprint() throws Exception {
        FakeGeneration rewritesJar = new FakeGeneration(target) {
            @Override
            public void run() throws MojoExecutionException {
                super.run();
                try {
                    replaceJar(jar, entries("a/A.class", "changed"));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        };

        newBuild();
        generationFor(target, target, false, realHashing()).run(false, rewritesJar, sink);

        assertThat(fingerprintFile()).doesNotExist();
        assertThat(log.warnings()).containsExactly(
            "Not recording the codegen fingerprint: inputs fingerprint unavailable (plugin classpath changed during "
            + "generation); the next build will regenerate");

        newBuild();
        run();
        assertThat(log.info()).singleElement().asString().startsWith("Generating code [reason=no previous fingerprint");
        assertThat(fingerprintFile()).isRegularFile();
    }

    @Test
    void run_statRecheckThrowsUncheckedIOException_succeedsWithoutFingerprint() throws Exception {
        assertStatRecheckFailureSucceedsWithoutFingerprint(() -> {
            throw new UncheckedIOException(new NoSuchFileException("codegen.jar"));
        }, "NoSuchFileException");
    }

    @Test
    void run_statRecheckThrowsIOException_succeedsWithoutFingerprint() throws Exception {
        assertStatRecheckFailureSucceedsWithoutFingerprint(() -> {
            throw new IOException("stat failed");
        }, "stat failed");
    }

    private void assertStatRecheckFailureSucceedsWithoutFingerprint(ClasspathStatListing.Lister failingRecheck,
                                                                    String expectedCause) throws Exception {
        List<String> listing = Collections.singletonList("codegen.jar|1|1");
        PluginRealmState.ClasspathHashing hashing = () -> ClasspathDigest.available(DIGEST, listing, failingRecheck);

        newBuild(listing);
        generationFor(target, target, false, hashing).run(false, generation, sink);

        assertThat(generation.runs).isEqualTo(1);
        assertThat(outputs().sources().resolve("a/A.java")).exists();
        assertThat(fingerprintFile()).doesNotExist();
        assertThat(log.warnings()).singleElement().asString()
                                  .startsWith("Not recording the codegen fingerprint: inputs fingerprint unavailable (")
                                  .contains(expectedCause)
                                  .endsWith("); the next build will regenerate");
    }

    @Test
    void run_realmGuardFires_generatesWritesNoFingerprintAndWarnsOnce() throws Exception {
        Path otherTarget = temp.resolve("module2").resolve("target");
        newBuild(Collections.singletonList("listing taken before the jar changed"));

        generationFor(target, target, false, realHashing()).run(false, generation, sink);
        FakeGeneration otherGeneration = new FakeGeneration(otherTarget);
        generationFor(otherTarget, otherTarget, false, realHashing()).run(false, otherGeneration, sink);

        assertThat(generation.runs).isEqualTo(1);
        assertThat(otherGeneration.runs).isEqualTo(1);
        assertThat(fingerprintFile()).doesNotExist();
        assertThat(otherTarget.resolve("codegen-maven-plugin").resolve("generate.fingerprint")).doesNotExist();
        assertThat(log.warnings()).containsExactly(
            "Could not use the codegen up-to-date check: plugin classpath changed while the plugin was starting; restart "
            + "the Maven daemon if you use one");
        assertThat(log.info()).hasSize(2)
                              .allSatisfy(line -> assertThat(line).startsWith(
                                  "Generating code [reason=inputs fingerprint unavailable (plugin classpath changed while "
                                  + "the plugin was starting"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "hit|Generated code is up to date; skipping code generation [fingerprint=",
        "forced|Generating code [reason=forced by -Dcodegen.forceGenerate=true, deletedPreviousOutput=true, fingerprint=",
        "no-previous|Generating code [reason=no previous fingerprint, deletedPreviousOutput=false, fingerprint=",
        "unreadable|Generating code [reason=previous fingerprint unreadable (malformed line), deletedPreviousOutput=true, ",
        "inputs-changed|Generating code [reason=inputs changed: codegen-resources, deletedPreviousOutput=true, fingerprint=",
        "output-missing|Generating code [reason=generated output missing, deletedPreviousOutput=true, fingerprint=",
        "output-counts|Generating code [reason=generated output changed (expected 2/1/1 files, found 2/0/1), ",
        "output-listing|Generating code [reason=generated output changed (files added, removed or modified since the last "
        + "generation), deletedPreviousOutput=true, fingerprint=",
        "unavailable|Generating code [reason=inputs fingerprint unavailable (could not read the plugin classpath: ",
        "outside|Generating code [reason=output directory is outside ${project.build.directory}; up-to-date check disabled, "
        + "deletedPreviousOutput=false]",
        "guard|Generating code [reason=another codegen-maven-plugin:generate configuration in this build writes to "
    })
    void run_hitAndMiss_logExactlyOneInfoLineWithReason(String scenario, String expectedPrefix) throws Exception {
        boolean force = false;
        PluginRealmState.ClasspathHashing hashing = realHashing();
        Path output = target;
        if (!scenario.equals("no-previous") && !scenario.equals("outside") && !scenario.equals("unavailable")) {
            newBuild();
            run();
        }
        newBuild();
        switch (scenario) {
            case "forced":
                force = true;
                break;
            case "unreadable":
                write(fingerprintFile(), "garbage");
                break;
            case "inputs-changed":
                write(resources.resolve("service-2.json"), "{\"model\":2}");
                break;
            case "output-missing":
                GeneratedOutputDirectories.deleteRecursively(outputs().sources());
                break;
            case "output-counts":
                Files.delete(outputs().tests().resolve("T.java"));
                break;
            case "output-listing":
                touch(outputs().sources().resolve("a/A.java"));
                break;
            case "unavailable":
                hashing = () -> {
                    throw new IOException("disk error");
                };
                break;
            case "outside":
                output = temp.resolve("outside");
                break;
            case "guard":
                generationFor(target, target, true, hashing).calculatorClaims(outputs().sources());
                break;
            default:
                break;
        }
        log.clear();

        generationFor(output, target, false, hashing).run(force, new FakeGeneration(output), sink);

        assertThat(log.info()).singleElement().asString().startsWith(expectedPrefix);
    }

    private Path runOnPath(GenerationPath path, FakeGeneration callback) throws Exception {
        switch (path) {
            case HIT:
                newBuild();
                run();
                newBuild();
                run();
                assertThat(log.info()).singleElement().asString().startsWith("Generated code is up to date");
                return target;
            case MISS:
                newBuild();
                run();
                return target;
            case UNAVAILABLE:
                newBuild();
                generationFor(target, target, false, () -> {
                    throw new IOException("disk error");
                }).run(false, callback, sink);
                return target;
            case OUTSIDE_BUILD_DIRECTORY:
                Path outside = temp.resolve("outside");
                newBuild();
                generationFor(outside, target, false, realHashing()).run(false, new FakeGeneration(outside), sink);
                return outside;
            default:
                newBuild();
                generationFor(target, target, true, realHashing()).calculatorClaims(outputs().sources());
                run();
                assertThat(log.warnings()).hasSize(1);
                return target;
        }
    }

    /**
     * Starts a new build in a new JVM: a fresh plugin realm state with the realm-start listing recorded, as
     * {@link GenerationMojo#execute()} does first, and a new session.
     */
    private void newBuild() {
        newBuild(ClasspathStatListing.takeSafely(artifacts));
    }

    private void newBuild(List<String> realmStartListing) {
        state = new PluginRealmState();
        state.recordRealmStart(realmStartListing);
        session = "build-" + ++builds;
        log.clear();
        sink = new PluginTestSupport.RecordingSink();
    }

    private void run() throws MojoExecutionException {
        generationFor(target, target, false, realHashing()).run(false, generation, sink);
    }

    private PluginRealmState.ClasspathHashing realHashing() {
        return InputsFingerprintCalculator.classpathHashing(artifacts);
    }

    private Execution generationFor(Path output, Path buildDirectory, boolean writeIntermediateModel,
                                    PluginRealmState.ClasspathHashing hashing) {
        InputsFingerprintCalculator.Configuration configuration = new InputsFingerprintCalculator.Configuration(
            "g:module:1", SDK_GROUP + ":codegen-maven-plugin:1", resources, output, writeIntermediateModel, false, module);
        InputsFingerprintCalculator calculator =
            new InputsFingerprintCalculator(configuration, PluginTestSupport.environment(), state, session, hashing);
        return new Execution(calculator, new IncrementalGeneration(calculator, output, buildDirectory, log));
    }

    private GeneratedOutputDirectories outputs() {
        return new GeneratedOutputDirectories(target);
    }

    private Path fingerprintFile() {
        return target.resolve("codegen-maven-plugin").resolve("generate.fingerprint");
    }

    private Path versionProperties() {
        return outputs().resources().resolve("META-INF/software.amazon.awssdk/module/version.properties");
    }

    private Map<String, FileTime> generatedFileTimes() throws IOException {
        Map<String, FileTime> times = new TreeMap<>();
        for (Path directory : outputs().all()) {
            try (Stream<Path> files = Files.walk(directory)) {
                for (Path file : files.filter(Files::isRegularFile).collect(Collectors.toList())) {
                    times.put(file.toString(), Files.getLastModifiedTime(file));
                }
            }
        }
        return times;
    }

    private static final class Execution {
        private final InputsFingerprintCalculator calculator;
        private final IncrementalGeneration incremental;

        private Execution(InputsFingerprintCalculator calculator, IncrementalGeneration incremental) {
            this.calculator = calculator;
            this.incremental = incremental;
        }

        void run(boolean force, IncrementalGeneration.GenerationCallback callback, SourceRootSink sink)
                throws MojoExecutionException {
            incremental.run(force, callback, sink);
        }

        /** Claims the output for this execution's configuration without running it. */
        void calculatorClaims(Path sources) {
            assertThat(calculator.claimOutput(sources, calculator.configurationDigest())).isTrue();
        }
    }

    /**
     * Writes two sources, one test and the warm-up SPI file, like the generator's three output directories.
     */
    private static class FakeGeneration implements IncrementalGeneration.GenerationCallback {
        private final GeneratedOutputDirectories outputs;
        private final String extraSource;
        private int runs;

        FakeGeneration(Path output) {
            this(output, null);
        }

        FakeGeneration(Path output, String extraSource) {
            this.outputs = new GeneratedOutputDirectories(output);
            this.extraSource = extraSource;
        }

        @Override
        public void run() throws MojoExecutionException {
            runs++;
            try {
                if (extraSource != null) {
                    write(outputs.sources().resolve(extraSource), "class Extra");
                    return;
                }
                write(outputs.sources().resolve("a/A.java"), "class A");
                write(outputs.sources().resolve("b/B.java"), "class B");
                write(outputs.tests().resolve("T.java"), "class T");
                write(outputs.resources().resolve(SPI_FILE), "x.Provider");
            } catch (IOException e) {
                throw new MojoExecutionException("fake generation failed", e);
            }
        }
    }
}
