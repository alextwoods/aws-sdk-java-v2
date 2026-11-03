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

package software.amazon.awssdk.archtests.serde;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.archtests.ClassFiles;

/**
 * The schema-based clients and the client protocol adapters have no dependency on generated or legacy marshaller and
 * unmarshaller types. See {@link MarshallerDependencyScanner} for the rules.
 *
 * <p>It scans every class of the {@link #SCHEMA_BASED_SERVICES} JARs, and the {@link #ADAPTER_CLASSES} of
 * {@code http-client-protocol} with their nested, local and anonymous classes. The adapters implement the request
 * pipeline's {@link #PIPELINE_INTERFACES}, which are allowed for them.
 */
class NoMarshallerDependencyTest {

    /**
     * The services whose clients are fully routed through the client protocol adapters, by artifactId: the
     * {@code SCHEMA_BASED_MODULES} of {@code NoTransformPackageTest}, and the services with event-stream operations
     * that moved to schema serde.
     */
    static final List<String> SCHEMA_BASED_SERVICES =
        Collections.unmodifiableList(Arrays.asList("cloudwatch", "sqs", "secretsmanager", "account", "sns", "route53",
                                                   "bedrockruntime", "transcribestreaming", "cloudwatchlogs",
                                                   "kinesis"));

    /**
     * The classes of {@code http-client-protocol} that adapt a client protocol to the request pipeline, by internal
     * name.
     */
    static final List<String> ADAPTER_CLASSES = Collections.unmodifiableList(Arrays.asList(
        "software/amazon/awssdk/protocols/client/http/ClientProtocolHandlers",
        "software/amazon/awssdk/protocols/client/http/EventStreamBindings",
        "software/amazon/awssdk/protocols/client/http/SchemaEventStreamMessageDecoder"));

    /**
     * The request pipeline interfaces the adapters implement, by internal name.
     */
    static final List<String> PIPELINE_INTERFACES = Collections.unmodifiableList(Arrays.asList(
        "software/amazon/awssdk/core/runtime/transform/Marshaller",
        "software/amazon/awssdk/core/http/HttpResponseHandler"));

    @Test
    void scan_schemaBasedServiceJars_referenceNoMarshallerTypes() throws IOException {
        for (String artifactId : SCHEMA_BASED_SERVICES) {
            Path location = locate(artifactId);
            Map<String, byte[]> classes = ClassFiles.read(location);
            assertThat(classes).as("classes of %s (%s)", artifactId, location).isNotEmpty();

            assertThat(MarshallerDependencyScanner.create().scan(classes))
                .as("legacy serde references in %s (%s)", artifactId, location)
                .isEmpty();
        }
    }

    @Test
    void scan_clientProtocolAdapters_referenceNoMarshallerTypesButThePipelineInterfaces() throws IOException {
        Path location = locate("http-client-protocol");
        Map<String, byte[]> protocolClasses = ClassFiles.read(location);
        Map<String, byte[]> adapters = new TreeMap<>();
        for (String name : ADAPTER_CLASSES) {
            assertThat(protocolClasses).as("%s in %s", name, location).containsKey(name);
            protocolClasses.forEach((className, bytes) -> {
                if (className.equals(name) || className.startsWith(name + "$")) {
                    adapters.put(className, bytes);
                }
            });
        }

        assertThat(MarshallerDependencyScanner.allowingPipelineInterfaces(PIPELINE_INTERFACES).scan(adapters))
            .as("legacy serde references in the client protocol adapters (%s)", location)
            .isEmpty();
        assertThat(MarshallerDependencyScanner.create().scan(adapters))
            .as("without the allowance, the adapters are reported for the pipeline interfaces only")
            .isNotEmpty()
            .allMatch(v -> PIPELINE_INTERFACES.stream().anyMatch(i -> v.contains(i.replace('/', '.')))
                           || v.contains("ClientProtocolHandlers"));
    }

    static Path locate(String artifactId) throws IOException {
        Path location = ClassFiles.locateArtifact(artifactId);
        assertThat(location)
            .as("%s is not on the test classpath; add it to architecture-tests/pom.xml", artifactId)
            .isNotNull();
        return location;
    }
}
