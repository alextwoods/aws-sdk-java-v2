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

import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.CodeBlock;
import com.squareup.javapoet.FieldSpec;
import com.squareup.javapoet.MethodSpec;
import com.squareup.javapoet.ParameterizedTypeName;
import com.squareup.javapoet.TypeName;
import com.squareup.javapoet.TypeSpec;
import com.squareup.javapoet.WildcardTypeName;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.lang.model.element.Modifier;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.codegen.schema.SchemaRuntimeType;
import software.amazon.smithy.model.shapes.ShapeId;

/**
 * Renders the nested {@code Shapes} classes of one schema class under {@link SchemaClassRefs#SWITCH} and
 * {@link SchemaClassRefs#LAZY} (design 2.2, 2.3): one instance per shape, whose {@code get()} switches over the
 * structures' {@code newShapeBuilder()} calls, so building the schema field links no model class. Under {@code lazy}
 * the class also implements {@code ShapeClassSupplier}, whose {@code shapeClass()} switches over the structures' and
 * enums' class literals, so building the schema field loads no model class either.
 *
 * <p>For example:
 * <pre>{@code
 * static final class Shapes implements Supplier<ShapeBuilder<?>> {
 *     private final int index;
 *
 *     Shapes(int index) {
 *         this.index = index;
 *     }
 *
 *     @Override
 *     public ShapeBuilder<?> get() {
 *         switch (index) {
 *             case 0:
 *                 return DescribeCapacityBlockStatusResponse.newShapeBuilder();
 *             default:
 *                 throw new IllegalStateException("No shape builder for index " + index + " of Ec2Schemas5.Shapes");
 *         }
 *     }
 * }
 * }</pre>
 *
 * <p>Entries are numbered in the order they are added (field order). Every {@value #MAX_ENTRIES} entries start a new
 * class, {@code Shapes1}, {@code Shapes2}, …, so no switch method approaches the JIT's 8,000-byte limit. The
 * constructor is package-private, so that the enclosing class creates instances without a synthetic accessor.
 */
@SdkInternalApi
final class ShapesClassSpec {
    /**
     * The most entries of one {@code Shapes} class.
     */
    static final int MAX_ENTRIES = 512;

    private static final String INDEX = "index";
    private static final TypeName SHAPE_BUILDER_SUPPLIER =
        ParameterizedTypeName.get(SchemaRuntimeType.SUPPLIER,
                                  ParameterizedTypeName.get(SchemaRuntimeType.SHAPE_BUILDER,
                                                            WildcardTypeName.subtypeOf(Object.class)));

    private final ClassName owner;
    private final boolean suppliesClasses;
    private final List<Entry> entries = new ArrayList<>();
    private final Map<ShapeId, Entry> byShapeId = new HashMap<>();

    /**
     * @param owner the class that holds the schema fields and nests the {@code Shapes} classes
     * @param suppliesClasses whether the classes implement {@code ShapeClassSupplier} ({@link SchemaClassRefs#LAZY})
     */
    ShapesClassSpec(ClassName owner, boolean suppliesClasses) {
        this.owner = owner;
        this.suppliesClasses = suppliesClasses;
    }

    /**
     * Adds a structure or union whose builder supplier is a {@code Shapes} instance.
     *
     * @param shapeId the shape
     * @param modelClass its model class, whose {@code newShapeBuilder()} {@code get()} calls
     */
    void addStructure(ShapeId shapeId, ClassName modelClass) {
        add(shapeId, modelClass, true);
    }

    /**
     * Adds an enum whose class a {@code Shapes} instance supplies; only with {@code suppliesClasses}.
     *
     * @param shapeId the shape
     * @param enumClass its enum class
     */
    void addEnum(ShapeId shapeId, ClassName enumClass) {
        if (!suppliesClasses) {
            throw new IllegalStateException("Enum " + shapeId + " needs a Shapes class that supplies classes");
        }
        add(shapeId, enumClass, false);
    }

    private void add(ShapeId shapeId, ClassName type, boolean structure) {
        int ordinal = entries.size();
        int chunk = ordinal / MAX_ENTRIES;
        Entry entry = new Entry(owner.nestedClass("Shapes" + (chunk == 0 ? "" : String.valueOf(chunk))),
                                ordinal % MAX_ENTRIES, type, structure);
        if (byShapeId.put(shapeId, entry) != null) {
            throw new IllegalStateException("Shape " + shapeId + " has two Shapes entries in " + owner);
        }
        entries.add(entry);
    }

