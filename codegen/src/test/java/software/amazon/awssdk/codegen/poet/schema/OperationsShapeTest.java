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

import com.squareup.javapoet.JavaFile;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import software.amazon.awssdk.codegen.poet.ClassSpec;
import software.amazon.awssdk.codegen.poet.PoetUtils;
import software.amazon.awssdk.codegen.schema.RuntimeCompiler;
import software.amazon.awssdk.codegen.schema.SchemaCodegenException;
import software.amazon.awssdk.codegen.schema.TraitInclusionConfig;
import software.amazon.awssdk.codegen.schema.TraitInclusionPolicy;
import software.amazon.awssdk.codegen.schema.TraitInitializers;
import software.amazon.awssdk.schema.ApiOperation;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.utils.IoUtils;
import software.amazon.smithy.model.Model;
import software.amazon.smithy.model.shapes.ServiceShape;
import software.amazon.smithy.model.shapes.ShapeId;

/**
 * Generates the {@code operations.smithy} test model in every {@link OperationsShape} (EC2 operation-shape
 * investigation), compiles each with {@code --release 8} against the runtime, and checks the design's properties: every
 * shape describes the operations exactly as {@code CONSTANTS} does; getting one operation loads or builds no other
 * operation; accessors build each operation once, also under a race; and no generated class has a synthetic accessor.
 */
class OperationsShapeTest {
    private static final String NS = "ops.test";
    private static final ShapeId SERVICE = ShapeId.from(NS + "#OpsService");
    private static final String MODEL_PACKAGE = "test.ops.model";
    /** Shard size of the E tests: two shards, so "only X's shard is initialized" is meaningful. */
    private static final int TEST_SHARD_SIZE = 2;

    @TempDir
    Path dir;

