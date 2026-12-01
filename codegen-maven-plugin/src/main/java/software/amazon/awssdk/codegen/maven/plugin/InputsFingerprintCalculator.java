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
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.apache.maven.artifact.Artifact;

/**
 * Computes the {@link InputsFingerprint} of one {@code generate} execution: its configuration, the JVM environment,
 * the content of the {@code codegen-resources} tree and the content of the plugin classpath. The plugin classpath
 * digest is computed once per build session and shared by every execution in the plugin class realm (see
 * {@link PluginRealmState}).
 */
final class InputsFingerprintCalculator {
    private static final String SDK_GROUP_ID = "software.amazon.awssdk";

    private final Configuration configuration;
    private final Environment environment;
    private final PluginRealmState realmState;
    private final String sessionKey;
    private final PluginRealmState.ClasspathHashing classpathHashing;
    private PluginRealmState.SessionState session;

    /**
     * @param sessionKey the memo key from {@link #sessionKey(Date, List)}; null disables the memo.
     * @param classpathHashing hashes the plugin classpath; {@link #classpathHashing(List)} in production.
     */
    InputsFingerprintCalculator(Configuration configuration, Environment environment, PluginRealmState realmState,
                                String sessionKey, PluginRealmState.ClasspathHashing classpathHashing) {
        this.configuration = configuration;
        this.environment = environment;
        this.realmState = realmState;
        this.sessionKey = sessionKey;
        this.classpathHashing = classpathHashing;
    }

    /**
     * The memo key of a build session: its start time and the sorted plugin classpath paths. Null when the start time
     * is unknown.
     */
    static String sessionKey(Date sessionStartTime, List<Artifact> sortedArtifacts) {
        if (sessionStartTime == null) {
            return null;
        }
        StringBuilder key = new StringBuilder().append(sessionStartTime.getTime());
        for (Artifact artifact : sortedArtifacts) {
            key.append('|').append(ClasspathStatListing.pathOf(artifact));
        }
        return key.toString();
    }

    /**
     * The production classpath hashing of the given sorted artifacts.
     */
    static PluginRealmState.ClasspathHashing classpathHashing(List<Artifact> sortedArtifacts) {
        return () -> hashClasspath(sortedArtifacts);
    }

    Configuration configuration() {
        return configuration;
    }

    /**
     * The digest of the configuration component. Reads no files. Also used as the owner key of the output directory.
     */
    String configurationDigest() {
        return new FramedDigest().putString("project=" + configuration.projectId)
                                 .putString("plugin=" + configuration.pluginId)
                                 .putString("codeGenResources=" + configuration.codeGenResources)
                                 .putString("outputDirectory=" + configuration.outputDirectory)
                                 .putString("writeIntermediateModel=" + configuration.writeIntermediateModel)
                                 .putString("writeValidationReport=" + configuration.writeValidationReport)
                                 .hex();
    }

    /**
     * Claims {@code sources} for {@code ownerKey} in this session. Returns false if a different owner claimed it first.
     */
    boolean claimOutput(Path sources, String ownerKey) {
        String previous = session().outputOwners.putIfAbsent(sources.toString(), ownerKey);
        return previous == null || previous.equals(ownerKey);
    }

    /**
     * The session's plugin classpath digest, computed at most once per session. Never throws.
     */
    ClasspathDigest classpathDigest() {
        return session().classpathDigest.getValue();
    }

