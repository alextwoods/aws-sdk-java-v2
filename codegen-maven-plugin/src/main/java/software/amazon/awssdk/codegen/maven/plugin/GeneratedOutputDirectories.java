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
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.apache.maven.plugin.MojoExecutionException;

/**
 * The three directories the code generator writes to, under one output directory: {@code generated-sources/sdk},
 * {@code generated-test-sources/sdk-tests} and {@code generated-resources/sdk-resources}, in that fixed order.
 */
final class GeneratedOutputDirectories {
    /**
     * Written by the {@code generate-version-properties} execution on every build, not by the generator, so it is
     * excluded from the output listing.
     */
    private static final String VERSION_PROPERTIES_SUBTREE = "META-INF/software.amazon.awssdk";

    private final Path sources;
    private final Path tests;
    private final Path resources;

    GeneratedOutputDirectories(Path outputDirectory) {
        this.sources = outputDirectory.resolve("generated-sources").resolve("sdk");
        this.tests = outputDirectory.resolve("generated-test-sources").resolve("sdk-tests");
        this.resources = outputDirectory.resolve("generated-resources").resolve("sdk-resources");
    }

    Path sources() {
        return sources;
    }

    Path tests() {
        return tests;
    }

    Path resources() {
        return resources;
    }

    List<Path> all() {
        return Collections.unmodifiableList(Arrays.asList(sources, tests, resources));
    }

    /**
     * Whether each of the three directories is strictly inside {@code buildDirectory}, after resolving symbolic links
     * in the existing part of every path. A path that cannot be resolved counts as outside.
     */
    boolean allUnder(Path buildDirectory) {
        if (buildDirectory == null) {
            return false;
        }
        Path build = resolveExistingPart(buildDirectory);
        if (build == null) {
            return false;
        }
        for (Path directory : all()) {
            Path child = resolveExistingPart(directory);
            if (child == null || !child.startsWith(build) || child.equals(build)) {
                return false;
            }
        }
        return true;
    }

    boolean anyExists() {
        for (Path directory : all()) {
            if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Deletes the three directories recursively, without following links.
     *
     * @throws IllegalStateException if a directory is not inside {@code buildDirectory}; callers check
     * {@link #allUnder(Path)} first.
     */
    void deleteAll(Path buildDirectory) throws MojoExecutionException {
        if (!allUnder(buildDirectory)) {
            throw new IllegalStateException("Refusing to delete generated code outside " + buildDirectory);
        }
        for (Path directory : all()) {
            try {
                deleteRecursively(directory);
            } catch (IOException e) {
                throw new MojoExecutionException("Failed to delete previously generated code in " + directory
                                                 + "; run mvn clean", e);
            }
        }
    }

    /**
     * Counts the regular files in each directory and digests their relative paths, sizes and modification times, in
     * one walk per directory and without reading any content. The {@code META-INF/software.amazon.awssdk/} subtree
     * of the resources directory is excluded.
     */
    OutputScan scan() throws IOException {
        FramedDigest listing = new FramedDigest();
        int[] counts = new int[3];
        List<Path> directories = all();
        for (int i = 0; i < directories.size(); i++) {
            Path directory = directories.get(i);
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                listing.putString("missing");
                continue;
            }
            String excludedSubtree = directory.equals(resources) ? VERSION_PROPERTIES_SUBTREE : null;
            Map<String, BasicFileAttributes> files = listRegularFiles(directory, excludedSubtree);
            counts[i] = files.size();
            listing.putString("present").putLong(files.size());
            for (Map.Entry<String, BasicFileAttributes> file : files.entrySet()) {
                listing.putString(file.getKey())
                       .putLong(file.getValue().size())
                       .putLong(file.getValue().lastModifiedTime().toMillis());
            }
        }
        return new OutputScan(counts, listing.hex());
    }

    /**
     * The relative path of a file, with {@code /} separators on every platform.
     */
    static String relativePath(Path root, Path file) {
        List<String> names = new ArrayList<>();
        for (Path name : root.relativize(file)) {
            if (!name.toString().isEmpty()) {
                names.add(name.toString());
            }
        }
        return String.join("/", names);
    }

    static void deleteRecursively(Path directory) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.walkFileTree(directory, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
                if (e != null) {
                    throw e;
                }
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static Map<String, BasicFileAttributes> listRegularFiles(Path root, String excludedSubtree)
            throws IOException {
        Map<String, BasicFileAttributes> files = new TreeMap<>();
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                if (excludedSubtree != null && relativePath(root, dir).equals(excludedSubtree)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (attributes.isRegularFile()) {
                    files.put(relativePath(root, file), attributes);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return files;
    }

    /**
     * The absolute, normalized path with symbolic links resolved in its longest existing prefix, or null if that
     * prefix cannot be resolved.
     */
    private static Path resolveExistingPart(Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        Path existing = absolute;
        List<String> missing = new ArrayList<>();
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            Path name = existing.getFileName();
            if (name == null) {
                return null;
            }
            missing.add(0, name.toString());
            existing = existing.getParent();
        }
        if (existing == null) {
            return null;
        }
        Path resolved;
        try {
            resolved = existing.toRealPath();
        } catch (IOException e) {
            return null;
        }
        for (String name : missing) {
            resolved = resolved.resolve(name);
        }
        return resolved;
    }

    /**
     * The file counts and listing digest of the three directories.
     */
    static final class OutputScan {
        private final int[] counts;
        private final String listingDigest;

        private OutputScan(int[] counts, String listingDigest) {
            this.counts = counts.clone();
            this.listingDigest = listingDigest;
        }

        /** {@code sources,tests,resources}. */
        String counts() {
            return counts[0] + "," + counts[1] + "," + counts[2];
        }

        String listingDigest() {
            return listingDigest;
        }
    }
}
