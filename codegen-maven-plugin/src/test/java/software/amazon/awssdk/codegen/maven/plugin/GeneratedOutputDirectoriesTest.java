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
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.createSymbolicLinkOrSkip;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.touch;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.write;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GeneratedOutputDirectoriesTest {
    private static final String SPI_FILE = "META-INF/services/software.amazon.awssdk.core.warmup.SdkWarmUpProvider";

    @TempDir
    Path temp;

    private Path target;
    private GeneratedOutputDirectories outputs;

    @BeforeEach
    void setUp() {
        target = temp.resolve("module").resolve("target");
        outputs = new GeneratedOutputDirectories(target);
    }

    @Test
    void allUnder_defaultLayout_true() throws IOException {
        Files.createDirectories(outputs.sources());
        assertThat(outputs.allUnder(target)).isTrue();
    }

    @Test
    void allUnder_buildDirectoryNotCreatedYet_true() {
        assertThat(Files.exists(target)).isFalse();
        assertThat(outputs.allUnder(target)).isTrue();
    }

    @Test
    void allUnder_siblingOfBuildDirectory_false() {
        assertThat(new GeneratedOutputDirectories(temp.resolve("module").resolve("elsewhere")).allUnder(target)).isFalse();
    }

    @Test
    void allUnder_dotDotEscape_false() {
        assertThat(new GeneratedOutputDirectories(target.resolve("..").resolve("elsewhere")).allUnder(target)).isFalse();
    }

    @Test
    void allUnder_symlinkInsideBuildDirectoryPointingOutside_false() throws IOException {
        Path outside = Files.createDirectories(temp.resolve("outside"));
        Files.createDirectories(target);
        createSymbolicLinkOrSkip(target.resolve("link"), outside);

        assertThat(new GeneratedOutputDirectories(target.resolve("link")).allUnder(target)).isFalse();
    }

    @Test
    void allUnder_buildDirectoryItselfIsSymlink_true() throws IOException {
        Path realTarget = Files.createDirectories(temp.resolve("real-target"));
        Files.createDirectories(target.getParent());
        createSymbolicLinkOrSkip(target, realTarget);

        assertThat(outputs.allUnder(target)).isTrue();
    }

    @Test
    void scan_versionPropertiesSubtreeExcluded_countsAndListingUnchanged() throws IOException {
        writeTree();
        Path versionProperties = outputs.resources().resolve("META-INF/software.amazon.awssdk/s3/version.properties");
        write(versionProperties, "version=1");
        GeneratedOutputDirectories.OutputScan before = outputs.scan();

        write(versionProperties, "version=2 with more text");
        touch(versionProperties);
        GeneratedOutputDirectories.OutputScan after = outputs.scan();

        assertThat(after.counts()).isEqualTo(before.counts()).isEqualTo("2,1,1");
        assertThat(after.listingDigest()).isEqualTo(before.listingDigest());
    }

    @Test
    void scan_spiFileCounted() throws IOException {
        writeTree();
        assertThat(outputs.scan().counts()).isEqualTo("2,1,1");
        Files.delete(outputs.resources().resolve(SPI_FILE));
        assertThat(outputs.scan().counts()).isEqualTo("2,1,0");
    }

    @Test
    void scan_fileContentChangedSameSize_listingChanges() throws IOException {
        writeTree();
        GeneratedOutputDirectories.OutputScan before = outputs.scan();
        Path file = outputs.sources().resolve("a/A.java");
        FileTime mtime = Files.getLastModifiedTime(file);
        write(file, "class Z");
        Files.setLastModifiedTime(file, FileTime.fromMillis(mtime.toMillis() + 1000));

        assertThat(outputs.scan().listingDigest()).isNotEqualTo(before.listingDigest());
    }

    @Test
    void scan_fileTouched_listingChanges() throws IOException {
        writeTree();
        GeneratedOutputDirectories.OutputScan before = outputs.scan();
        touch(outputs.tests().resolve("T.java"));

        assertThat(outputs.scan().listingDigest()).isNotEqualTo(before.listingDigest());
    }

    @Test
    void scan_fileRenamed_listingChanges() throws IOException {
        writeTree();
        GeneratedOutputDirectories.OutputScan before = outputs.scan();
        Files.move(outputs.sources().resolve("a/A.java"), outputs.sources().resolve("a/C.java"));

        GeneratedOutputDirectories.OutputScan after = outputs.scan();
        assertThat(after.counts()).isEqualTo(before.counts());
        assertThat(after.listingDigest()).isNotEqualTo(before.listingDigest());
    }

    @Test
    void scan_sameTreeTwice_sameListing() throws IOException {
        writeTree();
        assertThat(outputs.scan().listingDigest()).isEqualTo(outputs.scan().listingDigest());
    }

    @Test
    void deleteAll_deletesOnlyTheThreeDirectories() throws Exception {
        writeTree();
        write(target.resolve("classes/X.class"), "X");

        outputs.deleteAll(target);

        assertThat(outputs.anyExists()).isFalse();
        assertThat(target.resolve("classes/X.class")).exists();
    }

    private void writeTree() throws IOException {
        write(outputs.sources().resolve("a/A.java"), "class A");
        write(outputs.sources().resolve("b/B.java"), "class B");
        write(outputs.tests().resolve("T.java"), "class T");
        write(outputs.resources().resolve(SPI_FILE), "x.Provider");
    }
}
