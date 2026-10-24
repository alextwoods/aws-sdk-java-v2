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

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.ArtifactHandler;
import org.apache.maven.plugin.logging.Log;

/**
 * Helpers shared by the plugin tests: fake artifacts and jars, a recording Maven log, a reflection field setter, and
 * the assumptions for platform-dependent file system behavior.
 */
final class PluginTestSupport {
    static final String SDK_GROUP = "software.amazon.awssdk";

    private PluginTestSupport() {
    }

    static InputsFingerprintCalculator.Environment environment() {
        return new InputsFingerprintCalculator.Environment("1.8.0", "vendor", "os", "\n", "UTF-8", "en_US", "en_US");
    }

    static Artifact artifact(String groupId, String artifactId, String version, File file) {
        DefaultArtifact artifact = new DefaultArtifact(groupId, artifactId, version, "runtime", "jar", null,
                                                       new JarHandler());
        artifact.setFile(file);
        return artifact;
    }

    static Map<String, String> entries(String... namesAndContents) {
        Map<String, String> entries = new LinkedHashMap<>();
        for (int i = 0; i < namesAndContents.length; i += 2) {
            entries.put(namesAndContents[i], namesAndContents[i + 1]);
        }
        return entries;
    }

    /**
     * Writes a jar with the given entries in the given order, all with the given entry time.
     */
    static Path writeJar(Path jar, Map<String, String> entries, long entryTime) throws IOException {
        Files.createDirectories(jar.toAbsolutePath().getParent());
        try (OutputStream out = Files.newOutputStream(jar);
             ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                ZipEntry zipEntry = new ZipEntry(entry.getKey());
                zipEntry.setTime(entryTime);
                zip.putNextEntry(zipEntry);
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return jar;
    }

    /**
     * Replaces a jar the way the local-repository installer does: writes the new content to a temporary file in the same
     * directory and moves it into place. Then sets the modification time to the previous value plus one second. On
     * Windows the move fails if the code under test left the jar open.
     */
    static void replaceJar(Path jar, Map<String, String> entries) throws IOException {
        FileTime previous = Files.getLastModifiedTime(jar);
        Path tmp = jar.resolveSibling(jar.getFileName() + ".new");
        writeJar(tmp, entries, 0L);
        Files.move(tmp, jar, StandardCopyOption.REPLACE_EXISTING);
        Files.setLastModifiedTime(jar, FileTime.fromMillis(previous.toMillis() + 1000));
    }

    static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
    }

    static String read(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    static void touch(Path file) throws IOException {
        FileTime previous = Files.getLastModifiedTime(file);
        Files.setLastModifiedTime(file, FileTime.fromMillis(previous.toMillis() + 1000));
    }

    static void setField(Object target, String name, Object value) {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                field.set(target, value);
                return;
            } catch (NoSuchFieldException e) {
                type = type.getSuperclass();
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
        throw new IllegalArgumentException("No field " + name + " in " + target.getClass());
    }

    /**
     * Creates a symbolic link, or skips the test where the platform or user cannot create one (for example Windows
     * without the privilege or developer mode).
     */
    static void createSymbolicLinkOrSkip(Path link, Path target) {
        boolean created;
        try {
            Files.createDirectories(link.toAbsolutePath().getParent());
            Files.createSymbolicLink(link, target);
            created = true;
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            created = false;
        }
        assumeTrue(created, "symbolic links cannot be created here");
    }

    /**
     * Skips the test unless making a directory read-only prevents deleting a file in it. On Windows the read-only
     * attribute does not stop deletion, and root ignores permissions on Unix.
     */
    static void assumeReadOnlyDirectoryPreventsDelete(Path tempDir) throws IOException {
        Path probeDir = Files.createDirectories(tempDir.resolve("read-only-probe"));
        Path probeFile = Files.createFile(probeDir.resolve("probe"));
        boolean deleteFailed;
        makeReadOnly(probeDir);
        try {
            Files.delete(probeFile);
            deleteFailed = false;
        } catch (IOException e) {
            deleteFailed = true;
        } finally {
            makeWritable(probeDir);
        }
        assumeTrue(deleteFailed, "a read-only directory does not prevent deletion here");
    }

    static void makeReadOnly(Path directory) throws IOException {
        if (supportsPosix()) {
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("r-xr-xr-x"));
        } else if (!directory.toFile().setWritable(false)) {
            throw new IOException("Could not make " + directory + " read-only");
        }
    }

