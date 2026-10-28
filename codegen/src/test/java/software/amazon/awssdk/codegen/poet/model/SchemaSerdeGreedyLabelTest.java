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

package software.amazon.awssdk.codegen.poet.model;

import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.codegen.poet.PoetMatchers.generatesTo;

import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.hamcrest.MatcherAssert;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.codegen.model.config.customization.CustomizationConfig;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.poet.schema.SchemaCodegen;
import software.amazon.awssdk.codegen.schema.RuntimeCompiler;
import software.amazon.awssdk.codegen.schema.TraitInitializers;
import software.amazon.awssdk.codegen.smithy.SmithyIntermediateModelBuilder;
import software.amazon.awssdk.codegen.smithy.SmithyModels;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.core.SdkPojo;
import software.amazon.awssdk.core.protocol.MarshallLocation;
import software.amazon.smithy.model.Model;

/**
 * A request member bound to a greedy URI label ({@code {Key+}}) gets a {@code GREEDY_PATH} field from the
 * schema-derived {@code sdkFields()}, as the C2J route's {@code SdkField} constant had, so the legacy marshallers expand
 * the label without escaping {@code /}.
 */
class SchemaSerdeGreedyLabelTest {
    private static final String PACKAGE = "software.amazon.awssdk.services.greedy.model";
    private static final String MODEL =
        "$version: \"2.0\"\nnamespace greedy\n\n"
        + "use aws.api#service\n"
        + "use aws.auth#sigv4\n"
        + "use aws.protocols#restXml\n"
        + "@service(sdkId: \"Greedy\")\n"
        + "@sigv4(name: \"greedy\")\n"
        + "@restXml\n"
        + "service GreedyService { version: \"2024-01-01\", operations: [GetObject, GetBucket] }\n"
        + "@http(method: \"GET\", uri: \"/{Bucket}/{Key+}\")\n"
        + "operation GetObject { input: GetObjectRequest, output: GetObjectResponse }\n"
        + "@http(method: \"GET\", uri: \"/{Bucket}\")\n"
        + "operation GetBucket { input: GetBucketRequest }\n"
        + "structure GetObjectRequest {\n"
        + "  @required @httpLabel Bucket: String\n"
        + "  @required @httpLabel Key: String\n"
        + "  @httpQuery(\"v\") Version: String\n"
        + "}\n"
        + "structure GetObjectResponse { @httpHeader(\"x-key\") Key: String }\n"
        + "structure GetBucketRequest { @required @httpLabel Bucket: String }\n";

    private static IntermediateModel model;
    private static SchemaCodegen codegen;

    @TempDir
    Path dir;

    @BeforeAll
    static void generate() {
        Model smithy = Model.assembler()
                            .discoverModels(Model.class.getClassLoader())
                            .addUnparsedModel("greedy.smithy", MODEL)
                            .assemble()
                            .unwrap();
        model = new SmithyIntermediateModelBuilder(SmithyModels.builder()
                                                               .model(smithy)
                                                               .customizationConfig(CustomizationConfig.create())
                                                               .build())
            .build();
        codegen = SchemaCodegen.create(model, TraitInitializers.load(SchemaSerdeGreedyLabelTest.class.getClassLoader()));
    }

    @Test
    void greedyLabelRequest_matchesGoldenFile() {
        MatcherAssert.assertThat(ModelPackageCompiler.modelClass(model, codegen, "GetObjectRequest"),
                                 generatesTo("schemaserde/getobjectrequest.java"));
    }

    @Test
    void generatedFields_haveGreedyPathOnlyForTheGreedyLabel() throws Exception {
        try (URLClassLoader loader = RuntimeCompiler.classLoader(ModelPackageCompiler.compile(model, codegen, dir))) {
            Map<String, MarshallLocation> request = locations(loader, "GetObjectRequest");
            assertThat(request).containsEntry("Key", MarshallLocation.GREEDY_PATH)
                               .containsEntry("Bucket", MarshallLocation.PATH)
                               .containsEntry("Version", MarshallLocation.QUERY_PARAM);
            assertThat(locations(loader, "GetBucketRequest")).containsEntry("Bucket", MarshallLocation.PATH);
            assertThat(locations(loader, "GetObjectResponse")).containsEntry("Key", MarshallLocation.HEADER);

            // The builder reports the same fields as the class.
            Class<?> requestClass = loader.loadClass(PACKAGE + ".GetObjectRequest");
            SdkPojo builder = (SdkPojo) requestClass.getMethod("builder").invoke(null);
            assertThat(builder.sdkFieldNameToField().get("Key").location()).isEqualTo(MarshallLocation.GREEDY_PATH);
        }
    }

    private static Map<String, MarshallLocation> locations(URLClassLoader loader, String className) throws Exception {
        Class<?> type = loader.loadClass(PACKAGE + "." + className);
        SdkPojo pojo = (SdkPojo) type.getMethod("builder").invoke(null);
        List<SdkField<?>> fields = pojo.sdkFields();
        Map<String, MarshallLocation> locations = new LinkedHashMap<>();
        for (SdkField<?> field : fields) {
            locations.put(field.memberName(), field.location());
        }
        return locations;
    }
}
