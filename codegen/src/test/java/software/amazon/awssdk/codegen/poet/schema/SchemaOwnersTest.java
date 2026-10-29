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

package software.amazon.awssdk.codegen.poet.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.poet.schema.SchemaOwners.Kind;
import software.amazon.awssdk.codegen.poet.schema.SchemaOwners.Owner;
import software.amazon.awssdk.codegen.schema.SchemaCodegenException;
import software.amazon.awssdk.codegen.schema.TraitInitializers;
import software.amazon.smithy.model.shapes.ShapeId;

/**
 * Owner assignment of the shape-local schema layout (cold-start design 2.4): one case per rule, the anchor cases and
 * the rule 6 size fallback, on the {@code layout.smithy} model and small models of their own.
 */
class SchemaOwnersTest {
    private static final String NS = "layout.test";
    private static final String CLASH_PREFIX = "$version: \"2.0\"\nnamespace clash\n\n";
    private static final String CLASH_SERVICE = CLASH_PREFIX + "use aws.api#service\nuse smithy.protocols#rpcv2Cbor\n"
                                                + "@service(sdkId: \"Clash\")\n@rpcv2Cbor\n"
                                                + "service ClashService { version: \"2024-01-01\", operations: [Put] }\n"
                                                + "operation Put { input: PutInput }\n";
    private static final String CLASH_SHAPES = "structure PutInput { Boxes: MItems, All: Schema }\n"
                                               + "list MItems { member: Box }\n"
                                               + "list Schema { member: Box }\n"
                                               + "structure Box { Items: String }\n";
    private static final TraitInitializers INITIALIZERS = TraitInitializers.load(SchemaOwnersTest.class.getClassLoader());

    private static SchemaCodegen hl;

    @BeforeAll
    static void generate() {
        hl = generate(SchemaLayoutTest.intermediateModel(SchemaLayoutTest.resource("layout.smithy")),
                      SchemaLayout.SHAPE_LOCAL);
    }

    @Test
    void rule1_recursiveComponent_goesToOneSccHolder() {
        Owner treeA = owner(hl, "TreeA");
        assertThat(treeA.kind()).isEqualTo(Kind.SCC_HOLDER);
        assertThat(treeA.className().simpleNames()).containsExactly("LayoutSchemaHolders", "Scc0");
        assertThat(owner(hl, "TreeB")).isSameAs(treeA);
        assertThat(owner(hl, "TreeAList")).isSameAs(treeA);
        assertThat(treeA.selfField()).isNull();
    }

    @Test
    void rule2_structureWithAModelClass_goesToItsClass() {
        assertClassOwner(hl, "GetTreeInput", Kind.MODEL_CLASS, "GetTreeRequest");
        assertClassOwner(hl, "GetTreeOutput", Kind.MODEL_CLASS, "GetTreeResponse");
        assertClassOwner(hl, "Leaf", Kind.MODEL_CLASS, "Leaf");
        assertClassOwner(hl, "Choice", Kind.MODEL_CLASS, "Choice");
        assertClassOwner(hl, "Failure", Kind.MODEL_CLASS, "FailureException");
    }

    @Test
    void rule3_structureWithoutAClass_goesToASingleHolder() {
        Owner toggle = owner(hl, "ToggleInput");
        assertThat(toggle.kind()).isEqualTo(Kind.SINGLE_HOLDER);
        assertThat(toggle.className().simpleNames().get(0)).isEqualTo("LayoutSchemaHolders");
        assertThat(toggle.className().simpleName()).startsWith("H");
        assertThat(toggle.fields()).hasSize(1);
    }

    @Test
    void rule4_containerIsHostedByItsAnchorsOwner_followingNestedContainers() {
        Owner leaf = owner(hl, "Leaf");
        // A list of a structure, and a list of a list of it.
        assertThat(owner(hl, "LeafList")).isSameAs(leaf);
        assertThat(owner(hl, "LeafGrid")).isSameAs(leaf);
        assertThat(names(leaf)).containsExactly("LEAF", "LEAF_LIST", "LEAF_GRID");
        // A list of a structure of a recursive component, itself not recursive.
        assertThat(owner(hl, "TreeBList")).isSameAs(owner(hl, "TreeA"));
    }

