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
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

/**
 * The Maven mojo to generate Java client code using software.amazon.awssdk:codegen module.
 *
 * <p>Generation is skipped when nothing that can affect the generated code changed since the last generation: the
 * mojo configuration, the JVM environment, the files under {@code codeGenResources}, the content of the plugin
 * classpath (the code generator and everything it depends on), and the generated files themselves. The inputs are
 * recorded in {@code target/codegen-maven-plugin/generate.fingerprint}. When anything changed, the previously
 * generated code is deleted and generated again, so {@code clean} is not needed after a model or code generator
 * change. Pass {@code -Dcodegen.forceGenerate=true} to generate regardless.
 *
 * <p>This class refers to no SDK {@code utils} or {@code codegen} type, so that the plugin classpath can be listed
 * and hashed before any of those classes is loaded. The generation itself is in {@link ServiceCodeGeneration}.
 */
@Mojo(name = "generate")
public class GenerationMojo extends AbstractMojo {
    /**
     * Shared by every execution in this plugin class realm. Tests give each test its own.
     */
    PluginRealmState realmState = PluginRealmState.INSTANCE;


    @Parameter(property = "codeGenResources", defaultValue = "${basedir}/src/main/resources/codegen-resources/")
    private File codeGenResources;

    @Parameter(property = "outputDirectory", defaultValue = "${project.build.directory}")
    private String outputDirectory;

    @Parameter(property = "writeIntermediateModel", defaultValue = "false")
    private boolean writeIntermediateModel;

    @Parameter(property = "writeValidationReport", defaultValue = "false")
    private boolean writeValidationReport;

    /**
     * Generate even if the inputs and the generated code are unchanged since the last generation.
     */
    @Parameter(property = "codegen.forceGenerate", defaultValue = "false")
    private boolean forceGenerate;

    @Parameter(defaultValue = "${project}", readonly = true)
    private MavenProject project;

    @Parameter(defaultValue = "${plugin}", readonly = true)
    private PluginDescriptor plugin;

    @Parameter(defaultValue = "${session.request.startTime}", readonly = true)
    private Date sessionStartTime;

    @Parameter(defaultValue = "${project.build.directory}", readonly = true)
    private File buildDirectory;

    @Parameter(defaultValue = "${java.version}", readonly = true)
    private String javaVersion;

    @Parameter(defaultValue = "${java.vendor}", readonly = true)
    private String javaVendor;

    @Parameter(defaultValue = "${os.name}", readonly = true)
    private String osName;

    @Override
    public void execute() throws MojoExecutionException {
        // First, before any utils or codegen class can load: record what the plugin realm's jars contained.
        List<Artifact> artifacts = ClasspathStatListing.classpathArtifacts(plugin);
        if (!realmState.realmStartRecorded()) {
            realmState.recordRealmStart(ClasspathStatListing.takeSafely(artifacts));
        }

        Path output = Paths.get(outputDirectory).toAbsolutePath();
        InputsFingerprintCalculator calculator =
            new InputsFingerprintCalculator(configuration(output), environment(), realmState,
                                            InputsFingerprintCalculator.sessionKey(sessionStartTime, artifacts),
                                            InputsFingerprintCalculator.classpathHashing(artifacts));
        IncrementalGeneration incremental =
            new IncrementalGeneration(calculator, output, buildDirectory == null ? null : buildDirectory.toPath(), getLog());
        GeneratedOutputDirectories outputs = incremental.outputs();

        incremental.run(forceGenerate,
                        () -> new ServiceCodeGeneration(outputs.sources(), outputs.resources(), outputs.tests(),
                                                        codeGenResources, writeIntermediateModel, writeValidationReport,
                                                        getLog()).generateAll(),
                        new ProjectSourceRoots(project));
    }

    private InputsFingerprintCalculator.Configuration configuration(Path output) {
        String pluginId = plugin == null ? "unresolved"
                                         : plugin.getGroupId() + ":" + plugin.getArtifactId() + ":" + plugin.getVersion();
        return new InputsFingerprintCalculator.Configuration(
            project.getGroupId() + ":" + project.getArtifactId() + ":" + project.getVersion(),
            pluginId,
            codeGenResources.toPath(),
            output,
            writeIntermediateModel,
            writeValidationReport,
            project.getBasedir() == null ? null : project.getBasedir().toPath());
    }

    private InputsFingerprintCalculator.Environment environment() {
        return new InputsFingerprintCalculator.Environment(javaVersion,
                                                           javaVendor,
                                                           osName,
                                                           System.lineSeparator(),
                                                           Charset.defaultCharset().name(),
                                                           Locale.getDefault().toString(),
                                                           Locale.getDefault(Locale.Category.FORMAT).toString());
    }

    private static final class ProjectSourceRoots implements SourceRootSink {
        private final MavenProject project;

        private ProjectSourceRoots(MavenProject project) {
            this.project = project;
        }

        @Override
        public void addCompileSourceRoot(String path) {
            project.addCompileSourceRoot(path);
        }

        @Override
        public void addTestCompileSourceRoot(String path) {
            project.addTestCompileSourceRoot(path);
        }
    }
}