    /**
     * @param shapeId a shape that was added
     * @return the expression {@code new Shapes(i)} (or {@code Shapes1}, …) of the shape's entry
     */
    CodeBlock reference(ShapeId shapeId) {
        Entry entry = byShapeId.get(shapeId);
        if (entry == null) {
            throw new IllegalStateException("Shape " + shapeId + " has no Shapes entry in " + owner);
        }
        return CodeBlock.of("new $T($L)", entry.nestedClass, entry.index);
    }

    /**
     * @return whether no shape was added, so no class is rendered
     */
    boolean isEmpty() {
        return entries.isEmpty();
    }

    /**
     * @return the nested classes, {@code Shapes} first; none if no shape was added
     */
    List<TypeSpec> specs() {
        if (entries.isEmpty()) {
            return Collections.emptyList();
        }
        List<TypeSpec> result = new ArrayList<>();
        for (int start = 0; start < entries.size(); start += MAX_ENTRIES) {
            result.add(spec(entries.subList(start, Math.min(entries.size(), start + MAX_ENTRIES))));
        }
        return result;
    }

    private TypeSpec spec(List<Entry> chunk) {
        ClassName name = chunk.get(0).nestedClass;
        String displayName = owner.simpleName() + "." + name.simpleName();
        TypeSpec.Builder type = TypeSpec.classBuilder(name)
                                        .addModifiers(Modifier.STATIC, Modifier.FINAL)
                                        .addSuperinterface(SHAPE_BUILDER_SUPPLIER)
                                        .addJavadoc("Builder suppliers$L of the shapes of $T, selected by index.\n",
                                                    suppliesClasses ? " and classes" : "", owner)
                                        .addField(FieldSpec.builder(int.class, INDEX, Modifier.PRIVATE, Modifier.FINAL)
                                                           .build())
                                        .addMethod(MethodSpec.constructorBuilder()
                                                             .addParameter(int.class, INDEX)
                                                             .addStatement("this.$N = $N", INDEX, INDEX)
                                                             .build());
        TypeName builderType = ParameterizedTypeName.get(SchemaRuntimeType.SHAPE_BUILDER,
                                                         WildcardTypeName.subtypeOf(Object.class));
        MethodSpec.Builder get = MethodSpec.methodBuilder("get")
                                           .addAnnotation(Override.class)
                                           .addModifiers(Modifier.PUBLIC)
                                           .returns(builderType);
        List<CodeBlock> builderCases = new ArrayList<>();
        for (Entry entry : chunk) {
            if (entry.structure) {
                builderCases.add(CodeBlock.of("case $L:\n$>return $T.newShapeBuilder();\n$<", entry.index, entry.type));
            }
        }
        type.addMethod(get.addCode(switchOver(builderCases, "No shape builder", displayName)).build());

        if (suppliesClasses) {
            type.addSuperinterface(SchemaRuntimeType.SHAPE_CLASS_SUPPLIER);
            List<CodeBlock> classCases = new ArrayList<>();
            for (Entry entry : chunk) {
                classCases.add(CodeBlock.of("case $L:\n$>return $T.class;\n$<", entry.index, entry.type));
            }
            type.addMethod(MethodSpec.methodBuilder("shapeClass")
                                     .addAnnotation(Override.class)
                                     .addModifiers(Modifier.PUBLIC)
                                     .returns(ParameterizedTypeName.get(ClassName.get(Class.class),
                                                                        WildcardTypeName.subtypeOf(Object.class)))
                                     .addCode(switchOver(classCases, "No shape class", displayName))
                                     .build());
        }
        return type.build();
    }

    private static CodeBlock switchOver(List<CodeBlock> cases, String message, String displayName) {
        CodeBlock failure = CodeBlock.of("throw new $T($S + $N + $S);\n", IllegalStateException.class,
                                         message + " for index ", INDEX, " of " + displayName);
        if (cases.isEmpty()) {
            return failure;
        }
        CodeBlock.Builder code = CodeBlock.builder().beginControlFlow("switch ($N)", INDEX);
        for (CodeBlock c : cases) {
            code.add(c);
        }
        return code.add("default:\n$>$L$<", failure).endControlFlow().build();
    }

    private static final class Entry {
        private final ClassName nestedClass;
        private final int index;
        private final ClassName type;
        private final boolean structure;

        private Entry(ClassName nestedClass, int index, ClassName type, boolean structure) {
            this.nestedClass = nestedClass;
            this.index = index;
            this.type = type;
            this.structure = structure;
        }
    }
}
