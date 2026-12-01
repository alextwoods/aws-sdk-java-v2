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
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.read;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.write;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InputsFingerprintTest {
    @TempDir
    Path temp;

    private Path file;
    private InputsFingerprint fingerprint;

    @BeforeEach
    void setUp() throws IOException {
        file = temp.resolve("target").resolve("codegen-maven-plugin").resolve("generate.fingerprint");
        GeneratedOutputDirectories outputs = new GeneratedOutputDirectories(temp.resolve("target"));
        write(outputs.sources().resolve("A.java"), "class A");
        fingerprint = fingerprint('1', '2', '3', '4').withOutput(outputs.scan());
    }

    @Test
    void writeThenRead_roundTrips() throws IOException {
        fingerprint.write(file);

        InputsFingerprint.ReadResult result = InputsFingerprint.read(file);

        assertThat(result.isPresent()).isTrue();
        assertThat(result.fingerprint().components()).isEqualTo(fingerprint.components());
        assertThat(result.fingerprint().outputFiles()).isEqualTo("1,0,0");
        assertThat(result.fingerprint().outputListing()).isEqualTo(fingerprint.outputListing());
        assertThat(result.fingerprint().shortId()).isEqualTo(fingerprint.shortId()).hasSize(12);
        assertThat(read(file)).startsWith(InputsFingerprint.HEADER + "\nformat=1\nconfiguration=");
    }

    @Test
    void read_absent_reportsAbsent() {
        assertThat(InputsFingerprint.read(file).isAbsent()).isTrue();
    }

    @Test
    void read_directory_reportsUnreadable() throws IOException {
        Files.createDirectories(file);
        assertThat(InputsFingerprint.read(file).unreadableReason()).isEqualTo("not a regular file");
    }

    @Test
    void read_truncated_reportsUnreadable() throws IOException {
        fingerprint.write(file);
        byte[] content = Files.readAllBytes(file);
        Files.write(file, Arrays.copyOf(content, 10));

        assertUnreadable("missing key format");
    }

    @Test
    void read_unknownFormat_reportsUnreadable() throws IOException {
        fingerprint.write(file);
        write(file, read(file).replace("format=1", "format=2"));

        assertUnreadable("unsupported format 2");
    }

    @Test
    void read_nonHexValue_reportsUnreadable() throws IOException {
        fingerprint.write(file);
        write(file, read(file).replace("environment=" + hex('2'), "environment=xyz"));

        assertUnreadable("invalid value for environment");
    }

    @Test
    void read_duplicateKey_reportsUnreadable() throws IOException {
        fingerprint.write(file);
        write(file, read(file) + "environment=" + hex('2') + "\n");

        assertUnreadable("duplicate key environment");
    }

    @Test
    void read_unknownKey_reportsUnreadable() throws IOException {
        fingerprint.write(file);
        write(file, read(file) + "extra=1\n");

        assertUnreadable("unknown key extra");
    }

    @Test
    void read_oversized_reportsUnreadable() throws IOException {
        fingerprint.write(file);
        char[] comment = new char[70 * 1024];
        Arrays.fill(comment, 'x');
        write(file, read(file) + "#" + new String(comment) + "\n");

        assertThat(InputsFingerprint.read(file).unreadableReason()).startsWith("larger than");
    }

    @Test
    void differingComponents_reportsOnlyChangedNames() {
        InputsFingerprint other = fingerprint('1', '9', '3', '8');

        assertThat(fingerprint.differingComponents(other))
            .containsExactly(InputsFingerprint.ENVIRONMENT, InputsFingerprint.PLUGIN_CLASSPATH);
        assertThat(fingerprint.differingComponents(fingerprint('1', '2', '3', '4'))).isEmpty();
    }

    @Test
    void write_existingTmpFile_isReplaced() throws IOException {
        write(file.resolveSibling("generate.fingerprint.tmp"), "partial");

        fingerprint.write(file);

        assertThat(InputsFingerprint.read(file).isPresent()).isTrue();
        assertThat(file.resolveSibling("generate.fingerprint.tmp")).doesNotExist();
    }

    private void assertUnreadable(String reason) {
        InputsFingerprint.ReadResult result = InputsFingerprint.read(file);
        assertThat(result.isPresent()).isFalse();
        assertThat(result.isAbsent()).isFalse();
        assertThat(result.unreadableReason()).isEqualTo(reason);
    }

    private static InputsFingerprint fingerprint(char configuration, char environment, char resources, char classpath) {
        Map<String, String> components = new HashMap<>();
        components.put(InputsFingerprint.CONFIGURATION, hex(configuration));
        components.put(InputsFingerprint.ENVIRONMENT, hex(environment));
        components.put(InputsFingerprint.CODEGEN_RESOURCES, hex(resources));
        components.put(InputsFingerprint.PLUGIN_CLASSPATH, hex(classpath));
        return new InputsFingerprint(components);
    }

    private static String hex(char c) {
        char[] chars = new char[64];
        Arrays.fill(chars, c);
        return new String(chars);
    }
}
