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
 * Owner assignment of the shape-local schema layout (design 2.4): one case per rule, the anchor cases and the rule 7
 * size fallback, on the {@code layout.smithy} model and small models of their own.
 */
class SchemaOwnersTest {
    private static final String NS = "layout.test";
    private static final TraitInitializers INITIALIZERS = TraitInitializers.load(SchemaOwnersTest.class.getClassLoader());

    private static IntermediateModel layout;
    private static SchemaCodegen h;
    private static SchemaCodegen hl;

    @BeforeAll
    static void generate() {
        layout = SchemaLayoutTest.intermediateModel(SchemaLayoutTest.resource("layout.smithy"));
        h = generate(layout, LayoutArm.H);
        hl = generate(layout, LayoutArm.HL);
    }

    @Test
    void rule1_recursiveComponent_goesToOneSccHolder() {
        for (SchemaCodegen codegen : Arrays.asList(h, hl)) {
            Owner treeA = owner(codegen, "TreeA");
            assertThat(treeA.kind()).isEqualTo(Kind.SCC_HOLDER);
            assertThat(treeA.className().simpleNames()).containsExactly("LayoutSchemaHolders", "Scc0");
            assertThat(owner(codegen, "TreeB")).isSameAs(treeA);
            assertThat(owner(codegen, "TreeAList")).isSameAs(treeA);
            assertThat(treeA.selfField()).isNull();
        }
    }

    @Test
    void rule2_structureWithAModelClass_goesToItsClass() {
        for (SchemaCodegen codegen : Arrays.asList(h, hl)) {
            assertClassOwner(codegen, "GetTreeInput", Kind.MODEL_CLASS, "GetTreeRequest");
            assertClassOwner(codegen, "GetTreeOutput", Kind.MODEL_CLASS, "GetTreeResponse");
            assertClassOwner(codegen, "Leaf", Kind.MODEL_CLASS, "Leaf");
            assertClassOwner(codegen, "Choice", Kind.MODEL_CLASS, "Choice");
            assertClassOwner(codegen, "Failure", Kind.MODEL_CLASS, "FailureException");
        }
    }

    @Test
    void rule3_enumWithAnEnumClass_goesToItsClassUnderEagerAndToALeafUnderLazy() {
        assertClassOwner(h, "Color", Kind.ENUM_CLASS, "Color");
        assertClassOwner(h, "Shade", Kind.ENUM_CLASS, "Shade");
        assertThat(owner(hl, "Color").kind()).isEqualTo(Kind.LEAF_PARTITION);
        assertThat(owner(hl, "Shade").kind()).isEqualTo(Kind.LEAF_PARTITION);
    }

    @Test
    void rule4_structureWithoutAClass_goesToASingleHolder() {
        for (SchemaCodegen codegen : Arrays.asList(h, hl)) {
            Owner toggle = owner(codegen, "ToggleInput");
            assertThat(toggle.kind()).isEqualTo(Kind.SINGLE_HOLDER);
            assertThat(toggle.className().simpleNames().get(0)).isEqualTo("LayoutSchemaHolders");
            assertThat(toggle.className().simpleName()).startsWith("H");
            assertThat(toggle.fields()).hasSize(1);
        }
    }

    @Test
    void rule5_containerIsHostedByItsAnchorsOwner_followingNestedContainers() {
        for (SchemaCodegen codegen : Arrays.asList(h, hl)) {
            Owner leaf = owner(codegen, "Leaf");
            // A list of a structure, and a list of a list of it.
            assertThat(owner(codegen, "LeafList")).isSameAs(leaf);
            assertThat(owner(codegen, "LeafGrid")).isSameAs(leaf);
            assertThat(names(leaf)).containsExactly("LEAF", "LEAF_LIST", "LEAF_GRID");
            // A list of a structure of a recursive component, itself not recursive.
            assertThat(owner(codegen, "TreeBList")).isSameAs(owner(codegen, "TreeA"));
        }
    }

    @Test
    void rule5_containerAnchoredOnAnEnumClass_getsItsOwnSingleHolder() {
        Owner colors = owner(h, "ColorList");
        Owner counts = owner(h, "ColorCounts");
        assertThat(colors.kind()).isEqualTo(Kind.SINGLE_HOLDER);
        assertThat(counts.kind()).isEqualTo(Kind.SINGLE_HOLDER);
        assertThat(colors).isNotSameAs(counts);
        assertThat(colors.fields()).hasSize(1);
        // The enum class hosts only its own schema.
        assertThat(names(owner(h, "Color"))).containsExactly("COLOR");
    }

    @Test
    void rule6_scalarsAndContainersWithoutAnAnchor_goToLeafPartitions() {
        for (SchemaCodegen codegen : Arrays.asList(h, hl)) {
            assertThat(owner(codegen, "NameList").kind()).isEqualTo(Kind.LEAF_PARTITION);
            // A map whose value and key are both leaves.
            assertThat(owner(codegen, "TagMap").kind()).isEqualTo(Kind.LEAF_PARTITION);
            assertThat(owner(codegen, "NameList").className()).isEqualTo(codegen.schemas().partitionClass(0));
        }
        // A map with a scalar value and an enum key, and a list of enums, when enums are leaves.
        assertThat(owner(hl, "ColorCounts").kind()).isEqualTo(Kind.LEAF_PARTITION);
        assertThat(owner(hl, "ColorList").kind()).isEqualTo(Kind.LEAF_PARTITION);
        assertThat(h.order().partitions()).hasSize(1);
        assertThat(hl.order().partitions().get(0)).extracting(SchemaFieldOrder.SchemaField::fieldName)
                                                  .contains("COLOR", "SHADE", "COLOR_LIST", "COLOR_COUNTS",
                                                            "NAME_LIST", "TAG_MAP");
    }