    @Test
    void rule4_containerAnchoredOnAClassLessStructure_isHostedInItsHolder() {
        // A BigInteger member keeps Big on the previous generated code, so Big has no class with schema serde members.
        String model = "$version: \"2.0\"\nnamespace classless\n\nuse aws.api#service\n"
                       + "use smithy.protocols#rpcv2Cbor\n"
                       + "@service(sdkId: \"Classless\")\n@rpcv2Cbor\n"
                       + "service ClasslessService { version: \"2024-01-01\", operations: [Put] }\n"
                       + "operation Put { input: PutInput }\n"
                       + "structure PutInput { Bigs: BigList }\n"
                       + "list BigList { member: Big }\n"
                       + "structure Big { V: BigInteger }\n";
        SchemaCodegen codegen = generate(SchemaLayoutTest.intermediateModel(model), SchemaLayout.SHAPE_LOCAL);
        Owner big = owner(codegen, "classless", "Big");
        assertThat(big.kind()).isEqualTo(Kind.SINGLE_HOLDER);
        assertThat(owner(codegen, "classless", "BigList")).isSameAs(big);
    }

    @Test
    void rule5_enumsScalarsAndContainersWithoutAnAnchor_goToLeafPartitions() {
        assertThat(owner(hl, "Color").kind()).isEqualTo(Kind.LEAF_PARTITION);
        assertThat(owner(hl, "Shade").kind()).isEqualTo(Kind.LEAF_PARTITION);
        assertThat(owner(hl, "NameList").kind()).isEqualTo(Kind.LEAF_PARTITION);
        // A map whose value and key are both leaves.
        assertThat(owner(hl, "TagMap").kind()).isEqualTo(Kind.LEAF_PARTITION);
        assertThat(owner(hl, "NameList").className()).isEqualTo(hl.schemas().partitionClass(0));
        // A map with a scalar value and an enum key, and a list of enums.
        assertThat(owner(hl, "ColorCounts").kind()).isEqualTo(Kind.LEAF_PARTITION);
        assertThat(owner(hl, "ColorList").kind()).isEqualTo(Kind.LEAF_PARTITION);
        assertThat(hl.order().partitions().get(0)).extracting(SchemaFieldOrder.SchemaField::fieldName)
                                                  .contains("COLOR", "SHADE", "COLOR_LIST", "COLOR_COUNTS",
                                                            "NAME_LIST", "TAG_MAP");
    }

    @Test
    void leafPartitions_holdOnlyLeafFields_andOtherFieldsHaveNoPartition() {
        for (SchemaFieldOrder.SchemaField field : hl.order().fields()) {
            boolean leaf = hl.schemas().owners().owner(field).kind() == Kind.LEAF_PARTITION;
            assertThat(field.partition() >= 0).as(field.toString()).isEqualTo(leaf);
        }
    }

    @Test
    void rule6_structureOverBudget_movesToItsOwnHolder() {
        // 40 bytes per member constant of the class plus about 9 per member of the schema put 1,100 members over the
        // 48 KB budget.
        StringBuilder model = new StringBuilder();
        model.append("$version: \"2.0\"\nnamespace big\n\nuse aws.api#service\nuse smithy.protocols#rpcv2Cbor\n")
             .append("@service(sdkId: \"Big\")\n@rpcv2Cbor\n")
             .append("service BigService { version: \"2024-01-01\", operations: [Put] }\n")
             .append("operation Put { input: PutInput }\n")
             .append("structure PutInput { Large: Large, Small: Small, Larges: LargeList }\n")
             .append("list LargeList { member: Large }\n")
             .append(structureShape("Large", 1100))
             .append(structureShape("Small", 10));
        SchemaCodegen codegen = generate(SchemaLayoutTest.intermediateModel(model.toString()), SchemaLayout.SHAPE_LOCAL);
        SchemaOwners owners = codegen.schemas().owners();

        Owner large = owner(codegen, "big", "Large");
        assertThat(large.kind()).isEqualTo(Kind.SINGLE_HOLDER);
        assertThat(large.fields()).extracting(SchemaFieldOrder.SchemaField::fieldName)
                                  .containsExactly("LARGE", "LARGE_LIST");
        assertThat(owners.moves()).isEqualTo(1);
        assertThat(owner(codegen, "big", "Small").kind()).isEqualTo(Kind.MODEL_CLASS);
        // 40 bytes per member constant, plus the schema's own estimate.
        assertThat(owner(codegen, "big", "Small").estimatedSize())
            .isGreaterThan(10L * SchemaOwners.STATIC_FIELD_BYTES)
            .isLessThan(SchemaCodegen.DEFAULT_PARTITION_BUDGET);
    }

