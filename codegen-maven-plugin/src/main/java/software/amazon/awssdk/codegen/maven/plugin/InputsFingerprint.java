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
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The inputs of one code generation (four component digests) and, once generation finished, the state of its output
 * (file counts and a listing digest). Stored in {@code target/codegen-maven-plugin/generate.fingerprint}.
 */
final class InputsFingerprint {
    static final String CONFIGURATION = "configuration";
    static final String ENVIRONMENT = "environment";
    static final String CODEGEN_RESOURCES = "codegen-resources";
    static final String PLUGIN_CLASSPATH = "plugin-classpath";
    static final List<String> COMPONENTS =
        Collections.unmodifiableList(Arrays.asList(CONFIGURATION, ENVIRONMENT, CODEGEN_RESOURCES, PLUGIN_CLASSPATH));

    static final String HEADER = "# Inputs of codegen-maven-plugin:generate. Delete this file or pass "
                                 + "-Dcodegen.forceGenerate=true to force generation.";

    private static final String FORMAT = "format";
    private static final String FORMAT_VERSION = "1";
    private static final String OUTPUT_FILES = "output-files";
    private static final String OUTPUT_LISTING = "output-listing";
    private static final List<String> KEYS = Collections.unmodifiableList(
        Arrays.asList(FORMAT, CONFIGURATION, ENVIRONMENT, CODEGEN_RESOURCES, PLUGIN_CLASSPATH, OUTPUT_FILES, OUTPUT_LISTING));
    private static final long MAX_SIZE = 64 * 1024;
    private static final Pattern HEX_64 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern OUTPUT_FILES_VALUE = Pattern.compile("[0-9]{1,9},[0-9]{1,9},[0-9]{1,9}");

    private final Map<String, String> components;
    private final String outputFiles;
    private final String outputListing;

    /**
     * @param components the digest of each of {@link #COMPONENTS}.
     */
    InputsFingerprint(Map<String, String> components) {
        this(components, null, null);
    }

    private InputsFingerprint(Map<String, String> components, String outputFiles, String outputListing) {
        Map<String, String> ordered = new LinkedHashMap<>();
        for (String name : COMPONENTS) {
            String value = components.get(name);
            if (value == null) {
                throw new IllegalArgumentException("Missing fingerprint component " + name);
            }
            ordered.put(name, value);
        }
        this.components = Collections.unmodifiableMap(ordered);
        this.outputFiles = outputFiles;
        this.outputListing = outputListing;
    }

    /**
     * This fingerprint with the given output state recorded.
     */
    InputsFingerprint withOutput(GeneratedOutputDirectories.OutputScan scan) {
        return new InputsFingerprint(components, scan.counts(), scan.listingDigest());
    }

    Map<String, String> components() {
        return components;
    }

    /** The recorded file counts, {@code sources,tests,resources}. */
    String outputFiles() {
        return outputFiles;
    }

    String outputListing() {
        return outputListing;
    }

    /**
     * The first 12 hex characters of the SHA-256 over the four input component lines.
     */
    String shortId() {
        StringBuilder lines = new StringBuilder();
        components.forEach((name, value) -> lines.append(name).append('=').append(value).append('\n'));
        return FramedDigest.sha256Hex(lines.toString()).substring(0, 12);
    }

    /**
     * The names of the input components whose digests differ from {@code other}'s, in the fixed component order.
     */
    List<String> differingComponents(InputsFingerprint other) {
        List<String> differing = new ArrayList<>();
        for (String name : COMPONENTS) {
            if (!components.get(name).equals(other.components.get(name))) {
                differing.add(name);
            }
        }
        return differing;
    }

