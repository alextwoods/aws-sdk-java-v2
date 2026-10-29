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
import static software.amazon.awssdk.codegen.poet.PoetMatchers.generatesTo;

import com.squareup.javapoet.ClassName;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.hamcrest.MatcherAssert;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import software.amazon.awssdk.codegen.model.config.customization.CustomizationConfig;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.poet.ClassSpec;
import software.amazon.awssdk.codegen.poet.PoetUtils;
import software.amazon.awssdk.codegen.poet.model.ModelPackageCompiler;
import software.amazon.awssdk.codegen.poet.schema.SchemaFieldOrder.SchemaField;
import software.amazon.awssdk.codegen.schema.RuntimeCompiler;
import software.amazon.awssdk.codegen.schema.SchemaCodegenException;
import software.amazon.awssdk.codegen.schema.TraitInclusionConfig;
import software.amazon.awssdk.codegen.schema.TraitInclusionPolicy;
import software.amazon.awssdk.codegen.schema.TraitInitializers;
import software.amazon.awssdk.codegen.smithy.SmithyIntermediateModelBuilder;
import software.amazon.awssdk.codegen.smithy.SmithyModels;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.SchemaIndex;
import software.amazon.awssdk.schema.ShapeBuilder;
import software.amazon.awssdk.utils.IoUtils;
import software.amazon.smithy.model.Model;
import software.amazon.smithy.model.loader.ModelAssembler;
import software.amazon.smithy.model.shapes.MemberShape;
import software.amazon.smithy.model.shapes.ServiceShape;
import software.amazon.smithy.model.shapes.Shape;
import software.amazon.smithy.model.shapes.ShapeId;
import software.amazon.smithy.model.shapes.ShapeType;
import software.amazon.smithy.model.traits.EnumTrait;

/**
 * The schema layouts (cold-start design 2.1 to 2.5, 9): generates the {@code layout.smithy} model in each
 * {@link SchemaLayout}, compiles the model package with {@code --release 8} against the runtime, and checks that the
 * shape-local layout describes the same schema graph as the partitions layout, which classes building a schema loads
 * and initializes, the codegen failures, and which options produce which output.
 */
class SchemaLayoutTest {
    private static final String MODEL_PACKAGE = "software.amazon.awssdk.services.layout.model";
    private static final String NS = "layout.test";
    private static final TraitInitializers INITIALIZERS = TraitInitializers.load(SchemaLayoutTest.class.getClassLoader());
    /** A budget that splits the layout model into several partitions. */
    private static final int SMALL_BUDGET = 400;

    private static IntermediateModel model;

    @TempDir
    Path dir;

    @BeforeAll
    static void prepare() {
        model = intermediateModel(resource("layout.smithy"));
    }

    // Equivalence

    @ParameterizedTest
    @EnumSource(SchemaLayout.class)
    void everyLayout_describesTheSchemaGraphOfThePartitionsLayout(SchemaLayout layout) throws Exception {
        SchemaCodegen reference = generate(SchemaLayout.PARTITIONS, SchemaCodegen.DEFAULT_PARTITION_BUDGET);
        SchemaCodegen variant = generate(layout, SchemaCodegen.DEFAULT_PARTITION_BUDGET);
        Set<String> comparedIds = assertSameSchemaGraph(model, reference, variant);
        assertThat(comparedIds).contains(NS + "#TreeA", NS + "#TreeB", NS + "#TreeAList", NS + "#ColorCounts",
                                         NS + "#ColorList", NS + "#Choice", NS + "#ToggleInput", NS + "#Color",
                                         NS + "#LeafGrid", NS + "#Failure");
    }

    /**
     * Hosted fields renamed because their model class declares their natural names ({@code collision.smithy}) compile
     * and describe the schema graph of the partitions layout, which keeps the natural names.
     */
    @Test
    void shapeLocal_renamedHostedFields_compileAndDescribeThePartitionsGraph() throws Exception {
        IntermediateModel collision = intermediateModel(resource("collision.smithy"));
        SchemaCodegen reference = SchemaCodegen.builderFor(collision, INITIALIZERS)
                                               .schemaLayout(SchemaLayout.PARTITIONS)
                                               .build();
        SchemaCodegen variant = SchemaCodegen.builderFor(collision, INITIALIZERS)
                                             .schemaLayout(SchemaLayout.SHAPE_LOCAL)
                                             .build();
        assertThat(variant.schemas().owners().renames()).isEqualTo(2);
        String box = source(ModelPackageCompiler.modelClass(collision, variant, "Box"));
        assertThat(box).contains("static final Schema M_ITEMS_SCHEMA_2 = Schema.listBuilder(")
                       .contains("static final Schema M_ITEMS_SCHEMA = Schema.listBuilder(")
                       .contains("static final Schema SCHEMA_SCHEMA = Schema.listBuilder(")
                       .contains("private static final Schema M_ITEMS = SCHEMA.member(\"Items\");");
        String request = source(ModelPackageCompiler.modelClass(collision, variant, "PutBoxRequest"));
        assertThat(request).contains(".putMember(\"Items\", Box.M_ITEMS_SCHEMA_2)")
                           .contains(".putMember(\"Copies\", Box.M_ITEMS_SCHEMA)")
                           .contains(".putMember(\"All\", Box.SCHEMA_SCHEMA)");
        Set<String> comparedIds = assertSameSchemaGraph(collision, reference, variant);
        String ns = "collision.test#";
        assertThat(comparedIds).contains(ns + "MItems", ns + "MItemsSchema", ns + "Schema", ns + "GreedySdkFields");
    }

