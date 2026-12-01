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
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.SDK_GROUP;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.artifact;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.entries;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.read;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.setField;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.write;
import static software.amazon.awssdk.codegen.maven.plugin.PluginTestSupport.writeJar;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GenerationMojoTest {
    private static final String PLUGIN_PACKAGE = "software/amazon/awssdk/codegen/maven/plugin/";
    private static final Pattern CODEGEN_NAME = Pattern.compile("software/amazon/awssdk/codegen/(?!maven/plugin/)");
    private static final String UTILS_NAME = "software/amazon/awssdk/utils/";
    private static final String MODEL = "codegen-resources/service-with-custom-context-params/";
    private static final String ENDPOINTS = "software/amazon/awssdk/services/foobar/endpoints/";

    @TempDir
    Path temp;

    private Path module;
    private Path target;
    private Path codegenResources;
    private PluginDescriptor plugin;

    @BeforeEach
    void setUp() throws IOException {
        module = Files.createDirectories(temp.resolve("module"));
        target = module.resolve("target");
        codegenResources = Files.createDirectories(module.resolve("src/main/resources/codegen-resources"));
        for (String file : Arrays.asList("service-2.json", "customization.config")) {
            try (InputStream in = GenerationMojoTest.class.getResourceAsStream("/" + MODEL + file)) {
                Files.copy(in, codegenResources.resolve(file));
            }
        }
        Path codegenJar = writeJar(temp.resolve("cp/codegen.jar"), entries("a/A.class", "A"), 0L);
        Path pluginJar = writeJar(temp.resolve("cp/codegen-maven-plugin.jar"), entries("b/B.class", "B"), 0L);
        plugin = new PluginDescriptor();
        plugin.setGroupId(SDK_GROUP);
        plugin.setArtifactId("codegen-maven-plugin");
        plugin.setVersion("2.0.0-SNAPSHOT");
        plugin.setPluginArtifact(artifact(SDK_GROUP, "codegen-maven-plugin", "2.0.0-SNAPSHOT", pluginJar.toFile()));
        plugin.setArtifacts(new ArrayList<>(Arrays.asList(
            artifact(SDK_GROUP, "codegen", "2.0.0-SNAPSHOT", codegenJar.toFile()))));
    }

    @Test
    void execute_twice_secondRunSkipsAndClientContextParamsIsInEndpointsPackageDirectory() throws Exception {
        PluginTestSupport.RecordingLog firstLog = new PluginTestSupport.RecordingLog();
        mojo(new MavenProject(), firstLog).execute();

        Path sources = target.resolve("generated-sources/sdk");
        Path tests = target.resolve("generated-test-sources/sdk-tests");
        assertThat(sources.resolve(ENDPOINTS + "FooBarClientContextParams.java")).isRegularFile();
        assertThat(sources.resolve(ENDPOINTS + "internal/FooBarClientContextParams.java")).doesNotExist();
        assertThat(firstLog.info()).anySatisfy(line -> assertThat(line).startsWith(
            "Generating code [reason=no previous fingerprint, deletedPreviousOutput=false, fingerprint="));

        PluginTestSupport.RecordingLog secondLog = new PluginTestSupport.RecordingLog();
        MavenProject secondProject = new MavenProject();
        mojo(secondProject, secondLog).execute();

        assertThat(secondLog.info()).singleElement().asString().startsWith("Generated code is up to date");
        assertThat(secondLog.warnings()).isEmpty();
        assertThat(secondProject.getCompileSourceRoots()).contains(sources.toFile().getAbsolutePath());
        assertThat(secondProject.getTestCompileSourceRoots()).contains(tests.toFile().getAbsolutePath());
    }

    @Test
    void execute_modelDocumentationChanged_regeneratesWithoutClobberAndRemovesStaleFiles() throws Exception {
        mojo(new MavenProject(), new PluginTestSupport.RecordingLog()).execute();
        Path sources = target.resolve("generated-sources/sdk");
        Path stale = sources.resolve("software/amazon/awssdk/services/foobar/Stale.java");
        write(stale, "class Stale {}");
        Path model = codegenResources.resolve("service-2.json");
        write(model, read(model).replace("Performs a get database version operation",
                                         "Performs a changed database version operation"));

        PluginTestSupport.RecordingLog log = new PluginTestSupport.RecordingLog();
        mojo(new MavenProject(), log).execute();

        assertThat(log.info()).anySatisfy(line -> assertThat(line).startsWith(
            "Generating code [reason=inputs changed: codegen-resources, deletedPreviousOutput=true, fingerprint="));
        assertThat(stale).doesNotExist();
        String client = read(sources.resolve("software/amazon/awssdk/services/foobar/FooBarClient.java"));
        assertThat(client).contains("Performs a changed database version operation")
                          .doesNotContain("Performs a get database version operation");
    }

    @Test
    void pluginClasses_exceptServiceCodeGeneration_referenceNoCodegenType() throws Exception {
        List<Path> classFiles = pluginClassFiles().stream()
                                                  .filter(p -> !p.getFileName().toString().startsWith("ServiceCodeGeneration"))
                                                  .collect(Collectors.toList());

        assertThat(classFiles).isNotEmpty();
        for (Path classFile : classFiles) {
            assertThat(codegenNames(classFile)).as(classFile.getFileName().toString()).isEmpty();
        }
    }

    @Test
    void pluginClasses_beforeRealmStartListing_referenceNoUtilsOrCodegenType() throws Exception {
        List<String> beforeListing = Arrays.asList("GenerationMojo.class",
                                                   "PluginRealmState.class",
                                                   "PluginRealmState$ClasspathHashing.class",
                                                   "PluginRealmState$RealmCheck.class",
                                                   "ClasspathStatListing.class",
                                                   "ClasspathStatListing$Lister.class",
                                                   "ClasspathStatListing$DirectoryStats.class");
        Path classes = pluginClassesDirectory();
        for (String name : beforeListing) {
            Path classFile = classes.resolve(PLUGIN_PACKAGE).resolve(name);
            assertThat(classFile).isRegularFile();
            String content = new String(Files.readAllBytes(classFile), StandardCharsets.ISO_8859_1);
            assertThat(content).as(name).doesNotContain(UTILS_NAME);
            assertThat(codegenNames(classFile)).as(name).isEmpty();
        }

        ClassLoader loader = GenerationMojo.class.getClassLoader();
        for (Path classFile : pluginClassFiles()) {
            String className = PLUGIN_PACKAGE.replace('/', '.')
                               + classFile.getFileName().toString().replaceAll("\\.class$", "");
            Class<?> type = Class.forName(className, false, loader);
            for (Class<?> supertype : supertypes(type)) {
                String supertypeName = supertype.getName();
                assertThat(supertypeName).as(className)
                                         .doesNotStartWith("software.amazon.awssdk.utils.");
                assertThat(supertypeName.startsWith("software.amazon.awssdk.codegen.")
                           && !supertypeName.startsWith("software.amazon.awssdk.codegen.maven.plugin."))
                    .as(className + " extends or implements " + supertypeName).isFalse();
            }
        }
    }

    private GenerationMojo mojo(MavenProject project, PluginTestSupport.RecordingLog log) {
        project.setGroupId("software.amazon.awssdk");
        project.setArtifactId("foobar");
        project.setVersion("2.0.0-SNAPSHOT");
        project.setFile(module.resolve("pom.xml").toFile());

        GenerationMojo mojo = new GenerationMojo();
        setField(mojo, "codeGenResources", codegenResources.toFile());
        setField(mojo, "outputDirectory", target.toString());
        setField(mojo, "writeIntermediateModel", false);
        setField(mojo, "writeValidationReport", false);
        setField(mojo, "forceGenerate", false);
        setField(mojo, "project", project);
        setField(mojo, "plugin", plugin);
        setField(mojo, "sessionStartTime", new Date());
        setField(mojo, "buildDirectory", target.toFile());
        setField(mojo, "javaVersion", "1.8.0");
        setField(mojo, "javaVendor", "vendor");
        setField(mojo, "osName", "os");
        // A fresh realm state per execution, like a new Maven JVM.
        mojo.realmState = new PluginRealmState();
        mojo.setLog(log);
        return mojo;
    }

    private static List<String> codegenNames(Path classFile) throws IOException {
        String content = new String(Files.readAllBytes(classFile), StandardCharsets.ISO_8859_1);
        List<String> names = new ArrayList<>();
        Matcher matcher = CODEGEN_NAME.matcher(content);
        while (matcher.find()) {
            int end = matcher.end();
            while (end < content.length() && (Character.isJavaIdentifierPart(content.charAt(end))
                                              || content.charAt(end) == '/')) {
                end++;
            }
            names.add(content.substring(matcher.start(), end));
        }
        return names;
    }

    private static List<Path> pluginClassFiles() throws IOException, URISyntaxException {
        Path pluginPackage = pluginClassesDirectory().resolve(PLUGIN_PACKAGE);
        try (Stream<Path> files = Files.list(pluginPackage)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".class"))
                        .sorted()
                        .collect(Collectors.toList());
        }
    }

    private static Path pluginClassesDirectory() throws URISyntaxException {
        Path location = Paths.get(GenerationMojo.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertThat(location).isDirectory();
        return location;
    }

    private static List<Class<?>> supertypes(Class<?> type) {
        List<Class<?>> supertypes = new ArrayList<>();
        List<Class<?>> pending = new ArrayList<>();
        pending.add(type);
        while (!pending.isEmpty()) {
            Class<?> current = pending.remove(0);
            Class<?> superclass = current.getSuperclass();
            if (superclass != null) {
                supertypes.add(superclass);
                pending.add(superclass);
            }
            for (Class<?> anInterface : current.getInterfaces()) {
                supertypes.add(anInterface);
                pending.add(anInterface);
            }
        }
        return supertypes;
    }
}
