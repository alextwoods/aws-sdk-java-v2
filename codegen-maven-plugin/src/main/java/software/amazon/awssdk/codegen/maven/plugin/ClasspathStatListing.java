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

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.plugin.descriptor.PluginDescriptor;

/**
 * Lists the size and modification time of every plugin classpath entry, without reading any content.
 *
 * <p>The first {@link GenerationMojo#execute()} in a plugin class realm takes this listing before any SDK {@code utils}
 * or {@code codegen} class is loaded, so this class must only refer to JDK types, the Maven API and plugin classes
 * that themselves refer to no {@code utils} or {@code codegen} type.
 */
final class ClasspathStatListing {
    private static final Comparator<Artifact> ARTIFACT_ORDER =
        Comparator.comparing(ClasspathStatListing::sortKey).thenComparing(ClasspathStatListing::pathOf);

    private ClasspathStatListing() {
    }

    /**
     * Takes a listing of the plugin classpath. Implemented by {@link #take(List)} in production and replaced in tests.
     */
    interface Lister {
        List<String> take() throws IOException;
    }

    /**
     * The union of the plugin's artifacts and the plugin artifact itself, deduplicated by file path and sorted by
     * {@code groupId:artifactId:type:classifier}, then by path. A null descriptor gives an empty list.
     */
    static List<Artifact> classpathArtifacts(PluginDescriptor plugin) {
        if (plugin == null) {
            return Collections.emptyList();
        }
        List<Artifact> all = new ArrayList<>();
        if (plugin.getArtifacts() != null) {
            all.addAll(plugin.getArtifacts());
        }
        if (plugin.getPluginArtifact() != null) {
            all.add(plugin.getPluginArtifact());
        }
        return classpathArtifacts(all);
    }

    static List<Artifact> classpathArtifacts(Collection<Artifact> artifacts) {
        Map<String, Artifact> byPath = new LinkedHashMap<>();
        for (Artifact artifact : artifacts) {
            String key = artifact.getFile() == null ? "unresolved:" + sortKey(artifact) : pathOf(artifact);
            byPath.putIfAbsent(key, artifact);
        }
        List<Artifact> sorted = new ArrayList<>(byPath.values());
        sorted.sort(ARTIFACT_ORDER);
        return Collections.unmodifiableList(sorted);
    }

    /**
     * One entry per artifact, in the given order: {@code path|size|lastModifiedMillis} for a file,
     * {@code path|fileCount|totalSize|newestLastModifiedMillis} over the regular files of a directory, and
     * {@code path|unresolved} for an artifact without a file.
     */
    static List<String> take(List<Artifact> artifacts) throws IOException {
        List<String> listing = new ArrayList<>(artifacts.size());
        for (Artifact artifact : artifacts) {
            listing.add(entry(artifact));
        }
        return Collections.unmodifiableList(listing);
    }

    /**
     * Like {@link #take(List)}, but never throws. On failure it returns the single entry {@code unreadable|<exception>},
     * which never equals a real listing.
     */
    static List<String> takeSafely(List<Artifact> artifacts) {
        return takeSafely(() -> take(artifacts));
    }

    static List<String> takeSafely(Lister listing) {
        try {
            return listing.take();
        } catch (IOException | RuntimeException e) {
            return Collections.singletonList("unreadable|" + e);
        }
    }

    static String sortKey(Artifact artifact) {
        return artifact.getGroupId() + ":" + artifact.getArtifactId() + ":" + artifact.getType() + ":"
               + (artifact.getClassifier() == null ? "" : artifact.getClassifier());
    }

    static String pathOf(Artifact artifact) {
        File file = artifact.getFile();
        return file == null ? "null" : file.getAbsolutePath();
    }

    private static String entry(Artifact artifact) throws IOException {
        File file = artifact.getFile();
        String path = pathOf(artifact);
        if (file == null) {
            return path + "|unresolved";
        }
        Path p = file.toPath();
        if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
            DirectoryStats stats = new DirectoryStats();
            Files.walkFileTree(p, stats);
            return path + "|" + stats.fileCount + "|" + stats.totalSize + "|" + stats.newestLastModified;
        }
        if (!Files.exists(p)) {
            return path + "|unresolved";
        }
        BasicFileAttributes attributes = Files.readAttributes(p, BasicFileAttributes.class);
        return path + "|" + attributes.size() + "|" + attributes.lastModifiedTime().toMillis();
    }

    private static final class DirectoryStats extends SimpleFileVisitor<Path> {
        private long fileCount;
        private long totalSize;
        private long newestLastModified;

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
            if (attributes.isRegularFile()) {
                fileCount++;
                totalSize += attributes.size();
                newestLastModified = Math.max(newestLastModified, attributes.lastModifiedTime().toMillis());
            }
            return FileVisitResult.CONTINUE;
        }
    }
}