    // Isolation

    /**
     * The partitions layout (the rollback): a partition's method references link their model classes, which loads more
     * than the class literals name.
     */
    @Test
    void partitions_loadMoreThanTheirClassLiterals() throws Exception {
        SchemaCodegen codegen = generate(SchemaLayout.PARTITIONS, SMALL_BUDGET);
        Path classes = compile(codegen);
        boolean linked = false;
        for (int i = 0; i < codegen.order().partitions().size(); i++) {
            try (RecordingClassLoader loader = new RecordingClassLoader(classes)) {
                Class.forName(codegen.schemas().partitionClass(i).reflectionName(), true, loader);
                Set<String> named = new TreeSet<>();
                for (int p : initializedPartitions(codegen, loader)) {
                    named.addAll(classLiterals(codegen, codegen.order().partitions().get(p)));
                }
                linked |= !modelClassesLoaded(codegen, loader).equals(withPackageSupertypes(named, loader));
            }
        }
        assertThat(linked).isTrue();
    }

    @Test
    void shapeLocal_initializingAClass_initializesExactlyTheOwnersOfItsClosure() throws Exception {
        SchemaCodegen codegen = generate(SchemaLayout.SHAPE_LOCAL, SchemaCodegen.DEFAULT_PARTITION_BUDGET);
        Path classes = compile(codegen);
        String[][] roots = {{"GetTreeInput", "GetTreeRequest"}, {"GetTreeOutput", "GetTreeResponse"},
                            {"Failure", "FailureException"}, {"Leaf", "Leaf"}};
        for (String[] root : roots) {
            try (RecordingClassLoader loader = new RecordingClassLoader(classes)) {
                Class<?> type = Class.forName(MODEL_PACKAGE + "." + root[1], true, loader);
                Set<String> expected = closureOwners(codegen, ShapeId.fromParts(NS, root[0]));
                expected.add(type.getName());
                Class<?> superclass = type.getSuperclass();
                while (superclass.getName().startsWith(MODEL_PACKAGE + ".")) {
                    expected.add(superclass.getName());
                    superclass = superclass.getSuperclass();
                }
                assertThat(initializedClasses(loader)).as("classes initialized by %s", root[1])
                                                      .isEqualTo(expected);
            }
        }
    }

    @Test
    void shapeLocal_loadsAnEnumClassOnlyWhenItsClassIsRequested() throws Exception {
        SchemaCodegen codegen = generate(SchemaLayout.SHAPE_LOCAL, SchemaCodegen.DEFAULT_PARTITION_BUDGET);
        try (RecordingClassLoader loader = new RecordingClassLoader(compile(codegen))) {
            Schema request = classSchema(MODEL_PACKAGE + ".GetTreeRequest", loader);
            Schema color = request.member("Colors").memberTarget().listMember().memberTarget();
            String colorClass = MODEL_PACKAGE + ".Color";
            assertThat(loader.loadedClass(colorClass)).isNull();
            assertThat(color.shapeClass().getName()).isEqualTo(colorClass);
            assertThat(ClassInit.isInitialized(loader.loadedClass(colorClass))).isFalse();
        }
    }