    /**
     * Computes the current fingerprint. The session's classpath digest is obtained first, then the
     * {@code codegen-resources} tree is hashed.
     *
     * @throws IOException if a file under {@code codegen-resources} cannot be read.
     */
    ComputeResult compute() throws IOException {
        ClasspathDigest classpath = classpathDigest();
        if (!classpath.isAvailable()) {
            return ComputeResult.unavailable(classpath.unavailableReason(), classpath.logWarning());
        }
        PluginRealmState.RealmCheck realmCheck = realmState.checkRealm(classpath.digest(), classpath.statListing());
        if (realmCheck != PluginRealmState.RealmCheck.MATCHES) {
            boolean logWarning = session().realmWarningLogged.compareAndSet(false, true);
            String reason = realmCheck == PluginRealmState.RealmCheck.CHANGED_SINCE_LOADED
                            ? "plugin classes were loaded before the plugin classpath changed; restart the Maven daemon"
                            : "plugin classpath changed while the plugin was starting; restart the Maven daemon if you "
                              + "use one";
            return ComputeResult.unavailable(reason, logWarning);
        }

        Tree resources = Tree.walk(configuration.codeGenResources);
        if (resources.symbolicLink != null) {
            return ComputeResult.unavailable("codegen-resources contains a symbolic link: "
                                             + configuration.display(resources.symbolicLink), false);
        }
        FramedDigest resourcesDigest = new FramedDigest();
        resources.hashInto(resourcesDigest);

        Map<String, String> components = new HashMap<>();
        components.put(InputsFingerprint.CONFIGURATION, configurationDigest());
        components.put(InputsFingerprint.ENVIRONMENT, environment.digest());
        components.put(InputsFingerprint.CODEGEN_RESOURCES, resourcesDigest.hex());
        components.put(InputsFingerprint.PLUGIN_CLASSPATH, classpath.digest());
        return ComputeResult.available(new InputsFingerprint(components), classpath);
    }

    /**
     * Hashes the content of every plugin classpath artifact. The stat listing is taken first, so a file that changes
     * while it is hashed makes {@link ClasspathDigest#statListingMatchesDisk()} fail.
     */
    static ClasspathDigest hashClasspath(List<Artifact> sortedArtifacts) throws IOException {
        List<String> statListing = ClasspathStatListing.take(sortedArtifacts);
        FramedDigest digest = new FramedDigest();
        if (sortedArtifacts.isEmpty()) {
            digest.putString("unresolved");
        }
        for (Artifact artifact : sortedArtifacts) {
            digest.putString(artifact.getGroupId() + ":" + artifact.getArtifactId() + ":" + artifact.getBaseVersion() + ":"
                             + artifact.getType() + ":" + (artifact.getClassifier() == null ? "" : artifact.getClassifier()));
            File file = artifact.getFile();
            if (file == null || !Files.exists(file.toPath())) {
                digest.putString("unresolved");
            } else if (Files.isDirectory(file.toPath())) {
                Tree tree = Tree.walk(file.toPath());
                if (tree.symbolicLink != null) {
                    return ClasspathDigest.unavailable("plugin-classpath contains a symbolic link: " + tree.symbolicLink,
                                                       false);
                }
                digest.putString("directory");
                tree.hashInto(digest);
            } else if (SDK_GROUP_ID.equals(artifact.getGroupId()) || artifact.isSnapshot()) {
                digest.putString("jar-entries");
                hashJarEntries(file, digest);
            } else {
                digest.putString("file");
                digest.putFile(file.toPath());
            }
        }
        return ClasspathDigest.available(digest.hex(), statListing, () -> ClasspathStatListing.take(sortedArtifacts));
    }

    /**
     * Hashes the name and content of every non-directory entry, sorted by name, so entry times and order are ignored.
     */
    private static void hashJarEntries(File jar, FramedDigest digest) throws IOException {
        try (ZipFile zip = new ZipFile(jar)) {
            Map<String, ZipEntry> entries = new TreeMap<>();
            Enumeration<? extends ZipEntry> e = zip.entries();
            while (e.hasMoreElements()) {
                ZipEntry entry = e.nextElement();
                if (!entry.isDirectory()) {
                    entries.putIfAbsent(entry.getName(), entry);
                }
            }
            for (ZipEntry entry : entries.values()) {
                digest.putString(entry.getName());
                try (InputStream in = zip.getInputStream(entry)) {
                    digest.putContent(in, entry.getSize());
                }
            }
        }
    }

    private PluginRealmState.SessionState session() {
        if (session == null) {
            session = realmState.session(sessionKey, classpathHashing);
        }
        return session;
    }

    /**
     * The regular files of a directory tree, sorted by relative path, and the first symbolic link found in it. The walk
     * does not follow links.
     */
    private static final class Tree {
        private final Path root;
        private final Map<String, Path> files;
        private final Path symbolicLink;

        private Tree(Path root, Map<String, Path> files, Path symbolicLink) {
            this.root = root;
            this.files = files;
            this.symbolicLink = symbolicLink;
        }

