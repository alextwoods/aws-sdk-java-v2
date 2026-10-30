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

package software.amazon.awssdk.codegen.poet.paginators;

import static org.hamcrest.MatcherAssert.assertThat;
import static software.amazon.awssdk.codegen.poet.PoetMatchers.generatesTo;

import java.util.Collections;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.codegen.model.config.customization.CustomizationConfig;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.model.service.PaginatorDefinition;
import software.amazon.awssdk.codegen.poet.ClassSpec;
import software.amazon.awssdk.codegen.poet.schema.SchemaCodegen;
import software.amazon.awssdk.codegen.schema.TraitInitializers;
import software.amazon.awssdk.codegen.smithy.SmithyIntermediateModelBuilder;
import software.amazon.awssdk.codegen.smithy.SmithyModels;
import software.amazon.smithy.model.Model;

/**
 * Paginators of a schema-enabled service, built as {@code PaginatorsGeneratorTasks} builds them: string tokens page
 * through {@code SchemaPageFetcher}, an enum token keeps the generated nested page fetcher.
 */
class SchemaPaginatorsTest {
    private static final String MODEL =
        "$version: \"2.0\"\nnamespace demo\n\n"
        + "use aws.api#service\n"
        + "use aws.auth#sigv4\n"
        + "use aws.protocols#restJson1\n"
        + "@service(sdkId: \"Demo\")\n"
        + "@sigv4(name: \"demo\")\n"
        + "@restJson1\n"
        + "service DemoService { version: \"2024-01-01\", operations: [ListThings, ListThingsByColor] }\n"
        + "@readonly @http(method: \"GET\", uri: \"/things\")\n"
        + "@paginated(inputToken: \"NextToken\", outputToken: \"NextToken\", items: \"Things\", pageSize: \"MaxResults\")\n"
        + "operation ListThings { input: ListThingsRequest, output: ListThingsResponse }\n"
        + "@readonly @http(method: \"GET\", uri: \"/things-by-color\")\n"
        + "operation ListThingsByColor { input: ListThingsByColorRequest, output: ListThingsByColorResponse }\n"
        + "structure ListThingsRequest {\n"
        + "  @httpQuery(\"next\") NextToken: String\n"
        + "  @httpQuery(\"max\") MaxResults: Integer\n"
        + "}\n"
        + "structure ListThingsResponse { NextToken: String, Things: ThingList }\n"
        + "structure ListThingsByColorRequest { @httpQuery(\"start\") StartColor: Color }\n"
        + "structure ListThingsByColorResponse { NextColor: Color, Things: ThingList }\n"
        + "structure Thing { Name: String }\n"
        + "list ThingList { member: Thing }\n"
        + "enum Color { RED, GREEN }\n";

    private static IntermediateModel model;
    private static SchemaCodegen codegen;

    @BeforeAll
    static void generate() {
        Model smithy = Model.assembler()
                            .discoverModels(Model.class.getClassLoader())
                            .addUnparsedModel("demo.smithy", MODEL)
                            .assemble()
                            .unwrap();
        model = new SmithyIntermediateModelBuilder(SmithyModels.builder()
                                                               .model(smithy)
                                                               .customizationConfig(CustomizationConfig.create())
                                                               .build())
            .build();
        // Smithy's @paginated only allows string and map tokens; a C2J paginators-1.json can name enum tokens (Route 53
        // ListResourceRecordSets), so this paginator is added as the C2J route reads it.
        PaginatorDefinition byColor = new PaginatorDefinition();
        byColor.setInputToken(Collections.singletonList("StartColor"));
        byColor.setOutputToken(Collections.singletonList("NextColor"));
        byColor.setResultKey(Collections.singletonList("Things"));
        model.getPaginators().put("ListThingsByColor", byColor);
        codegen = SchemaCodegen.create(model, TraitInitializers.load(SchemaPaginatorsTest.class.getClassLoader()));
    }

    @Test
    void stringTokens_syncPaginator_usesSchemaPageFetcher() {
        assertThat(syncPaginator("ListThings"), generatesTo("schemaserde/listthingsiterable.java"));
    }

    @Test
    void stringTokens_asyncPaginator_usesSchemaPageFetcher() {
        assertThat(asyncPaginator("ListThings"), generatesTo("schemaserde/listthingspublisher.java"));
    }

    @Test
    void enumToken_syncPaginator_keepsTheGeneratedPageFetcher() {
        assertThat(syncPaginator("ListThingsByColor"), generatesTo("schemaserde/listthingsbycoloriterable.java"));
    }

    private static ClassSpec syncPaginator(String operation) {
        return new SyncResponseClassSpec(model, operation, model.getPaginators().get(operation), codegen.serde());
    }

    private static ClassSpec asyncPaginator(String operation) {
        return new AsyncResponseClassSpec(model, operation, model.getPaginators().get(operation), codegen.serde());
    }
}