    @Test
    void hostedFieldNamedLikeAFieldOfItsClass_isRenamedWithASchemaSuffix() {
        // MItems and Schema are hosted in Box, which already declares M_ITEMS (for its member Items) and SCHEMA.
        IntermediateModel clash = SchemaLayoutTest.intermediateModel(CLASH_SERVICE + CLASH_SHAPES);
        SchemaCodegen codegen = generate(clash, SchemaLayout.SHAPE_LOCAL);
        assertThat(hostedName(codegen, "clash", "MItems")).isEqualTo("M_ITEMS_SCHEMA");
        assertThat(hostedName(codegen, "clash", "Schema")).isEqualTo("SCHEMA_SCHEMA");
        assertThat(hostedName(codegen, "clash", "Box")).isEqualTo("SCHEMA");
        assertThat(owner(codegen, "clash", "MItems")).isSameAs(owner(codegen, "clash", "Box"));
        assertThat(codegen.schemas().owners().renames()).isEqualTo(2);

        SchemaCodegen partitions = generate(clash, SchemaLayout.PARTITIONS);
        assertThat(partitions.order().field(ShapeId.fromParts("clash", "MItems")).fieldName()).isEqualTo("M_ITEMS");
    }

    @Test
    void renameCandidateTakenByAnotherHostedField_getsTheNextSuffix() {
        IntermediateModel collision = SchemaLayoutTest.intermediateModel(SchemaLayoutTest.resource("collision.smithy"));
        SchemaCodegen codegen = generate(collision, SchemaLayout.SHAPE_LOCAL);
        String ns = "collision.test";
        assertThat(hostedName(codegen, ns, "MItemsSchema")).isEqualTo("M_ITEMS_SCHEMA");
        assertThat(hostedName(codegen, ns, "MItems")).isEqualTo("M_ITEMS_SCHEMA_2");
        assertThat(hostedName(codegen, ns, "Schema")).isEqualTo("SCHEMA_SCHEMA");
        // Hosted by GetObjectInput's model class; only the GetObjectRequest copy declares GREEDY_SDK_FIELDS.
        assertThat(owner(codegen, ns, "GreedySdkFields").className().simpleName()).isEqualTo("GetObjectInput");
        assertThat(hostedName(codegen, ns, "GreedySdkFields")).isEqualTo("GREEDY_SDK_FIELDS");
        assertThat(codegen.schemas().owners().renames()).isEqualTo(2);
    }

    @Test
    void modelClassFieldNames_includeEveryFieldTheClassDeclares() {
        String model = "$version: \"2.0\"\nnamespace greedy\n\nuse aws.api#service\nuse aws.protocols#restJson1\n"
                       + "@service(sdkId: \"Greedy\")\n@restJson1\n"
                       + "service GreedyService { version: \"2024-01-01\", operations: [GetObject] }\n"
                       + "@idempotent\n@http(method: \"PUT\", uri: \"/objects/{Key+}\")\n"
                       + "operation GetObject { input: GetObjectInput }\n"
                       + "structure GetObjectInput { @httpLabel @required Key: String, Pick: Choice }\n"
                       + "union Choice { Text: String }\n";
        SchemaCodegen codegen = generate(SchemaLayoutTest.intermediateModel(model), SchemaLayout.SHAPE_LOCAL);
        assertThat(codegen.serde().modelClassFieldNames(ShapeId.fromParts("greedy", "GetObjectInput")))
            .containsExactlyInAnyOrder("SCHEMA", "M_KEY", "M_PICK", "serialVersionUID", "GREEDY_SDK_FIELDS", "key",
                                       "pick");
        assertThat(codegen.serde().modelClassFieldNames(ShapeId.fromParts("greedy", "Choice")))
            .containsExactlyInAnyOrder("SCHEMA", "M_TEXT", "serialVersionUID", "text", "type");
    }