    static void makeWritable(Path directory) throws IOException {
        if (supportsPosix()) {
            Set<PosixFilePermission> permissions = PosixFilePermissions.fromString("rwxr-xr-x");
            Files.setPosixFilePermissions(directory, permissions);
        } else if (!directory.toFile().setWritable(true)) {
            throw new IOException("Could not make " + directory + " writable");
        }
    }

    private static boolean supportsPosix() {
        return FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    }

    /**
     * A Maven log that records every message with its level.
     */
    static final class RecordingLog implements Log {
        private final List<String> lines = Collections.synchronizedList(new ArrayList<>());

        List<String> lines() {
            synchronized (lines) {
                return new ArrayList<>(lines);
            }
        }

        List<String> lines(String level) {
            String prefix = level + " ";
            return lines().stream()
                          .filter(l -> l.startsWith(prefix))
                          .map(l -> l.substring(prefix.length()))
                          .collect(Collectors.toList());
        }

        List<String> info() {
            return lines("INFO");
        }

        List<String> warnings() {
            return lines("WARN");
        }

        void clear() {
            lines.clear();
        }

        private void record(String level, CharSequence message, Throwable error) {
            lines.add(level + " " + message + (error == null ? "" : " " + error));
        }

        @Override
        public boolean isDebugEnabled() {
            return true;
        }

        @Override
        public void debug(CharSequence content) {
            record("DEBUG", content, null);
        }

        @Override
        public void debug(CharSequence content, Throwable error) {
            record("DEBUG", content, error);
        }

        @Override
        public void debug(Throwable error) {
            record("DEBUG", "", error);
        }

        @Override
        public boolean isInfoEnabled() {
            return true;
        }

        @Override
        public void info(CharSequence content) {
            record("INFO", content, null);
        }

        @Override
        public void info(CharSequence content, Throwable error) {
            record("INFO", content, error);
        }

        @Override
        public void info(Throwable error) {
            record("INFO", "", error);
        }

        @Override
        public boolean isWarnEnabled() {
            return true;
        }

        @Override
        public void warn(CharSequence content) {
            record("WARN", content, null);
        }

        @Override
        public void warn(CharSequence content, Throwable error) {
            record("WARN", content, error);
        }

        @Override
        public void warn(Throwable error) {
            record("WARN", "", error);
        }

        @Override
        public boolean isErrorEnabled() {
            return true;
        }

        @Override
        public void error(CharSequence content) {
            record("ERROR", content, null);
        }

        @Override
        public void error(CharSequence content, Throwable error) {
            record("ERROR", content, error);
        }

        @Override
        public void error(Throwable error) {
            record("ERROR", "", error);
        }
    }

    /**
     * Records the registered source roots.
     */
    static final class RecordingSink implements SourceRootSink {
        final List<String> compileRoots = new ArrayList<>();
        final List<String> testCompileRoots = new ArrayList<>();

        @Override
        public void addCompileSourceRoot(String path) {
            compileRoots.add(path);
        }

        @Override
        public void addTestCompileSourceRoot(String path) {
            testCompileRoots.add(path);
        }
    }

    private static final class JarHandler implements ArtifactHandler {
        @Override
        public String getExtension() {
            return "jar";
        }

        @Override
        public String getDirectory() {
            return null;
        }

        @Override
        public String getClassifier() {
            return null;
        }

        @Override
        public String getPackaging() {
            return "jar";
        }

        @Override
        public boolean isIncludesDependencies() {
            return false;
        }

        @Override
        public String getLanguage() {
            return "java";
        }

        @Override
        public boolean isAddedToClasspath() {
            return true;
        }
    }
}
