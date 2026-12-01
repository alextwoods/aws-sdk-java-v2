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
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.logging.Log;

/**
 * Runs code generation only when its inputs or its previous output changed.
 *
 * <p>On every run it decides between a hit (the fingerprint of the current inputs equals the recorded one and the
 * generated output is unchanged) and a miss. A miss deletes the three generator output directories, generates, and
 * records a new fingerprint. It logs exactly one INFO line saying which happened and why, and registers the generated
 * source roots on every path.
 */
final class IncrementalGeneration {
    static final String FINGERPRINT_DIRECTORY = "codegen-maven-plugin";
    static final String FINGERPRINT_FILE = "generate.fingerprint";

    private final InputsFingerprintCalculator calculator;
    private final GeneratedOutputDirectories outputs;
    private final Path buildDirectory;
    private final Path fingerprintFile;
    private final Log log;

    /**
     * Generates the code. Implemented by {@link ServiceCodeGeneration} in production.
     */
    interface GenerationCallback {
        void run() throws MojoExecutionException;
    }

    /**
     * @param outputDirectory the directory that holds the three generator directories and the fingerprint file.
     * @param buildDirectory {@code ${project.build.directory}}; a miss deletes only inside it.
     */
    IncrementalGeneration(InputsFingerprintCalculator calculator, Path outputDirectory, Path buildDirectory, Log log) {
        this.calculator = calculator;
        this.outputs = new GeneratedOutputDirectories(outputDirectory);
        this.buildDirectory = buildDirectory;
        this.fingerprintFile = outputDirectory.resolve(FINGERPRINT_DIRECTORY).resolve(FINGERPRINT_FILE);
        this.log = log;
    }

    GeneratedOutputDirectories outputs() {
        return outputs;
    }

    Path fingerprintFile() {
        return fingerprintFile;
    }

    void run(boolean forceGenerate, GenerationCallback generation, SourceRootSink sourceRoots)
            throws MojoExecutionException {
        generate(forceGenerate, generation);
        sourceRoots.addCompileSourceRoot(outputs.sources().toFile().getAbsolutePath());
        sourceRoots.addTestCompileSourceRoot(outputs.tests().toFile().getAbsolutePath());
    }

    private void generate(boolean forceGenerate, GenerationCallback generation) throws MojoExecutionException {
        if (!outputs.allUnder(buildDirectory)) {
            log.info("Generating code [reason=output directory is outside ${project.build.directory}; up-to-date check "
                     + "disabled, deletedPreviousOutput=false]");
            generateWithoutCheck(generation);
            return;
        }

        if (!calculator.claimOutput(outputs.sources(), calculator.configurationDigest())) {
            log.warn("Another codegen-maven-plugin:generate configuration in this build writes to " + outputs.sources()
                     + "; generating without the up-to-date check");
            log.info("Generating code [reason=another codegen-maven-plugin:generate configuration in this build writes to "
                     + outputs.sources() + "; up-to-date check disabled, deletedPreviousOutput=false]");
            generateWithoutCheck(generation);
            return;
        }

        InputsFingerprint current = null;
        ClasspathDigest classpathDigest = null;
        String unavailableReason = null;
        try {
            ComputeResult result = calculator.compute();
            if (result.isAvailable()) {
                current = result.fingerprint();
                classpathDigest = result.classpathDigest();
            } else {
                unavailableReason = "inputs fingerprint unavailable (" + result.unavailableReason() + ")";
                if (result.logWarning()) {
                    log.warn("Could not use the codegen up-to-date check: " + result.unavailableReason());
                }
            }
        } catch (IOException | UncheckedIOException e) {
            // The classpath digest was obtained (it never throws) before the codegen-resources hashing failed.
            log.warn("Could not compute the codegen inputs fingerprint; generating without the up-to-date check [cause="
                     + e + "]");
            unavailableReason = "inputs fingerprint unavailable (" + e + ")";
        }

        String missReason = missReason(forceGenerate, unavailableReason, current);
        if (missReason == null) {
            log.info("Generated code is up to date; skipping code generation [fingerprint=" + current.shortId()
                     + ", file=" + calculator.configuration().display(fingerprintFile) + "]");
            return;
        }

        boolean deletedPreviousOutput = outputs.anyExists();
        deletePreviousFingerprint();
        outputs.deleteAll(buildDirectory);
        log.info("Generating code [reason=" + missReason + ", deletedPreviousOutput=" + deletedPreviousOutput
                 + (current == null ? "" : ", fingerprint=" + current.shortId()) + "]");
        generation.run();

        if (current != null && classpathUnchangedSinceDigest(classpathDigest)) {
            recordFingerprint(current);
        }
    }