    @Test
    void leafPartitions_holdOnlyLeafFields_andOtherFieldsHaveNoPartition() {
        for (SchemaCodegen codegen : Arrays.asList(h, hl)) {
            for (SchemaFieldOrder.SchemaField field : codegen.order().fields()) {
                boolean leaf = codegen.schemas().owners().owner(field).kind() == Kind.LEAF_PARTITION;
                assertThat(field.partition() >= 0).as(field.toString()).isEqualTo(leaf);
            }
        }
    }

    @Test
    void rule7_enumOverBudget_movesToItsOwnHolder() {
        StringBuilder model = new StringBuilder();
        model.append("$version: \"2.0\"\nnamespace big\n\nuse aws.api#service\nuse smithy.protocols#rpcv2Cbor\n")
             .append("@service(sdkId: \"Big\")\n@rpcv2Cbor\n")
             .append("service BigService { version: \"2024-01-01\", operations: [Put] }\n")
             .append("operation Put { input: PutInput }\n")
             .append("structure PutInput { Large: Large, Small: Small, Larges: LargeList }\n")
             .append("list LargeList { member: Large }\n")
             .append(enumShape("Large", 2000))
             .append(enumShape("Small", 10));
        SchemaCodegen codegen = generate(SchemaLayoutTest.intermediateModel(model.toString()), LayoutArm.H);
        SchemaOwners owners = codegen.schemas().owners();

        Owner large = owner(codegen, "big", "Large");
        assertThat(large.kind()).isEqualTo(Kind.SINGLE_HOLDER);
        assertThat(large.fields()).extracting(SchemaFieldOrder.SchemaField::fieldName)
                                  .containsExactly("LARGE", "LARGE_LIST");
        assertThat(owners.moves()).isEqualTo(1);
        assertThat(owner(codegen, "big", "Small").kind()).isEqualTo(Kind.ENUM_CLASS);
        // 19 bytes per constant and 40 per other static field, plus the schema's own estimate.
        assertThat(owner(codegen, "big", "Small").estimatedSize())
            .isGreaterThan(10L * SchemaOwners.ENUM_CONSTANT_BYTES + 2L * SchemaOwners.STATIC_FIELD_BYTES)
            .isLessThan(SchemaCodegen.DEFAULT_PARTITION_BUDGET);
    }

    @Test
    void rule5_containerAnchoredOnAClassLessStructure_isHostedInItsHolder() {
        // A BigInteger member keeps Big on the previous generated code, so Big has no class with schema serde members.
        String model = "$version: \"2.0\"\nnamespace classless\n\nuse aws.api#service\n"
                       + "use smithy.protocols#rpcv2Cbor\n"
                       + "@service(sdkId: \"Classless\")\n@rpcv2Cbor\n"
                       + "service ClasslessService { version: \"2024-01-01\", operations: [Put] }\n"
                       + "operation Put { input: PutInput }\n"
                       + "structure PutInput { Bigs: BigList }\n"
                       + "list BigList { member: Big }\n"
                       + "structure Big { V: BigInteger }\n";
        SchemaCodegen codegen = generate(SchemaLayoutTest.intermediateModel(model), LayoutArm.H);
        Owner big = owner(codegen, "classless", "Big");
        assertThat(big.kind()).isEqualTo(Kind.SINGLE_HOLDER);
        assertThat(owner(codegen, "classless", "BigList")).isSameAs(big);
    }

    @Test
    void hostedFieldNamedLikeAStaticOfItsClass_fails() {
        // MItems is hosted in Box, whose member Items already has the constant M_ITEMS.
        String model = "$version: \"2.0\"\nnamespace clash\n\nuse aws.api#service\nuse smithy.protocols#rpcv2Cbor\n"
                       + "@service(sdkId: \"Clash\")\n@rpcv2Cbor\n"
                       + "service ClashService { version: \"2024-01-01\", operations: [Put] }\n"
                       + "operation Put { input: PutInput }\n"
                       + "structure PutInput { Boxes: MItems }\n"
                       + "list MItems { member: Box }\n"
                       + "structure Box { Items: String }\n";
        IntermediateModel clash = SchemaLayoutTest.intermediateModel(model);
        assertThat(generate(clash, LayoutArm.P)).isNotNull();
        assertThatThrownBy(() -> generate(clash, LayoutArm.H))
            .isInstanceOf(SchemaCodegenException.class)
            .hasMessageContaining("clash#MItems")
            .hasMessageContaining("Box")
            .hasMessageContaining("M_ITEMS");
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

    private static String enumShape(String name, int constants) {
        StringBuilder shape = new StringBuilder("enum ").append(name).append(" {\n");
        for (int i = 0; i < constants; i++) {
            shape.append("  V").append(i).append('\n');
        }
        return shape.append("}\n").toString();
    }

    static SchemaCodegen generate(IntermediateModel model, LayoutArm arm) {
        return arm.configure(SchemaCodegen.builderFor(model, INITIALIZERS)).build();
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

    private static List<String> names(Owner owner) {
        List<String> names = new ArrayList<>();
        for (SchemaFieldOrder.SchemaField field : owner.fields()) {
            names.add(field.fieldName());
        }
        return names;
    }
}
