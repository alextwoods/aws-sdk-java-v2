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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static software.amazon.awssdk.codegen.maven.plugin.SmithyTestModule.containsFileEndingWith;
import static software.amazon.awssdk.codegen.maven.plugin.SmithyTestModule.project;
import static software.amazon.awssdk.codegen.maven.plugin.SmithyTestModule.write;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The {@code schemaSerde} gate of {@link GenerationMojo}: a C2J service generates with marshallers unless its
 * {@code customization.config} sets {@code schemaSerde}, which generates it through the codegen pipeline with
 * schema-based serialization.
 */
class GenerationMojoSchemaSerdeTest {
    private static final String C2J_MODEL =
        "{\n"
        + "  \"version\": \"2.0\",\n"
        + "  \"metadata\": {\n"
        + "    \"apiVersion\": \"2024-01-01\", \"endpointPrefix\": \"thing\", \"jsonVersion\": \"1.1\",\n"
        + "    \"protocol\": \"json\", \"protocols\": [\"json\"], \"serviceFullName\": \"Thing Service\",\n"
        + "    \"serviceId\": \"Thing\", \"signatureVersion\": \"v4\", \"targetPrefix\": \"ThingService\",\n"
        + "    \"uid\": \"thing-2024-01-01\"\n"
        + "  },\n"
        + "  \"operations\": {\n"
        + "    \"GetThing\": { \"name\": \"GetThing\", \"http\": { \"method\": \"POST\", \"requestUri\": \"/\" },\n"
        + "      \"input\": { \"shape\": \"GetThingRequest\" }, \"output\": { \"shape\": \"GetThingResponse\" } }\n"
        + "  },\n"
        + "  \"shapes\": {\n"
        + "    \"GetThingRequest\": { \"type\": \"structure\", \"members\": { \"Name\": { \"shape\": \"String\" } } },\n"
        + "    \"GetThingResponse\": { \"type\": \"structure\", \"members\": { \"Value\": { \"shape\": \"String\" } } },\n"
        + "    \"String\": { \"type\": \"string\" }\n"
        + "  }\n"
        + "}\n";

    @TempDir
    Path moduleDir;

    @Test
    void c2jModelWithoutSchemaSerde_isGeneratedWithMarshallers() throws Exception {
        writeService(moduleDir.resolve("src/main/resources/codegen-resources"), null);
        MavenProject project = project(moduleDir);

        mojo(project).execute();

        Path sources = moduleDir.resolve("target/generated-sources/sdk");
        assertThat(containsFileEndingWith(sources, "DefaultThingClient.java")).isTrue();
        assertThat(containsFileEndingWith(sources, "GetThingRequestMarshaller.java")).isTrue();
        assertThat(containsFileEndingWith(sources, "ThingOperations.java")).isFalse();
        assertThat(moduleDir.resolve("target/c2j-conversion-gaps")).doesNotExist();
        assertThat(project.getCompileSourceRoots()).contains(sources.toAbsolutePath().toString());
    }

    @Test
    void c2jModelWithSchemaSerde_isGeneratedThroughTheCodegenPipelineWithoutMarshallers() throws Exception {
        writeService(moduleDir.resolve("src/main/resources/codegen-resources"), "{\"schemaSerde\": true}");
        MavenProject project = project(moduleDir);

        mojo(project).execute();

        Path sources = moduleDir.resolve("target/generated-sources/sdk");
        assertThat(containsFileEndingWith(sources, "DefaultThingClient.java")).isTrue();
        assertThat(containsFileEndingWith(sources, "ThingOperations.java")).isTrue();
        assertThat(containsFileEndingWith(sources, "GetThingRequestMarshaller.java")).isFalse();
        assertThat(new String(Files.readAllBytes(find(sources, "DefaultThingClient.java"))))
            .contains("clientProtocol.executionParams(ThingOperations.getThing())");
        assertThat(moduleDir.resolve("target/c2j-conversion-gaps/thing-module.json")).exists();
        assertThat(project.getCompileSourceRoots()).contains(sources.toAbsolutePath().toString());
    }

    @Test
    void moduleWithSchemaSerdeOnlyForSomeServices_failsTheBuild() throws Exception {
        Path resources = moduleDir.resolve("src/main/resources/codegen-resources");
        writeService(resources.resolve("thing"), "{\"schemaSerde\": true}");
        writeService(resources.resolve("other"), null);

        assertThatThrownBy(() -> mojo(project(moduleDir)).execute())
            .isInstanceOf(MojoExecutionException.class)
            .hasMessageContaining("schemaSerde must be set")
            .hasMessageContaining("it is set for 1 of 2");
        assertThat(moduleDir.resolve("target/generated-sources")).doesNotExist();
    }

    private static void writeService(Path directory, String customizationConfig) throws Exception {
        Files.createDirectories(directory);
        write(directory.resolve("service-2.json"), C2J_MODEL);
        if (customizationConfig != null) {
            write(directory.resolve("customization.config"), customizationConfig);
        }
    }

    private static Path find(Path root, String suffix) throws Exception {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(p -> p.toString().endsWith(suffix)).findFirst().orElseThrow(AssertionError::new);
        }
    }

    private GenerationMojo mojo(MavenProject project) throws Exception {
        project.setArtifactId("thing-module");
        GenerationMojo mojo = new GenerationMojo();
        // Maven injects these private @Parameter fields at runtime.
        setField(mojo, "project", project);
        setField(mojo, "outputDirectory", moduleDir.resolve("target").toString());
        setField(mojo, "codeGenResources", moduleDir.resolve("src/main/resources/codegen-resources").toFile());
        setField(mojo, "smithyModelDirectory", moduleDir.resolve("model").toFile());
        return mojo;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