        static Tree walk(Path root) throws IOException {
            if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
                return new Tree(root, null, null);
            }
            if (Files.isSymbolicLink(root)) {
                return new Tree(root, null, root);
            }
            Map<String, Path> files = new TreeMap<>();
            List<Path> links = new ArrayList<>();
            Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (attributes.isSymbolicLink()) {
                        links.add(file);
                        return FileVisitResult.TERMINATE;
                    }
                    if (attributes.isRegularFile()) {
                        files.put(GeneratedOutputDirectories.relativePath(root, file), file);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
            return new Tree(root, files, links.isEmpty() ? null : links.get(0));
        }

        void hashInto(FramedDigest digest) throws IOException {
            if (files == null) {
                digest.putString("missing");
                return;
            }
            digest.putString("present");
            for (Map.Entry<String, Path> file : files.entrySet()) {
                digest.putString(file.getKey());
                digest.putFile(file.getValue());
            }
        }

        @Override
        public String toString() {
            return String.valueOf(root);
        }
    }

    /**
     * The mojo parameters that affect the generated output, and the module directory used to show paths.
     */
    static final class Configuration {
        private final String projectId;
        private final String pluginId;
        private final Path codeGenResources;
        private final Path outputDirectory;
        private final boolean writeIntermediateModel;
        private final boolean writeValidationReport;
        private final Path basedir;

        /**
         * @param basedir the module directory, used only to show paths in messages; may be null.
         */
        Configuration(String projectId, String pluginId, Path codeGenResources, Path outputDirectory,
                      boolean writeIntermediateModel, boolean writeValidationReport, Path basedir) {
            this.projectId = projectId;
            this.pluginId = pluginId;
            this.codeGenResources = codeGenResources.toAbsolutePath().normalize();
            this.outputDirectory = outputDirectory.toAbsolutePath().normalize();
            this.writeIntermediateModel = writeIntermediateModel;
            this.writeValidationReport = writeValidationReport;
            this.basedir = basedir == null ? null : basedir.toAbsolutePath().normalize();
        }

        /**
         * The path relative to the module directory with {@code /} separators, or the absolute path if it is not inside
         * the module directory.
         */
        String display(Path path) {
            Path absolute = path.toAbsolutePath().normalize();
            if (basedir != null && absolute.startsWith(basedir) && !absolute.equals(basedir)) {
                return GeneratedOutputDirectories.relativePath(basedir, absolute);
            }
            return absolute.toString();
        }
    }

    /**
     * The JVM-wide settings that can affect generated output. A null value is stored as {@code unset}.
     */
    static final class Environment {
        private final String javaVersion;
        private final String javaVendor;
        private final String osName;
        private final String lineSeparator;
        private final String defaultCharset;
        private final String locale;
        private final String formatLocale;

        Environment(String javaVersion, String javaVendor, String osName, String lineSeparator, String defaultCharset,
                    String locale, String formatLocale) {
            this.javaVersion = orUnset(javaVersion);
            this.javaVendor = orUnset(javaVendor);
            this.osName = orUnset(osName);
            this.lineSeparator = orUnset(lineSeparator);
            this.defaultCharset = orUnset(defaultCharset);
            this.locale = orUnset(locale);
            this.formatLocale = orUnset(formatLocale);
        }

        String javaVersion() {
            return javaVersion;
        }

        String javaVendor() {
            return javaVendor;
        }

        String osName() {
            return osName;
        }

        String lineSeparator() {
            return lineSeparator;
        }

        String defaultCharset() {
            return defaultCharset;
        }

        String locale() {
            return locale;
        }

        String formatLocale() {
            return formatLocale;
        }

        String digest() {
            return new FramedDigest().putString("java.version=" + javaVersion)
                                     .putString("java.vendor=" + javaVendor)
                                     .putString("os.name=" + osName)
                                     .putString("line.separator=" + lineSeparator)
                                     .putString("charset=" + defaultCharset)
                                     .putString("locale=" + locale)
                                     .putString("locale.format=" + formatLocale)
                                     .hex();
        }

        private static String orUnset(String value) {
            return value == null ? "unset" : value;
        }
    }
}