    @Test
    void shapeLocal_concurrentInitializationOfOverlappingClosures_finishesWithOneInstancePerShape() throws Exception {
        Path classes = compile(generate(SchemaLayout.SHAPE_LOCAL, SchemaCodegen.DEFAULT_PARTITION_BUDGET));
        int threads = 8;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            for (int round = 0; round < 10; round++) {
                try (RecordingClassLoader loader = new RecordingClassLoader(classes)) {
                    CountDownLatch start = new CountDownLatch(1);
                    List<Future<Schema>> results = new ArrayList<>();
                    for (int t = 0; t < threads; t++) {
                        String name = MODEL_PACKAGE + (t % 2 == 0 ? ".GetTreeRequest" : ".GetTreeResponse");
                        results.add(executor.submit(() -> {
                            start.await();
                            return classSchema(name, loader);
                        }));
                    }
                    start.countDown();
                    List<Schema> schemas = new ArrayList<>();
                    for (Future<Schema> result : results) {
                        schemas.add(result.get(60, TimeUnit.SECONDS));
                    }
                    Schema request = schemas.get(0);
                    Schema response = schemas.get(1);
                    for (int t = 2; t < threads; t++) {
                        assertThat(schemas.get(t)).isSameAs(t % 2 == 0 ? request : response);
                    }
                    Schema treeA = request.member("Root").memberTarget();
                    assertThat(treeA.member("B").memberTarget()).isSameAs(response.member("Tree").memberTarget());
                    assertThat(response.member("Tree").memberTarget().member("A").memberTarget()).isSameAs(treeA);
                }
            }
        } finally {
            executor.shutdownNow();
        }
    }

    // Generated code

    @Test
    void shapeLocal_hostsSchemasInTheirClasses() throws Exception {
        SchemaCodegen codegen = generate(SchemaLayout.SHAPE_LOCAL, SchemaCodegen.DEFAULT_PARTITION_BUDGET);
        String leaf = source(ModelPackageCompiler.modelClass(model, codegen, "Leaf"));
        assertThat(leaf).contains("public static final Schema SCHEMA = Schema.structureBuilder("
                                  + "ShapeId.fromParts(\"layout.test\", \"Leaf\"))")
                        .contains(".builderSupplier(Leaf::newShapeBuilder)")
                        .contains("static final Schema LEAF_LIST = Schema.listBuilder(")
                        .contains(".putMember(\"member\", SCHEMA)")
                        .contains(".putMember(\"member\", LEAF_LIST)");
        assertThat(leaf.indexOf("LEAF_LIST =")).isLessThan(leaf.indexOf("M_WEIGHT ="))
                                               .isGreaterThan(leaf.indexOf("SCHEMA ="));
        String color = source(ModelPackageCompiler.modelClass(model, codegen, "Color"));
        assertThat(color).contains("SCHEMA = LayoutSchemas.COLOR;");
        String request = source(ModelPackageCompiler.modelClass(model, codegen, "GetTreeRequest"));
        assertThat(request).contains(".putMember(\"Root\", LayoutSchemaHolders.Scc0.TREE_A)")
                           .contains(".putMember(\"Grid\", Leaf.LEAF_GRID)")
                           .contains(".putMember(\"Pick\", Choice.SCHEMA)")
                           .contains(".putMember(\"Colors\", LayoutSchemas.COLOR_LIST)");
        String holders = source(codegen.classSpecs().stream()
                                       .filter(s -> s.className().equals(codegen.schemas().holdersClass()))
                                       .findFirst().orElseThrow(AssertionError::new));
        assertThat(holders).contains("final class LayoutSchemaHolders {")
                           .contains("private LayoutSchemaHolders() {")
                           .contains("static final class Scc0 {")
                           .contains("TREE_A_BUILDER")
                           .contains(".resolve()");
    }

    @Test
    void shapeLocal_leafPartitionsSupplyEnumClassesOnFirstUse() {
        String partition = source(partitionSpec(generate(SchemaLayout.SHAPE_LOCAL,
                                                         SchemaCodegen.DEFAULT_PARTITION_BUDGET), 0));
        assertThat(partition).doesNotContain("::newShapeBuilder")
                             .doesNotContain(".shapeClass(")
                             .doesNotContain(".class)")
                             .contains("Schema.createEnumWithClassSupplier(")
                             .contains("implements Supplier<ShapeBuilder<?>>, ShapeClassSupplier")
                             .contains("return Color.class;")
                             .contains("return Shade.class;")
                             .contains("\"No shape builder for index \" + index + \" of LayoutSchemas.Shapes\"")
                             .contains("\"No shape class for index \" + index + \" of LayoutSchemas.Shapes\"");
    }

    @Test
    void shapeLocal_ownerOverBudget_fallsBackToASingleHolder() {
        StringBuilder structure = new StringBuilder("structure Large {\n");
        for (int i = 0; i < 1100; i++) {
            structure.append("  V").append(i).append(": Integer\n");
        }
        String source = "$version: \"2.0\"\nnamespace big\n\nuse aws.api#service\nuse smithy.protocols#rpcv2Cbor\n"
                        + "@service(sdkId: \"Big\")\n@rpcv2Cbor\n"
                        + "service BigService { version: \"2024-01-01\", operations: [Put] }\n"
                        + "operation Put { input: PutInput }\n"
                        + "structure PutInput { Large: Large }\n"
                        + structure + "}\n";
        IntermediateModel big = intermediateModel(source);
        SchemaCodegen codegen = SchemaCodegen.builderFor(big, INITIALIZERS).schemaLayout(SchemaLayout.SHAPE_LOCAL).build();
        assertThat(source(ModelPackageCompiler.modelClass(big, codegen, "Large")))
            .contains("SCHEMA = BigSchemaHolders.H0.LARGE;");
        String holders = source(codegen.classSpecs().stream()
                                       .filter(s -> s.className().equals(codegen.schemas().holdersClass()))
                                       .findFirst().orElseThrow(AssertionError::new));
        assertThat(holders).contains("static final class H0 {")
                           .contains("static final Schema LARGE = Schema.structureBuilder(ShapeId.fromParts(NS, "
                                     + "\"Large\"))")
                           .contains(".builderSupplier(Large::newShapeBuilder)");
    }

    @Test
    void shapesSuppliers_splitAt512Entries() {
        int enums = ShapesClassSpec.MAX_ENTRIES + 3;
        IntermediateModel wide = intermediateModel(wideModel(enums));
        SchemaCodegen codegen = SchemaCodegen.builderFor(wide, INITIALIZERS)
                                             .schemaLayout(SchemaLayout.SHAPE_LOCAL)
                                             .partitionBudget(Integer.MAX_VALUE)
                                             .build();
        assertThat(codegen.order().partitions()).hasSize(1);
        String source = source(partitionSpec(codegen, 0));
        assertThat(source).contains("static final class Shapes implements")
                          .contains("static final class Shapes1 implements")
                          .doesNotContain("class Shapes2")
                          .contains("new Shapes(511)")
                          .contains("new Shapes1(0)")
                          .doesNotContain("new Shapes(512)")
                          .contains("\"No shape class for index \" + index + \" of WideSchemas.Shapes1\"");
        // Shapes holds exactly 512 class cases, Shapes1 the rest.
        String first = source.substring(source.indexOf("class Shapes implements"),
                                        source.indexOf("class Shapes1 implements"));
        assertThat(count(first, ".class;")).isEqualTo(ShapesClassSpec.MAX_ENTRIES);
        assertThat(count(source, ".class;")).isEqualTo(enums);
    }

    // Failures

    @Test
    void configured_readsTheSystemProperties() {
        withProperty(SchemaLayout.PROPERTY, null, () -> assertThat(SchemaLayout.configured())
            .isEqualTo(SchemaLayout.SHAPE_LOCAL));
        withProperty(SchemaLayout.PROPERTY, " ", () -> assertThat(SchemaLayout.configured())
            .isEqualTo(SchemaLayout.SHAPE_LOCAL));
        withProperty(SchemaLayout.PROPERTY, " SHAPELOCAL ", () -> assertThat(SchemaLayout.configured())
            .isEqualTo(SchemaLayout.SHAPE_LOCAL));
        withProperty(SchemaLayout.PROPERTY, "partitions", () -> assertThat(SchemaLayout.configured())
            .isEqualTo(SchemaLayout.PARTITIONS));
    }

    @Test
    void configured_unknownValues_failNamingPropertyValueAndAllowedValues() {
        withProperty(SchemaLayout.PROPERTY, "SHAPE_LOCAL", () -> assertThatThrownBy(SchemaLayout::configured)
            .isInstanceOf(SchemaCodegenException.class)
            .hasMessageContaining(SchemaLayout.PROPERTY)
            .hasMessageContaining("\"SHAPE_LOCAL\"")
            .hasMessageContaining("[partitions, shapeLocal]"));
        withProperty(SchemaLayout.PROPERTY, "bogus", () -> assertThatThrownBy(
            () -> SchemaCodegen.builderFor(model, INITIALIZERS)).isInstanceOf(SchemaCodegenException.class)
                                                                .hasMessageContaining(SchemaLayout.PROPERTY));
        withProperty(OperationsShape.PROPERTY, "bogus", () -> assertThatThrownBy(
            () -> SchemaCodegen.builderFor(model, INITIALIZERS)).isInstanceOf(SchemaCodegenException.class)
                                                                .hasMessageContaining(OperationsShape.PROPERTY));
    }

    @Test
    void builder_rejectsNullOptions() {
        SchemaCodegen.Builder builder = SchemaCodegen.builder();
        assertThatThrownBy(() -> builder.schemaLayout(null)).isInstanceOf(NullPointerException.class)
                                                            .hasMessage("schemaLayout");
        assertThatThrownBy(() -> builder.operationsShape(null)).isInstanceOf(NullPointerException.class)
                                                               .hasMessage("operationsShape");
    }

    @Test
    void typesOnly_withNonDefaultOptions_fails() {
        Model smithy = model.smithyModel();
        ServiceShape service = smithy.expectShape(model.serviceId(), ServiceShape.class);
        for (SchemaLayout layout : SchemaLayout.values()) {
            SchemaCodegen.Builder builder = SchemaCodegen.builder()
                                               .schemaLayout(layout)
                                               .typesOnly(true)
                                               .model(smithy)
                                               .service(service)
                                               .policy(TraitInclusionPolicy.forService(smithy, service,
                                                                                       TraitInclusionConfig.empty()))
                                               .initializers(INITIALIZERS)
                                               .modelPackage(MODEL_PACKAGE)
                                               .serviceName("Layout");
            if (layout == SchemaLayout.PARTITIONS) {
                assertThat(builder.build().isTypesOnly()).isTrue();
            } else {
                assertThatThrownBy(builder::build).as("%s", layout)
                                                  .isInstanceOf(SchemaCodegenException.class)
                                                  .hasMessageContaining("types-only")
                                                  .hasMessageContaining(SchemaLayout.PROPERTY + "="
                                                                        + layout.propertyValue());
            }
        }
    }

    // Default and rollback output

    /**
     * The rollback ({@code partitions} and {@code constants}) still generates the operations class of design A.18,
     * {@code OpsOperationsConstants.java}, which is the default output before the cold-start fix.
     */
    @Test
    void rollback_generatesTheGoldenConstantsOperationsClass() {
        Model smithy = Model.assembler()
                            .discoverModels(Model.class.getClassLoader())
                            .addUnparsedModel("operations.smithy", resource("operations.smithy"))
                            .assemble()
                            .unwrap();
        ServiceShape service = smithy.expectShape(ShapeId.from("ops.test#OpsService"), ServiceShape.class);
        SchemaCodegen codegen = SchemaCodegen.builder()
                                           .schemaLayout(SchemaLayout.PARTITIONS)
                                           .operationsShape(OperationsShape.CONSTANTS)
                                           .model(smithy)
                                           .service(service)
                                           .policy(TraitInclusionPolicy.forService(smithy, service,
                                                                                   TraitInclusionConfig.empty()))
                                           .initializers(TraitInitializers.of(Collections.emptyList()))
                                           .modelPackage("test.ops.model")
                                           .internalPackage("test.ops.internal")
                                           .serviceName("Ops")
                                           .errorShapeOwner(id -> id.getName().equals("LegacyMissing")
                                                                  ? ShapeId.from("ops.test#ItemMissing") : id)
                                           .build();
        ClassSpec operations = codegen.classSpecs().stream()
                                      .filter(s -> s.className().equals(codegen.operations().className()))
                                      .findFirst()
                                      .orElseThrow(AssertionError::new);
        MatcherAssert.assertThat(operations, generatesTo("OpsOperationsConstants.java"));
    }

    @Test
    void unconfigured_generatesExactlyTheShapeLocalLayoutAndAccessors() {
        SchemaCodegen unconfigured = SchemaCodegen.builderFor(model, INITIALIZERS).build();
        SchemaCodegen explicit = SchemaCodegen.builderFor(model, INITIALIZERS)
                                              .schemaLayout(SchemaLayout.SHAPE_LOCAL)
                                              .operationsShape(OperationsShape.ACCESSORS)
                                              .build();
        assertThat(sources(unconfigured)).isEqualTo(sources(explicit))
                                         .contains("LayoutSchemaHolders")
                                         .contains("ShapeClassSupplier")
                                         .contains("public static ApiOperation<GetTreeRequest, GetTreeResponse> "
                                                   + "getTree()");
    }

    @Test
    void rollbackProperties_generateThePartitionsLayoutAndConstants() {
        Runnable check = () -> {
            SchemaCodegen rollback = SchemaCodegen.builderFor(model, INITIALIZERS).build();
            SchemaCodegen explicit = SchemaCodegen.builderFor(model, INITIALIZERS)
                                                  .schemaLayout(SchemaLayout.PARTITIONS)
                                                  .operationsShape(OperationsShape.CONSTANTS)
                                                  .build();
            assertThat(sources(rollback)).isEqualTo(sources(explicit))
                                         .doesNotContain("SchemaHolders")
                                         .doesNotContain("Shapes(")
                                         .doesNotContain("ShapeClassSupplier")
                                         .contains("public static final ApiOperation<GetTreeRequest, GetTreeResponse> "
                                                   + "GET_TREE");
        };
        withProperty(SchemaLayout.PROPERTY, "partitions",
                     () -> withProperty(OperationsShape.PROPERTY, "constants", check));
    }

    // Helpers

    static SchemaCodegen generate(SchemaLayout layout, int budget) {
        return SchemaCodegen.builderFor(model, INITIALIZERS).schemaLayout(layout).partitionBudget(budget).build();
    }

    private Path compile(SchemaCodegen codegen) {
        return compile(model, codegen);
    }

    private Path compile(IntermediateModel intermediateModel, SchemaCodegen codegen) {
        return ModelPackageCompiler.compile(intermediateModel, codegen, dir.resolve("compile-" + System.nanoTime()));
    }

    /**
     * Compiles both generators' model packages and checks that the variant's index and model class schemas describe
     * the reference's schema graph, with one schema instance per shape.
     *
     * @return the IDs of the compared schemas
     */
    private Set<String> assertSameSchemaGraph(IntermediateModel intermediateModel, SchemaCodegen reference,
                                              SchemaCodegen variant) throws Exception {
        try (URLClassLoader expectedLoader = RuntimeCompiler.classLoader(compile(intermediateModel, reference));
             URLClassLoader actualLoader = RuntimeCompiler.classLoader(compile(intermediateModel, variant))) {
            SchemaIndex expected = index(reference, expectedLoader);
            SchemaIndex actual = index(variant, actualLoader);
            assertThat(ids(actual)).as("index").isEqualTo(ids(expected));

            Set<String> compared = new HashSet<>();
            List<Schema> schemas = new ArrayList<>();
            expected.visit(schemas::add);
            for (Schema schema : schemas) {
                assertEquivalent(schema, actual.getSchema(schema.id()), actual, compared);
            }
            for (SchemaSerdeModel.Entry entry : reference.serde().entries().values()) {
                String name = entry.className().reflectionName();
                Schema expectedSchema = classSchema(name, expectedLoader);
                Schema actualSchema = classSchema(name, actualLoader);
                assertEquivalent(expectedSchema, actualSchema, actual, new HashSet<>());
                if (!entry.hasOwnSchema()) {
                    assertThat(actualSchema).as("%s.SCHEMA", name).isSameAs(actual.getSchema(actualSchema.id()));
                }
            }
            Set<String> comparedIds = new TreeSet<>();
            compared.forEach(key -> comparedIds.add(key.substring(0, key.lastIndexOf('@'))));
            return comparedIds;
        }
    }

    private static SchemaIndex index(SchemaCodegen codegen, ClassLoader loader) throws Exception {
        return (SchemaIndex) Class.forName(codegen.schemaIndexClass().reflectionName(), true, loader)
                                  .getConstructor().newInstance();
    }

    private static Set<String> ids(SchemaIndex index) {
        Set<String> ids = new TreeSet<>();
        index.visit(schema -> ids.add(schema.id().toString()));
        return ids;
    }

    private static Schema classSchema(String className, ClassLoader loader) throws Exception {
        return (Schema) Class.forName(className, true, loader).getField("SCHEMA").get(null);
    }

    /**
     * Compares two schemas of different class loaders, and checks that every member target of the actual graph that
     * the index holds is the index's instance (one schema instance per shape).
     */
    private static void assertEquivalent(Schema expected, Schema actual, SchemaIndex actualIndex, Set<String> compared) {
        String id = expected.id().toString();
        assertThat(actual).as("schema of %s", id).isNotNull();
        if (!compared.add(id + "@" + System.identityHashCode(expected))) {
            return;
        }
        assertThat(actual.id()).as("ShapeId").isEqualTo(expected.id());
        assertThat(actual.type()).as("type of %s", id).isEqualTo(expected.type());
        assertThat(new HashSet<>(actual.traits())).as("traits of %s", id).isEqualTo(new HashSet<>(expected.traits()));
        assertThat(new ArrayList<>(actual.stringEnumValues())).as("enum values of %s", id)
                                                               .isEqualTo(new ArrayList<>(expected.stringEnumValues()));
        assertThat(new ArrayList<>(actual.intEnumValues())).as("intEnum values of %s", id)
                                                            .isEqualTo(new ArrayList<>(expected.intEnumValues()));
        assertThat(className(actual.shapeClass())).as("shape class of %s", id)
                                                  .isEqualTo(className(expected.shapeClass()));
        assertThat(builderClassName(actual)).as("builder of %s", id).isEqualTo(builderClassName(expected));
        assertThat(memberNames(actual)).as("members of %s", id).isEqualTo(memberNames(expected));
        for (int i = 0; i < expected.members().size(); i++) {
            Schema expectedMember = expected.members().get(i);
            Schema actualMember = actual.members().get(i);
            String memberId = expectedMember.id().toString();
            assertThat(actualMember.id()).as("member ShapeId").isEqualTo(expectedMember.id());
            assertThat(actualMember.memberIndex()).as("index of %s", memberId).isEqualTo(expectedMember.memberIndex());
            assertThat(new HashSet<>(actualMember.traits())).as("traits of %s", memberId)
                                                             .isEqualTo(new HashSet<>(expectedMember.traits()));
            Schema target = actualMember.memberTarget();
            assertThat(target.id()).as("target of %s", memberId).isEqualTo(expectedMember.memberTarget().id());
            if (!target.id().getNamespace().equals("smithy.api")) {
                assertThat(target).as("target of %s is the index's instance", memberId)
                                  .isSameAs(actualIndex.getSchema(target.id()));
            }
            assertEquivalent(expectedMember.memberTarget(), target, actualIndex, compared);
        }
    }

    private static String className(Class<?> type) {
        return type == null ? null : type.getName();
    }

    private static String builderClassName(Schema schema) {
        ShapeBuilder<?> builder = schema.shapeBuilder();
        return builder == null ? null : builder.getClass().getName();
    }

    private static List<String> memberNames(Schema schema) {
        List<String> names = new ArrayList<>();
        for (Schema member : schema.members()) {
            names.add(member.memberName());
        }
        return names;
    }

    /**
     * The classes of the owners of a shape's closure, and {@code Unit} if a member of the closure targets it.
     */
    private static Set<String> closureOwners(SchemaCodegen codegen, ShapeId root) {
        Set<String> result = new TreeSet<>();
        Set<ShapeId> seen = new HashSet<>();
        List<ShapeId> pending = new ArrayList<>(Collections.singletonList(root));
        while (!pending.isEmpty()) {
            ShapeId id = pending.remove(pending.size() - 1);
            if (!seen.add(id)) {
                continue;
            }
            if (id.equals(ShapeId.from("smithy.api#Unit"))) {
                result.add(MODEL_PACKAGE + ".Unit");
                continue;
            }
            SchemaField field = codegen.order().field(id);
            if (field == null) {
                continue;
            }
            result.add(codegen.schemas().owners().owner(field).className().reflectionName());
            for (MemberShape member : SchemaFieldOrder.edges(field.shape())) {
                pending.add(member.getTarget());
            }
        }
        return result;
    }

    /**
     * The generated classes a loader loaded and initialized, other than the nested {@code Shapes} classes.
     */
    private static Set<String> initializedClasses(RecordingClassLoader loader) {
        Set<String> result = new TreeSet<>();
        for (String name : loader.loaded()) {
            if (!name.contains("$Shapes") && ClassInit.isInitialized(loader.loadedClass(name))) {
                result.add(name);
            }
        }
        return result;
    }

    private static Set<Integer> initializedPartitions(SchemaCodegen codegen, RecordingClassLoader loader) {
        Set<Integer> result = new LinkedHashSet<>();
        for (int p = 0; p < codegen.order().partitions().size(); p++) {
            Class<?> partition = loader.loadedClass(codegen.schemas().partitionClass(p).reflectionName());
            if (partition != null && ClassInit.isInitialized(partition)) {
                result.add(p);
            }
        }
        return result;
    }

    /**
     * The model and enum classes a partition names with class literals under {@link SchemaLayout#PARTITIONS}.
     */
    private static Set<String> classLiterals(SchemaCodegen codegen, List<SchemaField> fields) {
        Set<String> names = new TreeSet<>();
        for (SchemaField field : fields) {
            ClassName named = className(codegen, field);
            if (named != null) {
                names.add(named.reflectionName());
            }
        }
        return names;
    }

    /**
     * The class a schema field names: a structure's or union's model class, or an enum's enum class.
     */
    private static ClassName className(SchemaCodegen codegen, SchemaField field) {
        ShapeId id = field.shape().getId();
        if (field.shape().isStructureShape() || field.shape().isUnionShape()) {
            return codegen.serde().builderClass(id);
        }
        return isEnum(field.shape()) ? codegen.serde().enumClass(id) : null;
    }

    private static boolean isEnum(Shape shape) {
        return shape.getType() == ShapeType.ENUM || shape.isStringShape() && shape.hasTrait(EnumTrait.class);
    }

    /**
     * The generated classes a loader loaded, other than the schema classes and their nested classes, and the
     * {@code Unit} class, whose {@code SCHEMA} every layout reads.
     */
    private static Set<String> modelClassesLoaded(SchemaCodegen codegen, RecordingClassLoader loader) {
        Set<String> schemaClasses = new HashSet<>();
        for (ClassSpec spec : codegen.classSpecs()) {
            schemaClasses.add(spec.className().reflectionName());
        }
        Set<String> result = new TreeSet<>();
        for (String name : loader.loaded()) {
            String topLevel = name.contains("$") ? name.substring(0, name.indexOf('$')) : name;
            if (!schemaClasses.contains(topLevel) && !topLevel.equals(MODEL_PACKAGE + ".Unit")) {
                result.add(name);
            }
        }
        return result;
    }

    /**
     * The names plus the generated superclasses and interfaces of the loaded classes they name, which loading a class
     * loads.
     */
    private static Set<String> withPackageSupertypes(Set<String> names, RecordingClassLoader loader) {
        Set<String> result = new TreeSet<>(names);
        for (String name : names) {
            Class<?> type = loader.loadedClass(name);
            if (type != null) {
                addPackageSupertypes(type, result);
            }
        }
        return result;
    }

    private static void addPackageSupertypes(Class<?> type, Set<String> result) {
        List<Class<?>> supertypes = new ArrayList<>();
        if (type.getSuperclass() != null) {
            supertypes.add(type.getSuperclass());
        }
        Collections.addAll(supertypes, type.getInterfaces());
        for (Class<?> supertype : supertypes) {
            if (supertype.getName().startsWith(MODEL_PACKAGE + ".") && result.add(supertype.getName())) {
                addPackageSupertypes(supertype, result);
            }
        }
    }

    private static ClassSpec partitionSpec(SchemaCodegen codegen, int partition) {
        ClassName name = codegen.schemas().partitionClass(partition);
        return codegen.classSpecs().stream().filter(s -> s.className().equals(name)).findFirst()
                      .orElseThrow(() -> new AssertionError(name));
    }

    static String source(ClassSpec spec) {
        return PoetUtils.buildJavaFile(spec).toString();
    }

    static String sources(SchemaCodegen codegen) {
        StringBuilder all = new StringBuilder();
        for (ClassSpec spec : codegen.classSpecs()) {
            all.append(source(spec)).append('\n');
        }
        return all.toString();
    }

    private static int count(String text, String part) {
        int count = 0;
        for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + part.length())) {
            count++;
        }
        return count;
    }

    /**
     * A service whose one operation's input has one member for each of {@code enums} enums.
     */
    private static String wideModel(int enums) {
        StringBuilder model = new StringBuilder();
        model.append("$version: \"2.0\"\nnamespace wide\n\nuse aws.api#service\nuse smithy.protocols#rpcv2Cbor\n")
             .append("@service(sdkId: \"Wide\")\n@rpcv2Cbor\n")
             .append("service WideService { version: \"2024-01-01\", operations: [Put] }\n")
             .append("operation Put { input: PutInput }\n")
             .append("structure PutInput {\n");
        for (int i = 0; i < enums; i++) {
            model.append("  M").append(i).append(": T").append(i).append('\n');
        }
        model.append("}\n");
        for (int i = 0; i < enums; i++) {
            model.append("enum T").append(i).append(" { V }\n");
        }
        return model.toString();
    }

    static IntermediateModel intermediateModel(String source) {
        return intermediateModel(Collections.singletonList(source));
    }

    /**
     * @param sources Smithy IDL files, added to the assembler in this order
     */
    static IntermediateModel intermediateModel(List<String> sources) {
        ModelAssembler assembler = Model.assembler().discoverModels(Model.class.getClassLoader());
        for (int i = 0; i < sources.size(); i++) {
            assembler.addUnparsedModel("model" + i + ".smithy", sources.get(i));
        }
        Model smithy = assembler.assemble().unwrap();
        return new SmithyIntermediateModelBuilder(SmithyModels.builder()
                                                              .model(smithy)
                                                              .customizationConfig(CustomizationConfig.create())
                                                              .build())
            .build();
    }

    static String resource(String name) {
        URL url = SchemaLayoutTest.class.getResource(name);
        try (InputStream in = url.openStream()) {
            return new String(IoUtils.toByteArray(in), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void withProperty(String property, String value, Runnable check) {
        String previous = System.getProperty(property);
        try {
            if (value == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, value);
            }
            check.run();
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }

    /**
     * Records the classes it defines, which are all the generated classes: its parent, the test class loader, has
     * none of them.
     */
    static final class RecordingClassLoader extends URLClassLoader {
        private final Set<String> loaded = Collections.synchronizedSet(new LinkedHashSet<>());

        RecordingClassLoader(Path classes) throws IOException {
            super(new URL[] {classes.toUri().toURL()}, RuntimeCompiler.class.getClassLoader());
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            Class<?> type = super.findClass(name);
            loaded.add(name);
            return type;
        }

        Set<String> loaded() {
            synchronized (loaded) {
                return new LinkedHashSet<>(loaded);
            }
        }

        /**
         * @return the class if this loader has loaded it, without loading it
         */
        Class<?> loadedClass(String name) {
            return findLoadedClass(name);
        }
    }

    /**
     * Tells whether a class has been initialized, without initializing it, through
     * {@code sun.misc.Unsafe.shouldBeInitialized} (JDK 8 to 21, which runs these tests).
     */
    static final class ClassInit {
        private static final Object UNSAFE;
        private static final Method SHOULD_BE_INITIALIZED;

        static {
            try {
                Class<?> type = Class.forName("sun.misc.Unsafe");
                Field field = type.getDeclaredField("theUnsafe");
                field.setAccessible(true);
                UNSAFE = field.get(null);
                SHOULD_BE_INITIALIZED = type.getMethod("shouldBeInitialized", Class.class);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("sun.misc.Unsafe.shouldBeInitialized is needed to observe class "
                                                + "initialization; run the tests on JDK 21", e);
            }
        }

        private ClassInit() {
        }

        static boolean isInitialized(Class<?> type) {
            try {
                return !(Boolean) SHOULD_BE_INITIALIZED.invoke(UNSAFE, type);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