    @ParameterizedTest
    @EnumSource(OperationsShape.class)
    void everyShape_describesTheOperationsLikeConstants(OperationsShape shape) throws Exception {
        SchemaCodegen constants = generate(OperationsShape.CONSTANTS);
        SchemaCodegen variant = generate(shape);
        try (URLClassLoader a = RuntimeCompiler.classLoader(compile(constants));
             URLClassLoader x = RuntimeCompiler.classLoader(compile(variant))) {
            for (ShapeId id : operationIds(constants)) {
                assertThat(describe(operation(variant, id, x))).as("%s in %s", id, shape)
                                                               .isEqualTo(describe(operation(constants, id, a)));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = OperationsShape.class, names = {"CLASSES", "HOLDERS", "SHARDS"})
    void gettingOneOperation_loadsNoOtherOperationClass(OperationsShape shape) throws Exception {
        SchemaCodegen codegen = generate(shape);
        Path classes = compile(codegen);
        for (ShapeId target : operationIds(codegen)) {
            try (RecordingClassLoader loader = new RecordingClassLoader(classes)) {
                ApiOperation<?, ?> operation = operation(codegen, target, loader);
                assertThat(operation.name()).isEqualTo(target.getName());
                Set<String> others = new HashSet<>();
                for (ShapeId other : operationIds(codegen)) {
                    String name = operationClass(codegen, shape, other);
                    if (!name.equals(operationClass(codegen, shape, target))) {
                        others.add(name);
                    }
                }
                assertThat(others).as("operation classes other than %s's", target).isNotEmpty();
                assertThat(loader.loaded()).as("classes loaded to get %s", target).doesNotContainAnyElementsOf(others);
            }
        }
    }

    @Test
    void accessors_buildNoOtherOperation() throws Exception {
        SchemaCodegen codegen = generate(OperationsShape.ACCESSORS);
        Path classes = compile(codegen);
        for (ShapeId target : operationIds(codegen)) {
            try (URLClassLoader loader = RuntimeCompiler.classLoader(classes)) {
                operation(codegen, target, loader);
                Class<?> operations = Class.forName(codegen.operations().className().reflectionName(), false, loader);
                for (Map.Entry<ShapeId, String> field : codegen.operations().operationFields().entrySet()) {
                    Field cache = operations.getDeclaredField(field.getValue());
                    cache.setAccessible(true);
                    assertThat(cache.get(null)).as("%s after getting %s", field.getKey(), target)
                                               .matches(v -> field.getKey().equals(target) == (v != null));
                }
            }
        }
    }

    @Test
    void accessors_returnOneInstance_alsoWhenThreadsRace() throws Exception {
        SchemaCodegen codegen = generate(OperationsShape.ACCESSORS);
        Path classes = compile(codegen);
        ShapeId getItem = ShapeId.from(NS + "#GetItem");
        try (URLClassLoader loader = RuntimeCompiler.classLoader(classes)) {
            assertThat(operation(codegen, getItem, loader)).isSameAs(operation(codegen, getItem, loader));
        }
        for (int attempt = 0; attempt < 5; attempt++) {
            try (URLClassLoader loader = RuntimeCompiler.classLoader(classes)) {
                Method accessor = accessor(codegen, getItem, loader);
                CountDownLatch start = new CountDownLatch(1);
                ExecutorService pool = Executors.newFixedThreadPool(8);
                try {
                    List<Future<Object>> results = new ArrayList<>();
                    for (int i = 0; i < 8; i++) {
                        Callable<Object> call = () -> {
                            start.await();
                            return accessor.invoke(null);
                        };
                        results.add(pool.submit(call));
                    }
                    start.countDown();
                    Set<Object> instances = Collections.newSetFromMap(new IdentityHashMap<>());
                    for (Future<Object> result : results) {
                        instances.add(result.get(30, TimeUnit.SECONDS));
                    }
                    assertThat(instances).hasSize(1);
                } finally {
                    pool.shutdownNow();
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(OperationsShape.class)
    void noGeneratedClass_hasASyntheticAccessor(OperationsShape shape) throws Exception {
        Path classes = compile(generate(shape));
        List<String> names;
        try (Stream<Path> files = Files.walk(classes)) {
            names = files.filter(f -> f.toString().endsWith(".class"))
                         .map(f -> classes.relativize(f).toString().replace(File.separatorChar, '.'))
                         .map(n -> n.substring(0, n.length() - ".class".length()))
                         .collect(Collectors.toList());
        }
        try (URLClassLoader loader = RuntimeCompiler.classLoader(classes)) {
            for (String name : names) {
                for (Method method : Class.forName(name, false, loader).getDeclaredMethods()) {
                    assertThat(method.getName()).as("%s in %s", name, shape).doesNotStartWith("access$");
                }
            }
        }
    }

    @Test
    void constants_isTheDefault_andGeneratesNoAdditionalClass() {
        SchemaCodegen codegen = builder(Collections.emptySet()).build();
        assertThat(codegen.operations().shape()).isEqualTo(OperationsShape.CONSTANTS);
        assertThat(codegen.operations().additionalSpecs()).isEmpty();
        assertThat(source(codegen, "OpsOperations"))
            .isEqualTo(source(builder(Collections.emptySet()).operationsShape(OperationsShape.CONSTANTS).build(),
                              "OpsOperations"));
    }

    @Test
    void classesAndShards_addTheirTopLevelClasses() {
        assertThat(simpleNames(generate(OperationsShape.CLASSES)))
            .contains("GetItemOperation", "PingOperation", "PutItemOperation", "SignedOnlyOperation");
        assertThat(simpleNames(generate(OperationsShape.SHARDS))).contains("OpsOperations1", "OpsOperations2")
                                                                 .doesNotContain("OpsOperations3");
        for (OperationsShape shape : OperationsShape.values()) {
            String serviceSchemas = source(generate(shape), "OpsServiceSchemas");
            assertThat(serviceSchemas.contains("createOperation")).as("%s", shape)
                                                                  .isEqualTo(shape == OperationsShape.CONSTANTS);
        }
    }

    @Test
    void operationReference_followsTheShape() {
        ShapeId getItem = ShapeId.from(NS + "#GetItem");
        ShapeId signedOnly = ShapeId.from(NS + "#SignedOnly");
        assertThat(generate(OperationsShape.CONSTANTS).operations().operationReference(getItem).toString())
            .isEqualTo("test.ops.model.OpsOperations.GET_ITEM");
        assertThat(generate(OperationsShape.CLASSES).operations().operationReference(getItem).toString())
            .isEqualTo("test.ops.model.GetItemOperation.INSTANCE");
        assertThat(generate(OperationsShape.HOLDERS).operations().operationReference(getItem).toString())
            .isEqualTo("test.ops.model.OpsOperations.GetItem.OPERATION");
        assertThat(generate(OperationsShape.ACCESSORS).operations().operationReference(getItem).toString())
            .isEqualTo("test.ops.model.OpsOperations.getItem()");
        assertThat(generate(OperationsShape.SHARDS).operations().operationReference(signedOnly).toString())
            .isEqualTo("test.ops.model.OpsOperations2.SIGNED_ONLY");
    }

    @Test
    void configured_readsTheSystemProperty() {
        String previous = System.getProperty(OperationsShape.PROPERTY);
        try {
            System.clearProperty(OperationsShape.PROPERTY);
            assertThat(OperationsShape.configured()).isEqualTo(OperationsShape.CONSTANTS);
            System.setProperty(OperationsShape.PROPERTY, "");
            assertThat(OperationsShape.configured()).isEqualTo(OperationsShape.CONSTANTS);
            System.setProperty(OperationsShape.PROPERTY, "Holders");
            assertThat(OperationsShape.configured()).isEqualTo(OperationsShape.HOLDERS);
            System.setProperty(OperationsShape.PROPERTY, "tables");
            assertThatThrownBy(OperationsShape::configured)
                .isInstanceOf(SchemaCodegenException.class)
                .hasMessageContaining(OperationsShape.PROPERTY)
                .hasMessageContaining("tables")
                .hasMessageContaining("constants, classes, holders, accessors, shards");
        } finally {
            if (previous == null) {
                System.clearProperty(OperationsShape.PROPERTY);
            } else {
                System.setProperty(OperationsShape.PROPERTY, previous);
            }
        }
    }

    @Test
    void invalidShapeOrShardSize_fails() {
        assertThatThrownBy(() -> SchemaCodegen.builder().operationsShape(null))
            .isInstanceOf(NullPointerException.class).hasMessageContaining("operationsShape");
        assertThatThrownBy(() -> SchemaCodegen.builder().operationsShardSize(0))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("operationsShardSize");
        assertThatThrownBy(() -> SchemaCodegen.builder().operationsShardSize(1025))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("operationsShardSize");
    }

    @Test
    void nameConflicts_fail() {
        assertThatThrownBy(() -> generate(OperationsShape.CLASSES, Collections.singleton("GetItemOperation")))
            .isInstanceOf(SchemaCodegenException.class).hasMessageContaining("GetItemOperation");
        assertThatThrownBy(() -> generate(OperationsShape.HOLDERS, Collections.singleton("Ping")))
            .isInstanceOf(SchemaCodegenException.class).hasMessageContaining("Ping");
        assertThatThrownBy(() -> generate(OperationsShape.SHARDS, Collections.singleton("OpsOperations1")))
            .isInstanceOf(SchemaCodegenException.class).hasMessageContaining("OpsOperations1");
    }

    // -------------------------------------------------------------------------------------------------------------

    /**
     * The values property 1 compares, as strings so they can be compared across class loaders.
     */
    private static Map<String, String> describe(ApiOperation<?, ?> operation) {
        Map<String, String> d = new LinkedHashMap<>();
        d.put("schema", operation.schema().id() + " " + traitIds(operation.schema()));
        d.put("input", operation.inputSchema().id().toString());
        d.put("output", operation.outputSchema().id().toString());
        String errors;
        try {
            errors = operation.errorSchemas().stream().map(s -> s.id().toString()).collect(Collectors.joining(","));
        } catch (RuntimeException e) {
            errors = "throws " + e.getClass().getName() + ": " + e.getMessage();
        }
        d.put("errors", errors);
        d.put("auth", operation.effectiveAuthSchemes().toString());
        d.put("service", operation.service().schema().id().toString());
        d.put("name", operation.name());
        return d;
    }

    private static String traitIds(Schema schema) {
        return schema.traits().stream().map(t -> t.traitId().toString()).sorted().collect(Collectors.joining(","));
    }

    /**
     * Gets an operation through the expression the client would use ({@link OperationsClassSpec#operationReference}).
     */
    private static ApiOperation<?, ?> operation(SchemaCodegen codegen, ShapeId id, ClassLoader loader)
        throws ReflectiveOperationException {
        String reference = codegen.operations().operationReference(id).toString();
        if (reference.endsWith("()")) {
            return (ApiOperation<?, ?>) accessor(codegen, id, loader).invoke(null);
        }
        int member = reference.lastIndexOf('.');
        Class<?> holder = Class.forName(binaryName(reference.substring(0, member)), true, loader);
        return (ApiOperation<?, ?>) holder.getField(reference.substring(member + 1)).get(null);
    }

    private static Method accessor(SchemaCodegen codegen, ShapeId id, ClassLoader loader)
        throws ReflectiveOperationException {
        String reference = codegen.operations().operationReference(id).toString();
        String call = reference.substring(0, reference.length() - "()".length());
        int member = call.lastIndexOf('.');
        return Class.forName(call.substring(0, member), true, loader).getMethod(call.substring(member + 1));
    }

    /**
     * Turns a canonical name such as {@code test.ops.model.OpsOperations.GetItem} into a binary name, resolving nested
     * classes from the model package's top-level class.
     */
    private static String binaryName(String canonical) {
        String rest = canonical.substring(MODEL_PACKAGE.length() + 1);
        int dot = rest.indexOf('.');
        return dot < 0 ? canonical : MODEL_PACKAGE + "." + rest.substring(0, dot) + "$" + rest.substring(dot + 1)
                                                                                              .replace('.', '$');
    }

    /**
     * The class that holds one operation in shapes B, C and E, by name from the test model's operation list.
     */
    private static String operationClass(SchemaCodegen codegen, OperationsShape shape, ShapeId id) {
        switch (shape) {
            case CLASSES:
                return MODEL_PACKAGE + "." + id.getName() + "Operation";
            case HOLDERS:
                return codegen.operations().className().reflectionName() + "$" + id.getName();
            case SHARDS:
                return codegen.operations().className().reflectionName() + codegen.operations().shardIndex(id);
            default:
                throw new IllegalArgumentException(shape.toString());
        }
    }

    private static List<ShapeId> operationIds(SchemaCodegen codegen) {
        return new ArrayList<>(codegen.operations().operationFields().keySet());
    }

    private static List<String> simpleNames(SchemaCodegen codegen) {
        return codegen.classSpecs().stream().map(s -> s.className().simpleName()).collect(Collectors.toList());
    }

    private static String source(SchemaCodegen codegen, String simpleName) {
        for (ClassSpec spec : codegen.classSpecs()) {
            if (spec.className().simpleName().equals(simpleName)) {
                return PoetUtils.buildJavaFile(spec).toString();
            }
        }
        throw new AssertionError("No class " + simpleName);
    }

    private Path compile(SchemaCodegen codegen) {
        List<JavaFile> files = new ArrayList<>();
        for (ClassSpec spec : codegen.classSpecs()) {
            files.add(PoetUtils.buildJavaFile(spec));
        }
        return RuntimeCompiler.compileAll(files, dir.resolve("compile-" + System.nanoTime()));
    }

    private static SchemaCodegen generate(OperationsShape shape) {
        return generate(shape, Collections.emptySet());
    }

    private static SchemaCodegen generate(OperationsShape shape, Set<String> reservedNames) {
        return builder(reservedNames).operationsShape(shape)
                                     .operationsShardSize(TEST_SHARD_SIZE)
                                     .build();
    }

    private static SchemaCodegen.Builder builder(Set<String> reservedNames) {
        Model model = model();
        return SchemaCodegen.builder()
                            .model(model)
                            .service(model.expectShape(SERVICE, ServiceShape.class))
                            .policy(policy())
                            .initializers(TraitInitializers.of(Collections.emptyList()))
                            .modelPackage(MODEL_PACKAGE)
                            .internalPackage("test.ops.internal")
                            .serviceName("Ops")
                            .reservedNames(reservedNames)
                            .errorShapeOwner(id -> id.equals(ShapeId.from(NS + "#LegacyMissing"))
                                                   ? ShapeId.from(NS + "#ItemMissing") : id);
    }

    private static TraitInclusionPolicy policy() {
        Model model = model();
        return TraitInclusionPolicy.forService(model, model.expectShape(SERVICE, ServiceShape.class),
                                               TraitInclusionConfig.empty());
    }

    private static Model model() {
        return Model.assembler()
                    .discoverModels(Model.class.getClassLoader())
                    .addUnparsedModel("operations.smithy", resource("operations.smithy"))
                    .assemble()
                    .unwrap();
    }

    private static String resource(String name) {
        URL url = OperationsShapeTest.class.getResource(name);
        try (InputStream in = url.openStream()) {
            return new String(IoUtils.toByteArray(in), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Test-only class loader that defines the compiled classes itself and records the name of every class it defines.
     * The compiled directory is not on the parent's class path, so every generated class goes through
     * {@link #findClass}.
     */
    private static final class RecordingClassLoader extends URLClassLoader {
        private final Set<String> loaded = Collections.synchronizedSet(new HashSet<>());

        private RecordingClassLoader(Path classes) throws IOException {
            super(new URL[] {classes.toUri().toURL()}, RuntimeCompiler.class.getClassLoader());
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            Class<?> type = super.findClass(name);
            loaded.add(name);
            return type;
        }

        Set<String> loaded() {
            return new HashSet<>(loaded);
        }
    }
}