    /**
     * The reason for a miss, or null for a hit. The first matching reason wins.
     */
    private String missReason(boolean forceGenerate, String unavailableReason, InputsFingerprint current) {
        if (forceGenerate) {
            return "forced by -Dcodegen.forceGenerate=true";
        }
        if (unavailableReason != null) {
            return unavailableReason;
        }
        InputsFingerprint.ReadResult previous = InputsFingerprint.read(fingerprintFile);
        if (previous.isAbsent()) {
            return "no previous fingerprint";
        }
        if (!previous.isPresent()) {
            return "previous fingerprint unreadable (" + previous.unreadableReason() + ")";
        }
        List<String> differing = current.differingComponents(previous.fingerprint());
        if (!differing.isEmpty()) {
            return "inputs changed: " + String.join(", ", differing);
        }
        if (!Files.isDirectory(outputs.sources(), LinkOption.NOFOLLOW_LINKS)) {
            return "generated output missing";
        }
        GeneratedOutputDirectories.OutputScan scan;
        try {
            scan = outputs.scan();
        } catch (IOException | UncheckedIOException e) {
            return "generated output changed (" + e + ")";
        }
        String expected = previous.fingerprint().outputFiles();
        if (!expected.equals(scan.counts())) {
            return "generated output changed (expected " + expected.replace(',', '/') + " files, found "
                   + scan.counts().replace(',', '/') + ")";
        }
        if (!previous.fingerprint().outputListing().equals(scan.listingDigest())) {
            return "generated output changed (files added, removed or modified since the last generation)";
        }
        return null;
    }

    /**
     * Generation without the up-to-date check. The session's classpath digest is still obtained first, so it is never
     * computed for the first time after generator classes have loaded.
     */
    private void generateWithoutCheck(GenerationCallback generation) throws MojoExecutionException {
        calculator.classpathDigest();
        generation.run();
    }

    private void deletePreviousFingerprint() throws MojoExecutionException {
        if (Files.isDirectory(fingerprintFile, LinkOption.NOFOLLOW_LINKS)) {
            // The reader never accepts a directory, and writing onto it fails with a warning.
            return;
        }
        try {
            Files.deleteIfExists(fingerprintFile);
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to delete " + fingerprintFile + "; run mvn clean", e);
        }
    }

    /**
     * The stat re-check: whether every plugin classpath file still has the size and modification time it had when the
     * session digest was taken. If not, this module may have generated with classes loaded from different content.
     */
    private boolean classpathUnchangedSinceDigest(ClasspathDigest classpathDigest) {
        try {
            if (classpathDigest.statListingMatchesDisk()) {
                return true;
            }
            log.warn("Not recording the codegen fingerprint: inputs fingerprint unavailable (plugin classpath changed "
                     + "during generation); the next build will regenerate");
        } catch (IOException | UncheckedIOException e) {
            log.warn("Not recording the codegen fingerprint: inputs fingerprint unavailable (" + e
                     + "); the next build will regenerate");
        }
        return false;
    }

    private void recordFingerprint(InputsFingerprint current) {
        try {
            current.withOutput(outputs.scan()).write(fingerprintFile);
        } catch (IOException | UncheckedIOException e) {
            log.warn("Could not record the codegen fingerprint in " + calculator.configuration().display(fingerprintFile)
                     + " [cause=" + e + "]; the next build will regenerate");
        }
    }
}
