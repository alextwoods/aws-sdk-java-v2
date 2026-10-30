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

package software.amazon.awssdk.codegen.poet.builder;

import static javax.lang.model.element.Modifier.FINAL;
import static javax.lang.model.element.Modifier.PRIVATE;
import static javax.lang.model.element.Modifier.PUBLIC;
import static javax.lang.model.element.Modifier.STATIC;

import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.CodeBlock;
import com.squareup.javapoet.MethodSpec;
import com.squareup.javapoet.ParameterizedTypeName;
import com.squareup.javapoet.TypeName;
import com.squareup.javapoet.TypeSpec;
import com.squareup.javapoet.WildcardTypeName;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.poet.ClassSpec;
import software.amazon.awssdk.codegen.poet.PoetUtils;
import software.amazon.awssdk.codegen.poet.schema.ClientProtocolSelection;
import software.amazon.awssdk.codegen.poet.schema.ClientProtocolSelection.DeclaredProtocol;
import software.amazon.awssdk.core.client.protocol.ClientProtocolFactory;

/**
 * The {@code <Svc>Protocol} enum of a client with runtime protocol selection (task 15.2, Requirements 12.8–12.10,
 * design A.11, OD-21): one constant per protocol the service declares, in Requirement 12.3 priority order, so the first
 * constant is the default. Each constant references its protocol's factory directly ({@code <Factory>.INSTANCE}), so
 * selecting a protocol needs no {@code ServiceLoader} lookup. The generated base builder's
 * {@code serviceProtocol(<Svc>Protocol)} creates the protocol from the constant.
 */
public class ProtocolEnumClass implements ClassSpec {
    private static final ClassName SHAPE_ID = ClassName.get("software.amazon.awssdk.schema", "ShapeId");
    private static final TypeName FACTORY_TYPE =
        ParameterizedTypeName.get(ClassName.get(ClientProtocolFactory.class), WildcardTypeName.subtypeOf(Object.class));

    private final IntermediateModel model;
    private final ClientProtocolSelection selection;

    public ProtocolEnumClass(IntermediateModel model) {
        this.model = model;
        this.selection = ClientProtocolSelection.forModel(model).orElseThrow(
            () -> new IllegalArgumentException("Service " + model.serviceId() + " has no runtime protocol selection"));
    }

    @Override
    public ClassName className() {
        return selection.protocolEnumClass();
    }

    @Override
    public TypeSpec poetSpec() {
        ClassName enumClass = className();
        TypeSpec.Builder builder = PoetUtils.createEnumBuilder(enumClass)
                                            .addAnnotation(SdkPublicApi.class)
                                            .addJavadoc(javadoc());

        List<DeclaredProtocol> protocols = selection.declaredProtocols();
        for (int i = 0; i < protocols.size(); i++) {
            DeclaredProtocol protocol = protocols.get(i);
            builder.addEnumConstant(protocol.constantName(),
                                    TypeSpec.anonymousClassBuilder("$T.INSTANCE", protocol.factoryClass())
                                            .addJavadoc("The {@code $L} protocol$L.\n", protocol.id(),
                                                        i == 0 ? " (the default)" : "")
                                            .build());
        }

        builder.addField(FACTORY_TYPE, "factory", PRIVATE, FINAL);
        builder.addMethod(MethodSpec.constructorBuilder()
                                    .addParameter(FACTORY_TYPE, "factory")
                                    .addStatement("this.factory = factory")
                                    .build());
        builder.addMethod(MethodSpec.methodBuilder("protocolId")
                                    .addModifiers(PUBLIC)
                                    .returns(SHAPE_ID)
                                    .addJavadoc("@return the shape ID of the protocol's definition trait, such as "
                                                + "{@code $L}, which is the {@code id()} of the protocol the client "
                                                + "creates\n", protocols.get(0).id())
                                    .addStatement("return factory.id()")
                                    .build());
        builder.addMethod(MethodSpec.methodBuilder("factory")
                                    .returns(FACTORY_TYPE)
                                    .addJavadoc("@return the factory of the protocol\n")
                                    .addStatement("return factory")
                                    .build());
        builder.addMethod(protocolIdsMethod(enumClass));
        return builder.build();
    }

    private MethodSpec protocolIdsMethod(ClassName enumClass) {
        return MethodSpec.methodBuilder("protocolIds")
                         .addModifiers(STATIC)
                         .returns(ParameterizedTypeName.get(ClassName.get(List.class), SHAPE_ID))
                         .addJavadoc("@return the {@link #protocolId()} of each constant, in declaration order\n")
                         .addStatement("$T<$T> ids = new $T<>()", List.class, SHAPE_ID, ArrayList.class)
                         .beginControlFlow("for ($T protocol : values())", enumClass)
                         .addStatement("ids.add(protocol.protocolId())")
                         .endControlFlow()
                         .addStatement("return $T.unmodifiableList(ids)", Collections.class)
                         .build();
    }

    private CodeBlock javadoc() {
        List<DeclaredProtocol> protocols = selection.declaredProtocols();
        String example = (protocols.size() > 1 ? protocols.get(1) : protocols.get(0)).constantName();
        ClassName syncClient = ClassName.get(model.getMetadata().getFullClientPackageName(),
                                             model.getMetadata().getSyncInterface());
        ClassName baseBuilder = ClassName.get(model.getMetadata().getFullClientPackageName(),
                                              model.getMetadata().getBaseBuilderInterface());
        CodeBlock.Builder javadoc = CodeBlock.builder();
        javadoc.add("The protocols the service of {@link $T} declares, for {@link $T#serviceProtocol($T)}. The client "
                    + "creates the selected protocol with the service's own settings, as it creates the default.\n",
                    syncClient, baseBuilder, className());
        javadoc.add("<p>\n");
        javadoc.add("The constants are in the SDK's default-protocol priority order, so the first, {@link #$L}, is the "
                    + "default:\n", protocols.get(0).constantName());
        javadoc.add("<ul>\n");
        for (DeclaredProtocol protocol : protocols) {
            javadoc.add("<li>{@link #$L}: {@code $L}</li>\n", protocol.constantName(), protocol.id());
        }
        javadoc.add("</ul>\n");
        javadoc.add("<pre>{@code $T.builder().serviceProtocol($T.$L).build();}</pre>\n", syncClient, className(), example);
        return javadoc.build();
    }
}