    /**
     * Writes the fingerprint to {@code file} through a temporary file in the same directory and an atomic move.
     */
    void write(Path file) throws IOException {
        if (outputFiles == null) {
            throw new IllegalStateException("The output state must be recorded before the fingerprint is written");
        }
        StringBuilder content = new StringBuilder();
        content.append(HEADER).append('\n');
        content.append(FORMAT).append('=').append(FORMAT_VERSION).append('\n');
        components.forEach((name, value) -> content.append(name).append('=').append(value).append('\n'));
        content.append(OUTPUT_FILES).append('=').append(outputFiles).append('\n');
        content.append(OUTPUT_LISTING).append('=').append(outputListing).append('\n');

        Path absolute = file.toAbsolutePath();
        Path parent = absolute.getParent();
        if (parent == null) {
            throw new IOException("The fingerprint file has no parent directory: " + absolute);
        }
        Files.createDirectories(parent);
        Path tmp = parent.resolve(String.valueOf(absolute.getFileName()) + ".tmp");
        try (OutputStream out = Files.newOutputStream(tmp)) {
            out.write(content.toString().getBytes(StandardCharsets.UTF_8));
        }
        try {
            Files.move(tmp, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, absolute, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Reads a fingerprint file. Never throws: every problem is reported as {@link ReadResult#unreadable(String)}.
     */
    static ReadResult read(Path file) {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            return ReadResult.absent();
        } catch (IOException e) {
            return ReadResult.unreadable(e.toString());
        }
        if (!attributes.isRegularFile()) {
            return ReadResult.unreadable("not a regular file");
        }
        if (attributes.size() > MAX_SIZE) {
            return ReadResult.unreadable("larger than " + MAX_SIZE + " bytes");
        }
        String content;
        try {
            content = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return ReadResult.unreadable(e.toString());
        }
        return parse(content);
    }

    private static ReadResult parse(String content) {
        String body = content.endsWith("\n") ? content.substring(0, content.length() - 1) : content;
        Map<String, String> values = new HashMap<>();
        for (String line : body.split("\n", -1)) {
            if (line.startsWith("#")) {
                continue;
            }
            int separator = line.indexOf('=');
            if (separator <= 0) {
                return ReadResult.unreadable("malformed line");
            }
            String key = line.substring(0, separator);
            if (!KEYS.contains(key)) {
                return ReadResult.unreadable("unknown key " + key);
            }
            if (values.put(key, line.substring(separator + 1)) != null) {
                return ReadResult.unreadable("duplicate key " + key);
            }
        }
        for (String key : KEYS) {
            if (!values.containsKey(key)) {
                return ReadResult.unreadable("missing key " + key);
            }
        }
        if (!FORMAT_VERSION.equals(values.get(FORMAT))) {
            return ReadResult.unreadable("unsupported format " + values.get(FORMAT));
        }
        for (String key : Arrays.asList(CONFIGURATION, ENVIRONMENT, CODEGEN_RESOURCES, PLUGIN_CLASSPATH, OUTPUT_LISTING)) {
            if (!HEX_64.matcher(values.get(key)).matches()) {
                return ReadResult.unreadable("invalid value for " + key);
            }
        }
        if (!OUTPUT_FILES_VALUE.matcher(values.get(OUTPUT_FILES)).matches()) {
            return ReadResult.unreadable("invalid value for " + OUTPUT_FILES);
        }
        Map<String, String> components = new HashMap<>();
        for (String name : COMPONENTS) {
            components.put(name, values.get(name));
        }
        return ReadResult.present(new InputsFingerprint(components, values.get(OUTPUT_FILES), values.get(OUTPUT_LISTING)));
    }

    /**
     * The result of {@link #read(Path)}: present, absent, or unreadable with a reason.
     */
    static final class ReadResult {
        private final InputsFingerprint fingerprint;
        private final String unreadableReason;

        private ReadResult(InputsFingerprint fingerprint, String unreadableReason) {
            this.fingerprint = fingerprint;
            this.unreadableReason = unreadableReason;
        }

        static ReadResult present(InputsFingerprint fingerprint) {
            return new ReadResult(fingerprint, null);
        }

        static ReadResult absent() {
            return new ReadResult(null, null);
        }

        static ReadResult unreadable(String reason) {
            return new ReadResult(null, reason);
        }

        boolean isPresent() {
            return fingerprint != null;
        }

        boolean isAbsent() {
            return fingerprint == null && unreadableReason == null;
        }

        InputsFingerprint fingerprint() {
            return fingerprint;
        }

        String unreadableReason() {
            return unreadableReason;
        }
    }
}