    @Test
    void renames_dependOnlyOnTheModel_notOnTheOrderOfItsFiles() {
        Map<ShapeId, String> forward = ownerNames(generate(SchemaLayoutTest.intermediateModel(
            Arrays.asList(CLASH_SERVICE, CLASH_PREFIX + CLASH_SHAPES)), SchemaLayout.SHAPE_LOCAL));
        Map<ShapeId, String> reverse = ownerNames(generate(SchemaLayoutTest.intermediateModel(
            Arrays.asList(CLASH_PREFIX + CLASH_SHAPES, CLASH_SERVICE)), SchemaLayout.SHAPE_LOCAL));
        assertThat(reverse).isEqualTo(forward);
        assertThat(forward).containsEntry(ShapeId.fromParts("clash", "MItems"), "Box.M_ITEMS_SCHEMA")
                           .containsEntry(ShapeId.fromParts("clash", "Schema"), "Box.SCHEMA_SCHEMA");
    }

    @Test
    void checkAcyclic_namesTheCycle() {
        Map<String, List<String>> graph = new LinkedHashMap<>();
        graph.put("A", Collections.singletonList("B"));
        graph.put("B", Arrays.asList("C", "D"));
        graph.put("C", Collections.emptyList());
        graph.put("D", Collections.singletonList("B"));
        assertThatThrownBy(() -> SchemaOwners.checkAcyclic(graph, Function.identity()))
            .isInstanceOf(SchemaCodegenException.class)
            .hasMessage("Schema owner cycle: B -> D -> B");

        graph.put("D", Collections.singletonList("C"));
        SchemaOwners.checkAcyclic(graph, Function.identity());
    }

    private static String structureShape(String name, int members) {
        StringBuilder shape = new StringBuilder("structure ").append(name).append(" {\n");
        for (int i = 0; i < members; i++) {
            shape.append("  V").append(i).append(": Integer\n");
        }
        return shape.append("}\n").toString();
    }

    static SchemaCodegen generate(IntermediateModel model, SchemaLayout layout) {
        return SchemaCodegen.builderFor(model, INITIALIZERS).schemaLayout(layout).build();
    }

    private static Owner owner(SchemaCodegen codegen, String name) {
        return owner(codegen, NS, name);
    }

    private static Owner owner(SchemaCodegen codegen, String namespace, String name) {
        SchemaFieldOrder.SchemaField field = codegen.order().field(ShapeId.fromParts(namespace, name));
        assertThat(field).as(name).isNotNull();
        return codegen.schemas().owners().owner(field);
    }

    private static void assertClassOwner(SchemaCodegen codegen, String shape, Kind kind, String className) {
        Owner owner = owner(codegen, shape);
        assertThat(owner.kind()).as(shape).isEqualTo(kind);
        assertThat(owner.className().simpleName()).as(shape).isEqualTo(className);
        assertThat(owner.selfField().shape().getId()).as(shape).isEqualTo(ShapeId.fromParts(NS, shape));
        assertThat(codegen.schemas().owners().classOwner(owner.className())).isSameAs(owner);
    }

    private static String hostedName(SchemaCodegen codegen, String namespace, String name) {
        return codegen.schemas().owners().fieldName(codegen.order().field(ShapeId.fromParts(namespace, name)));
    }

    /**
     * Each field's owner and name in it, as {@code Owner.NAME}.
     */
    private static Map<ShapeId, String> ownerNames(SchemaCodegen codegen) {
        Map<ShapeId, String> result = new TreeMap<>();
        SchemaOwners owners = codegen.schemas().owners();
        for (SchemaFieldOrder.SchemaField field : codegen.order().fields()) {
            result.put(field.shape().getId(), owners.owner(field) + "." + owners.fieldName(field));
        }
        return result;
    }

    private static List<String> names(Owner owner) {
        List<String> names = new ArrayList<>();
        for (SchemaFieldOrder.SchemaField field : owner.fields()) {
            names.add(field.fieldName());
        }
        return names;
    }
}
