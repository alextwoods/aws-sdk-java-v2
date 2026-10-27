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
import software.amazon.smithy.model.shapes.MemberShape;
import software.amazon.smithy.model.shapes.ServiceShape;
import software.amazon.smithy.model.shapes.Shape;
import software.amazon.smithy.model.shapes.ShapeId;
import software.amazon.smithy.model.shapes.ShapeType;
import software.amazon.smithy.model.traits.EnumTrait;

/**
 * The schema layout options of the EC2 schema cold-start fix (design 2.1 to 2.5, 9): generates the {@code layout.smithy}
 * model in each arm, compiles the model package with {@code --release 8} against the runtime, and checks that every arm
 * describes the same schema graph as the default, which classes building a schema loads and initializes, the codegen
 * failures, and that the default output is unchanged.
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
    @EnumSource(LayoutArm.class)
    void everyArm_describesTheSchemaGraphOfTheDefault(LayoutArm arm) throws Exception {
        SchemaCodegen reference = generate(LayoutArm.P, SchemaCodegen.DEFAULT_PARTITION_BUDGET);
        SchemaCodegen variant = generate(arm, SchemaCodegen.DEFAULT_PARTITION_BUDGET);
        try (URLClassLoader expectedLoader = RuntimeCompiler.classLoader(compile(reference));
             URLClassLoader actualLoader = RuntimeCompiler.classLoader(compile(variant))) {
            SchemaIndex expected = index(reference, expectedLoader);
            SchemaIndex actual = index(variant, actualLoader);
            assertThat(ids(actual)).as("index of %s", arm).isEqualTo(ids(expected));

            Set<String> compared = new HashSet<>();
            List<Schema> schemas = new ArrayList<>();
            expected.visit(schemas::add);
            for (Schema schema : schemas) {
                assertEquivalent(schema, actual.getSchema(schema.id()), actual, compared);
            }
            Set<String> comparedIds = new TreeSet<>();
            compared.forEach(key -> comparedIds.add(key.substring(0, key.lastIndexOf('@'))));
            assertThat(comparedIds).contains(NS + "#TreeA", NS + "#TreeB", NS + "#TreeAList", NS + "#ColorCounts",
                                             NS + "#ColorList", NS + "#Choice", NS + "#ToggleInput", NS + "#Color",
                                             NS + "#LeafGrid", NS + "#Failure");

            for (SchemaSerdeModel.Entry entry : reference.serde().entries().values()) {
                String name = entry.className().reflectionName();
                Schema expectedSchema = classSchema(name, expectedLoader);
                Schema actualSchema = classSchema(name, actualLoader);
                assertEquivalent(expectedSchema, actualSchema, actual, new HashSet<>());
                if (!entry.hasOwnSchema()) {
                    assertThat(actualSchema).as("%s.SCHEMA", name).isSameAs(actual.getSchema(actualSchema.id()));
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = LayoutArm.class, names = {"S", "SC"})
    void partitionArms_keepTheDefaultPartitions(LayoutArm arm) {
        for (int budget : new int[] {SMALL_BUDGET, SchemaCodegen.DEFAULT_PARTITION_BUDGET}) {
            assertThat(partitionFields(generate(arm, budget))).as("%s at %s", arm, budget)
                                                              .isEqualTo(partitionFields(generate(LayoutArm.P, budget)));
        }
    }

    // Isolation

    @Test
    void switchPartitions_loadModelClassesOnlyThroughClassLiterals() throws Exception {
        SchemaCodegen codegen = generate(LayoutArm.S, SMALL_BUDGET);
        int partitions = codegen.order().partitions().size();
        assertThat(partitions).isGreaterThan(2);
        Path classes = compile(codegen);
        for (int i = 0; i < partitions; i++) {
            try (RecordingClassLoader loader = new RecordingClassLoader(classes)) {
                Class.forName(codegen.schemas().partitionClass(i).reflectionName(), true, loader);
                Set<String> named = new TreeSet<>();
                for (int p : initializedPartitions(codegen, loader)) {
                    named.addAll(classLiterals(codegen, codegen.order().partitions().get(p)));
                }
                Set<String> modelClasses = modelClassesLoaded(codegen, loader);
                assertThat(modelClasses).as("model classes loaded by partition %s", i)
                                        .isEqualTo(withPackageSupertypes(named, loader));
                for (String name : modelClasses) {
                    assertThat(ClassInit.isInitialized(loader.loadedClass(name))).as("%s initialized", name).isFalse();
                }
                assertThat(modelClasses).noneMatch(name -> name.contains("$Builder"));
            }
        }
    }

    /**
     * The control of the isolation checks: under {@code eager}, a partition's method references link their model
     * classes, which loads more than the class literals name.
     */
    @Test
    void eagerPartitions_loadMoreThanTheirClassLiterals() throws Exception {
        SchemaCodegen codegen = generate(LayoutArm.P, SMALL_BUDGET);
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
    void lazyPartitions_loadNoModelClass_untilAClassIsRequested() throws Exception {
        SchemaCodegen codegen = generate(LayoutArm.SC, SMALL_BUDGET);
        int partitions = codegen.order().partitions().size();
        Path classes = compile(codegen);
        boolean structureChecked = false;
        boolean enumChecked = false;
        for (int i = 0; i < partitions; i++) {
            try (RecordingClassLoader loader = new RecordingClassLoader(classes)) {
                Class<?> partition = Class.forName(codegen.schemas().partitionClass(i).reflectionName(), true, loader);
                assertThat(modelClassesLoaded(codegen, loader)).as("model classes loaded by partition %s", i).isEmpty();

                List<SchemaField> structures = new ArrayList<>();
                for (SchemaField field : codegen.order().partitions().get(i)) {
                    ClassName named = className(codegen, field);
                    if (named == null) {
                        continue;
                    }
                    Schema schema = staticSchema(partition, field.fieldName());
                    assertThat(loader.loadedClass(named.reflectionName())).as(named.toString()).isNull();
                    assertThat(schema.shapeClass().getName()).isEqualTo(named.reflectionName());
                    assertThat(loader.loadedClass(named.reflectionName())).as(named.toString()).isNotNull();
                    assertThat(schema.shapeClass()).isSameAs(loader.loadedClass(named.reflectionName()));
                    assertThat(ClassInit.isInitialized(schema.shapeClass())).as(named.toString()).isFalse();
                    if (isEnum(field.shape())) {
                        enumChecked = true;
                    } else {
                        structures.add(field);
                    }
                }
                // Building a builder initializes its class, so it runs after every class-loading check.
                for (SchemaField field : structures) {
                    assertThat(staticSchema(partition, field.fieldName()).shapeBuilder().getClass().getName())
                        .isEqualTo(className(codegen, field).reflectionName() + "$BuilderImpl");
                    structureChecked = true;
                }
            }
        }
        assertThat(structureChecked).isTrue();
        assertThat(enumChecked).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = LayoutArm.class, names = {"H", "HL"})
    void shapeLocal_initializingAClass_initializesExactlyTheOwnersOfItsClosure(LayoutArm arm) throws Exception {
        SchemaCodegen codegen = generate(arm, SchemaCodegen.DEFAULT_PARTITION_BUDGET);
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
                assertThat(initializedClasses(loader)).as("classes initialized by %s in %s", root[1], arm)
                                                      .isEqualTo(expected);
            }
        }
    }

    @Test
    void shapeLocalLazy_loadsAnEnumClassOnlyWhenItsClassIsRequested() throws Exception {
        SchemaCodegen codegen = generate(LayoutArm.HL, SchemaCodegen.DEFAULT_PARTITION_BUDGET);
        try (RecordingClassLoader loader = new RecordingClassLoader(compile(codegen))) {
            Schema request = classSchema(MODEL_PACKAGE + ".GetTreeRequest", loader);
            Schema color = request.member("Colors").memberTarget().listMember().memberTarget();
            String colorClass = MODEL_PACKAGE + ".Color";
            assertThat(loader.loadedClass(colorClass)).isNull();
            assertThat(color.shapeClass().getName()).isEqualTo(colorClass);
            assertThat(ClassInit.isInitialized(loader.loadedClass(colorClass))).isFalse();
        }
    }

    @ParameterizedTest
    @EnumSource(value = LayoutArm.class, names = {"H", "HL"})
    void shapeLocal_concurrentInitializationOfOverlappingClosures_finishesWithOneInstancePerShape(LayoutArm arm)
        throws Exception {
        Path classes = compile(generate(arm, SchemaCodegen.DEFAULT_PARTITION_BUDGET));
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
        SchemaCodegen codegen = generate(LayoutArm.H, SchemaCodegen.DEFAULT_PARTITION_BUDGET);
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
        assertThat(color).contains("SCHEMA = Schema.createEnum(ShapeId.fromParts(\"layout.test\", \"Color\")")
                         .contains("Color.class)");
        String request = source(ModelPackageCompiler.modelClass(model, codegen, "GetTreeRequest"));
        assertThat(request).contains(".putMember(\"Root\", LayoutSchemaHolders.Scc0.TREE_A)")
                           .contains(".putMember(\"Grid\", Leaf.LEAF_GRID)")
                           .contains(".putMember(\"Pick\", Choice.SCHEMA)")
                           .contains(".putMember(\"Colors\", LayoutSchemaHolders.H");
        String holders = source(codegen.classSpecs().stream()
                                       .filter(s -> s.className().equals(codegen.schemas().holdersClass()))
                                       .findFirst().orElseThrow(AssertionError::new));
        assertThat(holders).contains("final class LayoutSchemaHolders {")
                           .contains("private LayoutSchemaHolders() {")
                           .contains("static final class Scc0 {")
                           .contains("TREE_A_BUILDER")
                           .contains(".resolve()");

        String lazyColor = source(ModelPackageCompiler.modelClass(model, generate(LayoutArm.HL,
                                                                                SchemaCodegen.DEFAULT_PARTITION_BUDGET),
                                                                  "Color"));
        assertThat(lazyColor).contains("SCHEMA = LayoutSchemas.COLOR;");
    }

    @Test
    void shapeLocal_ownerOverBudget_fallsBackToASingleHolder() {
        StringBuilder enumShape = new StringBuilder("enum Large {\n");
        for (int i = 0; i < 2000; i++) {
            enumShape.append("  V").append(i).append('\n');
        }
        String source = "$version: \"2.0\"\nnamespace big\n\nuse aws.api#service\nuse smithy.protocols#rpcv2Cbor\n"
                        + "@service(sdkId: \"Big\")\n@rpcv2Cbor\n"
                        + "service BigService { version: \"2024-01-01\", operations: [Put] }\n"
                        + "operation Put { input: PutInput }\n"
                        + "structure PutInput { Large: Large }\n"
                        + enumShape + "}\n";
        IntermediateModel big = intermediateModel(source);
        SchemaCodegen codegen = LayoutArm.H.configure(SchemaCodegen.builderFor(big, INITIALIZERS)).build();
        assertThat(source(ModelPackageCompiler.modelClass(big, codegen, "Large")))
            .contains("SCHEMA = BigSchemaHolders.H0.LARGE;");
        String holders = source(codegen.classSpecs().stream()
                                       .filter(s -> s.className().equals(codegen.schemas().holdersClass()))
                                       .findFirst().orElseThrow(AssertionError::new));
        assertThat(holders).contains("static final class H0 {")
                           .contains("static final Schema LARGE = Schema.createEnum(ShapeId.fromParts(NS, \"Large\")")
                           .contains("Large.class)");
    }

    @Test
    void switchAndLazy_emitShapesSuppliersInsteadOfMethodReferences() {
        String partition = source(partitionSpec(generate(LayoutArm.S, SchemaCodegen.DEFAULT_PARTITION_BUDGET), 0));
        assertThat(partition).doesNotContain("::newShapeBuilder")
                             .contains(".builderSupplier(new Shapes(0))")
                             .contains(".shapeClass(TreeA.class)")
                             .contains("static final class Shapes implements Supplier<ShapeBuilder<?>>")
                             .contains("return TreeA.newShapeBuilder();")
                             .contains("Color.class)")
                             .doesNotContain("ShapeClassSupplier");

        String lazy = source(partitionSpec(generate(LayoutArm.SC, SchemaCodegen.DEFAULT_PARTITION_BUDGET), 0));
        assertThat(lazy).doesNotContain("::newShapeBuilder")
                        .doesNotContain(".shapeClass(")
                        .contains("Schema.createEnumWithClassSupplier(")
                        .contains("implements Supplier<ShapeBuilder<?>>, ShapeClassSupplier")
                        .contains("return TreeA.class;")
                        .contains("return Color.class;")
                        .contains("\"No shape class for index \" + index + \" of LayoutSchemas.Shapes\"");
    }

    @Test
    void shapesSuppliers_splitAt512Entries() {
        int structures = ShapesClassSpec.MAX_ENTRIES + 3;
        IntermediateModel wide = intermediateModel(wideModel(structures));
        for (SchemaClassRefs classRefs : new SchemaClassRefs[] {SchemaClassRefs.SWITCH, SchemaClassRefs.LAZY}) {
            SchemaCodegen codegen = SchemaCodegen.builderFor(wide, INITIALIZERS)
                                                 .schemaClassRefs(classRefs)
                                                 .partitionBudget(Integer.MAX_VALUE)
                                                 .build();
            assertThat(codegen.order().partitions()).hasSize(1);
            String source = source(partitionSpec(codegen, 0));
            assertThat(source).as("%s", classRefs)
                              .contains("static final class Shapes implements")
                              .contains("static final class Shapes1 implements")
                              .doesNotContain("class Shapes2")
                              .contains("new Shapes(511)")
                              .contains("new Shapes1(0)")
                              .doesNotContain("new Shapes(512)")
                              .contains("\"No shape builder for index \" + index + \" of WideSchemas.Shapes1\"");
            // Shapes holds exactly 512 builder cases, Shapes1 the rest (the input structure is the last entry).
            String first = source.substring(source.indexOf("class Shapes implements"),
                                            source.indexOf("class Shapes1 implements"));
            assertThat(count(first, ".newShapeBuilder();")).isEqualTo(ShapesClassSpec.MAX_ENTRIES);
            assertThat(count(source, ".newShapeBuilder();")).isEqualTo(structures + 1);
        }
    }

    // Failures

    @Test
    void configured_readsTheSystemProperties() {
        withProperty(SchemaLayout.PROPERTY, null, () -> assertThat(SchemaLayout.configured())
            .isEqualTo(SchemaLayout.PARTITIONS));
        withProperty(SchemaLayout.PROPERTY, " ", () -> assertThat(SchemaLayout.configured())
            .isEqualTo(SchemaLayout.PARTITIONS));
        withProperty(SchemaLayout.PROPERTY, " SHAPELOCAL ", () -> assertThat(SchemaLayout.configured())
            .isEqualTo(SchemaLayout.SHAPE_LOCAL));
        withProperty(SchemaClassRefs.PROPERTY, null, () -> assertThat(SchemaClassRefs.configured())
            .isEqualTo(SchemaClassRefs.EAGER));
        withProperty(SchemaClassRefs.PROPERTY, "Switch", () -> assertThat(SchemaClassRefs.configured())
            .isEqualTo(SchemaClassRefs.SWITCH));
        withProperty(SchemaClassRefs.PROPERTY, "lazy", () -> assertThat(SchemaClassRefs.configured())
            .isEqualTo(SchemaClassRefs.LAZY));
        withProperty(SchemaIndexMode.PROPERTY, "", () -> assertThat(SchemaIndexMode.configured())
            .isEqualTo(SchemaIndexMode.EAGER));
        withProperty(SchemaIndexMode.PROPERTY, "WALK", () -> assertThat(SchemaIndexMode.configured())
            .isEqualTo(SchemaIndexMode.WALK));
    }

    @Test
    void configured_unknownValues_failNamingPropertyValueAndAllowedValues() {
        withProperty(SchemaLayout.PROPERTY, "SHAPE_LOCAL", () -> assertThatThrownBy(SchemaLayout::configured)
            .isInstanceOf(SchemaCodegenException.class)
            .hasMessageContaining(SchemaLayout.PROPERTY)
            .hasMessageContaining("\"SHAPE_LOCAL\"")
            .hasMessageContaining("[partitions, shapeLocal]"));
        withProperty(SchemaClassRefs.PROPERTY, "none", () -> assertThatThrownBy(SchemaClassRefs::configured)
            .isInstanceOf(SchemaCodegenException.class)
            .hasMessageContaining(SchemaClassRefs.PROPERTY)
            .hasMessageContaining("\"none\"")
            .hasMessageContaining("[eager, switch, lazy]"));
        withProperty(SchemaIndexMode.PROPERTY, "lazy", () -> assertThatThrownBy(SchemaIndexMode::configured)
            .isInstanceOf(SchemaCodegenException.class)
            .hasMessageContaining(SchemaIndexMode.PROPERTY)
            .hasMessageContaining("\"lazy\"")
            .hasMessageContaining("[eager, walk]"));
        withProperty(SchemaClassRefs.PROPERTY, "bogus", () -> assertThatThrownBy(
            () -> SchemaCodegen.builderFor(model, INITIALIZERS)).isInstanceOf(SchemaCodegenException.class)
                                                                .hasMessageContaining(SchemaClassRefs.PROPERTY));
    }

    @Test
    void builder_rejectsNullOptions() {
        SchemaCodegen.Builder builder = SchemaCodegen.builder();
        assertThatThrownBy(() -> builder.schemaLayout(null)).isInstanceOf(NullPointerException.class)
                                                            .hasMessage("schemaLayout");
        assertThatThrownBy(() -> builder.schemaClassRefs(null)).isInstanceOf(NullPointerException.class)
                                                               .hasMessage("schemaClassRefs");
        assertThatThrownBy(() -> builder.schemaIndexMode(null)).isInstanceOf(NullPointerException.class)
                                                               .hasMessage("schemaIndexMode");
    }

    @Test
    void shapeLocalWithSwitch_fails() {
        assertThatThrownBy(() -> SchemaCodegen.builderFor(model, INITIALIZERS)
                                              .schemaLayout(SchemaLayout.SHAPE_LOCAL)
                                              .schemaClassRefs(SchemaClassRefs.SWITCH)
                                              .build())
            .isInstanceOf(SchemaCodegenException.class)
            .hasMessage("schemaClassRefs=switch applies only to schemaLayout=partitions; shape-local structures "
                        + "reference their own class");
    }

    @Test
    void notYetImplementedOptions_fail() {
        assertThatThrownBy(() -> SchemaCodegen.builderFor(model, INITIALIZERS)
                                              .schemaIndexMode(SchemaIndexMode.WALK)
                                              .build())
            .isInstanceOf(SchemaCodegenException.class)
            .hasMessage("schemaIndex=walk is not implemented yet");
    }

    @Test
    void typesOnly_withNonDefaultOptions_fails() {
        Model smithy = model.smithyModel();
        ServiceShape service = smithy.expectShape(model.serviceId(), ServiceShape.class);
        for (LayoutArm arm : LayoutArm.values()) {
            SchemaCodegen.Builder builder = arm.configure(SchemaCodegen.builder())
                                               .typesOnly(true)
                                               .model(smithy)
                                               .service(service)
                                               .policy(TraitInclusionPolicy.forService(smithy, service,
                                                                                       TraitInclusionConfig.empty()))
                                               .initializers(INITIALIZERS)
                                               .modelPackage(MODEL_PACKAGE)
                                               .serviceName("Layout");
            if (arm == LayoutArm.P) {
                assertThat(builder.build().isTypesOnly()).isTrue();
            } else {
                assertThatThrownBy(builder::build).as("%s", arm)
                                                  .isInstanceOf(SchemaCodegenException.class)
                                                  .hasMessageContaining("types-only")
                                                  .hasMessageContaining(SchemaClassRefs.PROPERTY + "="
                                                                        + arm.classRefs().propertyValue());
            }
        }
    }

    // Default output

    @Test
    void explicitDefaults_generateTheGoldenOperationsClass() {
        Model smithy = Model.assembler()
                            .discoverModels(Model.class.getClassLoader())
                            .addUnparsedModel("operations.smithy", resource("operations.smithy"))
                            .assemble()
                            .unwrap();
        ServiceShape service = smithy.expectShape(ShapeId.from("ops.test#OpsService"), ServiceShape.class);
        SchemaCodegen codegen = LayoutArm.P.configure(SchemaCodegen.builder())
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
        MatcherAssert.assertThat(operations, generatesTo("OpsOperations.java"));
    }

    @Test
    void explicitDefaults_generateExactlyTheUnconfiguredOutput() {
        SchemaCodegen unconfigured = SchemaCodegen.builderFor(model, INITIALIZERS).build();
        SchemaCodegen explicit = LayoutArm.P.configure(SchemaCodegen.builderFor(model, INITIALIZERS)).build();
        assertThat(sources(explicit)).isEqualTo(sources(unconfigured));
        assertThat(sources(explicit)).doesNotContain("Shapes(").doesNotContain("ShapeClassSupplier");
    }

    // Helpers

    static SchemaCodegen generate(LayoutArm arm, int budget) {
        return arm.configure(SchemaCodegen.builderFor(model, INITIALIZERS)).partitionBudget(budget).build();
    }

    private Path compile(SchemaCodegen codegen) {
        return ModelPackageCompiler.compile(model, codegen, dir.resolve("compile-" + System.nanoTime()));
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

    private static Schema staticSchema(Class<?> owner, String field) throws Exception {
        Field declared = owner.getDeclaredField(field);
        declared.setAccessible(true);
        return (Schema) declared.get(null);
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

    private static List<List<String>> partitionFields(SchemaCodegen codegen) {
        List<List<String>> result = new ArrayList<>();
        for (List<SchemaField> partition : codegen.order().partitions()) {
            List<String> names = new ArrayList<>();
            for (SchemaField field : partition) {
                names.add(field.fieldName());
            }
            result.add(names);
        }
        return result;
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
     * The model and enum classes a partition names with class literals under {@code eager} and {@code switch}.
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
     * A service whose one operation's input has one member for each of {@code structures} structures.
     */
    private static String wideModel(int structures) {
        StringBuilder model = new StringBuilder();
        model.append("$version: \"2.0\"\nnamespace wide\n\nuse aws.api#service\nuse smithy.protocols#rpcv2Cbor\n")
             .append("@service(sdkId: \"Wide\")\n@rpcv2Cbor\n")
             .append("service WideService { version: \"2024-01-01\", operations: [Put] }\n")
             .append("operation Put { input: PutInput }\n")
             .append("structure PutInput {\n");
        for (int i = 0; i < structures; i++) {
            model.append("  M").append(i).append(": T").append(i).append('\n');
        }
        model.append("}\n");
        for (int i = 0; i < structures; i++) {
            model.append("structure T").append(i).append(" { V: Integer }\n");
        }
        return model.toString();
    }

    static IntermediateModel intermediateModel(String source) {
        Model smithy = Model.assembler()
                            .discoverModels(Model.class.getClassLoader())
                            .addUnparsedModel("model.smithy", source)
                            .assemble()
                            .unwrap();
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
