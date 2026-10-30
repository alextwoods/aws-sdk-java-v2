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

import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.CodeBlock;
import com.squareup.javapoet.MethodSpec;
import com.squareup.javapoet.ParameterizedTypeName;
import com.squareup.javapoet.TypeName;
import com.squareup.javapoet.TypeSpec;
import com.squareup.javapoet.TypeVariableName;
import com.squareup.javapoet.WildcardTypeName;
import java.util.List;
import java.util.function.Consumer;
import javax.lang.model.element.Modifier;
import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.auth.token.credentials.SdkTokenProvider;
import software.amazon.awssdk.auth.token.credentials.aws.DefaultAwsTokenProvider;
import software.amazon.awssdk.auth.token.signer.aws.BearerTokenSigner;
import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder;
import software.amazon.awssdk.codegen.internal.Utils;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.model.service.ClientContextParam;
import software.amazon.awssdk.codegen.poet.ClassSpec;
import software.amazon.awssdk.codegen.poet.PoetUtils;
import software.amazon.awssdk.codegen.poet.auth.scheme.AuthSchemeSpecUtils;
import software.amazon.awssdk.codegen.poet.rules.EndpointParamsKnowledgeIndex;
import software.amazon.awssdk.codegen.poet.rules.EndpointRulesSpecUtils;
import software.amazon.awssdk.codegen.poet.schema.ClientProtocolSelection;
import software.amazon.awssdk.codegen.utils.AuthUtils;
import software.amazon.awssdk.core.SdkSystemSetting;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.client.config.SdkAdvancedClientOption;
import software.amazon.awssdk.core.client.protocol.ClientProtocol;
import software.amazon.awssdk.http.auth.aws.signer.RegionSet;
import software.amazon.awssdk.identity.spi.IdentityProvider;
import software.amazon.awssdk.identity.spi.TokenIdentity;
import software.amazon.awssdk.utils.internal.CodegenNamingUtils;

public class BaseClientBuilderInterface implements ClassSpec {
    static final ParameterizedTypeName PROTOCOL_TYPE_NAME =
        ParameterizedTypeName.get(ClassName.get(ClientProtocol.class), WildcardTypeName.subtypeOf(Object.class),
                                  WildcardTypeName.subtypeOf(Object.class));
    private static final ParameterizedTypeName TOKEN_IDENTITY_PROVIDER_TYPE_NAME =
        ParameterizedTypeName.get(ClassName.get(IdentityProvider.class), WildcardTypeName.subtypeOf(TokenIdentity.class));

    private final IntermediateModel model;
    private final String basePackage;
    private final ClassName builderInterfaceName;
    private final EndpointRulesSpecUtils endpointRulesSpecUtils;
    private final AuthSchemeSpecUtils authSchemeSpecUtils;

    private final EndpointParamsKnowledgeIndex endpointParamsKnowledgeIndex;

    public BaseClientBuilderInterface(IntermediateModel model) {
        this.model = model;
        this.basePackage = model.getMetadata().getFullClientPackageName();
        this.builderInterfaceName = ClassName.get(basePackage, model.getMetadata().getBaseBuilderInterface());
        this.endpointRulesSpecUtils = new EndpointRulesSpecUtils(model);
        this.authSchemeSpecUtils = new AuthSchemeSpecUtils(model);
        this.endpointParamsKnowledgeIndex = EndpointParamsKnowledgeIndex.of(model);
    }

    @Override
    public TypeSpec poetSpec() {
        TypeSpec.Builder builder = PoetUtils.createInterfaceBuilder(builderInterfaceName)
                        .addAnnotation(SdkPublicApi.class)
                        .addTypeVariable(PoetUtils.createBoundedTypeVariableName("B", builderInterfaceName, "B", "C"))
                        .addTypeVariable(TypeVariableName.get("C"))
                        .addSuperinterface(PoetUtils.createParameterizedTypeName(AwsClientBuilder.class, "B", "C"))
                        .addJavadoc(getJavadoc());

        if (model.getEndpointOperation().isPresent()) {
            if (model.getCustomizationConfig().isEnableEndpointDiscoveryMethodRequired()) {
                builder.addMethod(enableEndpointDiscovery());
            }

            builder.addMethod(endpointDiscovery());
        }

        if (model.getCustomizationConfig().getServiceConfig().getClassName() != null) {
            builder.addMethod(serviceConfigurationMethod());
            builder.addMethod(serviceConfigurationConsumerBuilderMethod());
        }

        builder.addMethod(endpointProviderMethod());
        builder.addMethod(authSchemeProviderMethod());

        if (hasClientContextParams()) {
            model.getClientContextParams().forEach((n, m) -> builder.addMethod(clientContextParamSetter(n, m)));
        }

        if (hasSdkClientContextParams()) {
            model.getCustomizationConfig().getCustomClientContextParams()
                 .forEach((n, m) -> builder.addMethod(clientContextParamSetter(n, m)));
        }

        endpointParamsKnowledgeIndex.accountIdEndpointModeInterfaceMethodSpec().ifPresent(builder::addMethod);

        if (generateTokenProviderMethod()) {
            builder.addMethod(tokenProviderMethod());
            builder.addMethod(tokenIdentityProviderMethod());
        }

        if (hasRequestAlgorithmMember(model)) {
            builder.addMethod(requestChecksumCalculationMethod());
        }

        if (hasResponseAlgorithms(model)) {
            builder.addMethod(responseChecksumValidationMethod());
        }

        if (authSchemeSpecUtils.hasSigV4aSupport()) {
            builder.addMethod(sigv4aSigningRegionSetMethod());
        }

        ClientProtocolSelection.forModel(model).ifPresent(p -> {
            builder.addMethod(protocolMethod(p));
            builder.addMethod(serviceProtocolMethod(p));
        });

        return builder.build();
    }

    /**
     * The runtime protocol override (Requirements 12.1, 16.3): a default method, so that existing implementations of
     * the interface still compile.
     */
    private MethodSpec protocolMethod(ClientProtocolSelection selection) {
        return MethodSpec.methodBuilder("protocol")
                         .addModifiers(Modifier.PUBLIC, Modifier.DEFAULT)
                         .addParameter(PROTOCOL_TYPE_NAME, "protocol")
                         .addJavadoc("Set the {@link $T} the client serializes requests and deserializes responses and errors "
                                     + "with. This is optional; if none is provided, or it is set to null, the client uses the "
                                     + "service's default protocol.\n"
                                     + "<p>\n"
                                     + "To use one of the protocols the service declares, prefer {@link #serviceProtocol($T)}, "
                                     + "which creates the protocol with the service's own settings. Setting both fails the "
                                     + "build with an {@link $T}.\n"
                                     + "<p>\n"
                                     + "The protocol's message exchange must match the client transport's; otherwise building "
                                     + "the client fails with an {@link $T}.",
                                     ClientProtocol.class, selection.protocolEnumClass(), IllegalStateException.class,
                                     IllegalStateException.class)
                         .returns(TypeVariableName.get("B"))
                         .addStatement("throw new $T()", UnsupportedOperationException.class)
                         .build();
    }

    /**
     * Protocol selection by constant (Requirements 12.8–12.10, 16.3, task 15.2): a default method, like
     * {@link #protocolMethod}. It has its own name, not a {@code protocol(<Svc>Protocol)} overload, so that a literal
     * {@code protocol(null)} still compiles (task 15.1).
     */
    private MethodSpec serviceProtocolMethod(ClientProtocolSelection selection) {
        ClassName protocolEnum = selection.protocolEnumClass();
        List<ClientProtocolSelection.DeclaredProtocol> declared = selection.declaredProtocols();
        String defaultConstant = declared.get(0).constantName();
        String example = (declared.size() > 1 ? declared.get(1) : declared.get(0)).constantName();
        ClassName syncClient = ClassName.get(basePackage, model.getMetadata().getSyncInterface());
        return MethodSpec.methodBuilder("serviceProtocol")
                         .addModifiers(Modifier.PUBLIC, Modifier.DEFAULT)
                         .addParameter(protocolEnum, "serviceProtocol")
                         .addJavadoc("Select one of the protocols the service declares. The client creates the protocol with "
                                     + "the service's own settings, as it creates the default. This is optional; if none is "
                                     + "provided, or it is set to null, the client uses the default protocol, "
                                     + "{@link $T#$L}.\n"
                                     + "<p>\n"
                                     + "Setting both this and {@link #protocol($T)} fails the build with an {@link $T}.\n"
                                     + "<pre>{@code $T.builder().serviceProtocol($T.$L).build();}</pre>",
                                     protocolEnum, defaultConstant, ClientProtocol.class, IllegalStateException.class,
                                     syncClient, protocolEnum, example)
                         .returns(TypeVariableName.get("B"))
                         .addStatement("throw new $T()", UnsupportedOperationException.class)
                         .build();
    }

    private CodeBlock getJavadoc() {
        return CodeBlock.of("This includes configuration specific to $L that is supported by both {@link $T} and {@link $T}.",
                            model.getMetadata().getDescriptiveServiceName(),
                            ClassName.get(basePackage, model.getMetadata().getSyncBuilderInterface()),
                            ClassName.get(basePackage, model.getMetadata().getAsyncBuilderInterface()));
    }

    private MethodSpec enableEndpointDiscovery() {
        return MethodSpec.methodBuilder("enableEndpointDiscovery")
                         .addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT)
                         .returns(TypeVariableName.get("B"))
                         .addAnnotation(Deprecated.class)
                         .addJavadoc("@deprecated Use {@link #endpointDiscoveryEnabled($T)} instead.", boolean.class)
                         .build();
    }

    private MethodSpec endpointDiscovery() {
        return MethodSpec.methodBuilder("endpointDiscoveryEnabled")
                         .addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT)
                         .returns(TypeVariableName.get("B"))
                         .addParameter(boolean.class, "endpointDiscovery")
                         .build();
    }

    private MethodSpec serviceConfigurationMethod() {
        ClassName serviceConfiguration = ClassName.get(basePackage,
                                                        model.getCustomizationConfig().getServiceConfig().getClassName());
        return MethodSpec.methodBuilder("serviceConfiguration")
                         .addModifiers(Modifier.ABSTRACT, Modifier.PUBLIC)
                         .returns(TypeVariableName.get("B"))
                         .addParameter(serviceConfiguration, "serviceConfiguration")
                         .build();
    }

    private MethodSpec serviceConfigurationConsumerBuilderMethod() {
        ClassName serviceConfiguration = ClassName.get(basePackage,
                                                        model.getCustomizationConfig().getServiceConfig().getClassName());
        TypeName consumerBuilder = ParameterizedTypeName.get(ClassName.get(Consumer.class),
                                                             serviceConfiguration.nestedClass("Builder"));
        return MethodSpec.methodBuilder("serviceConfiguration")
                         .addModifiers(Modifier.DEFAULT, Modifier.PUBLIC)
                         .returns(TypeVariableName.get("B"))
                         .addParameter(consumerBuilder, "serviceConfiguration")
                         .addStatement("return serviceConfiguration($T.builder().applyMutation(serviceConfiguration).build())",
                                       serviceConfiguration)
                         .build();
    }

    private MethodSpec endpointProviderMethod() {
        return MethodSpec.methodBuilder("endpointProvider")
                         .addModifiers(Modifier.PUBLIC, Modifier.DEFAULT)
                         .addParameter(endpointRulesSpecUtils.providerInterfaceName(), "endpointProvider")
                         .addJavadoc("Set the {@link $T} implementation that will be used by the client to determine "
                                     + "the endpoint for each request. This is optional; if none is provided a "
                                     + "default implementation will be used the SDK.",
                                     endpointRulesSpecUtils.providerInterfaceName())
                         .returns(TypeVariableName.get("B"))
                         .addStatement("throw new $T()", UnsupportedOperationException.class)
                         .build();
    }

    private MethodSpec authSchemeProviderMethod() {
        return MethodSpec.methodBuilder("authSchemeProvider")
                         .addModifiers(Modifier.PUBLIC, Modifier.DEFAULT)
                         .addParameter(authSchemeSpecUtils.providerInterfaceName(), "authSchemeProvider")
                         .addJavadoc("Set the {@link $T} implementation that will be used by the client to resolve the "
                                     + "auth scheme for each request. This is optional; if none is provided a "
                                     + "default implementation will be used the SDK.",
                                     authSchemeSpecUtils.providerInterfaceName())
                         .returns(TypeVariableName.get("B"))
                         .addStatement("throw new $T()", UnsupportedOperationException.class)
                         .build();
    }

    private MethodSpec requestChecksumCalculationMethod() {
        return MethodSpec.methodBuilder("requestChecksumCalculation")
                         .addModifiers(Modifier.PUBLIC, Modifier.DEFAULT)
                         .addParameter(RequestChecksumCalculation.class, "requestChecksumCalculation")
                         .addJavadoc("Configures the client behavior for request checksum calculation.")
                         .returns(TypeVariableName.get("B"))
                         .addStatement("throw new $T()", UnsupportedOperationException.class)
                         .build();
    }

    private MethodSpec responseChecksumValidationMethod() {
        return MethodSpec.methodBuilder("responseChecksumValidation")
                         .addModifiers(Modifier.PUBLIC, Modifier.DEFAULT)
                         .addParameter(ResponseChecksumValidation.class, "responseChecksumValidation")
                         .addJavadoc("Configures the client behavior for response checksum validation.")
                         .returns(TypeVariableName.get("B"))
                         .addStatement("throw new $T()", UnsupportedOperationException.class)
                         .build();
    }

    private MethodSpec clientContextParamSetter(String name, ClientContextParam param) {
        String setterName = Utils.unCapitalize(CodegenNamingUtils.pascalCase(name));
        TypeName type = endpointRulesSpecUtils.toJavaType(param.getType());

        MethodSpec.Builder b = MethodSpec.methodBuilder(setterName)
                                         .addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT)
                                         .addParameter(type, setterName)
                                         .returns(TypeVariableName.get("B"));

        PoetUtils.addJavadoc(b::addJavadoc, param.getDocumentation());

        return b.build();
    }

    private boolean generateTokenProviderMethod() {
        return AuthUtils.usesBearerAuth(model);
    }

    private MethodSpec tokenProviderMethod() {
        return MethodSpec.methodBuilder("tokenProvider")
                         .addModifiers(Modifier.PUBLIC, Modifier.DEFAULT)
                         .returns(TypeVariableName.get("B"))
                         .addParameter(SdkTokenProvider.class, "tokenProvider")
                         .addJavadoc("Set the token provider to use for bearer token authorization. This is optional, if none "
                                     + "is provided, the SDK will use {@link $T}.\n"
                                     + "<p>\n"
                                     + "If the service, or any of its operations require Bearer Token Authorization, then the "
                                     + "SDK will default to this token provider to retrieve the token to use for authorization.\n"
                                     + "<p>\n"
                                     + "This provider works in conjunction with the {@code $T.TOKEN_SIGNER} set on the client. "
                                     + "By default it is {@link $T}.",
                                     DefaultAwsTokenProvider.class,
                                     SdkAdvancedClientOption.class,
                                     BearerTokenSigner.class)
                         .addStatement("return tokenProvider(($T) tokenProvider)", TOKEN_IDENTITY_PROVIDER_TYPE_NAME)
                         .build();
    }

    private MethodSpec tokenIdentityProviderMethod() {
        return MethodSpec.methodBuilder("tokenProvider")
                         .addModifiers(Modifier.PUBLIC, Modifier.DEFAULT)
                         .returns(TypeVariableName.get("B"))
                         .addParameter(TOKEN_IDENTITY_PROVIDER_TYPE_NAME, "tokenProvider")
                         .addJavadoc("Set the token provider to use for bearer token authorization. This is optional, if none "
                                     + "is provided, the SDK will use {@link $T}.\n"
                                     + "<p>\n"
                                     + "If the service, or any of its operations require Bearer Token Authorization, then the "
                                     + "SDK will default to this token provider to retrieve the token to use for authorization.\n"
                                     + "<p>\n"
                                     + "This provider works in conjunction with the {@code $T.TOKEN_SIGNER} set on the client. "
                                     + "By default it is {@link $T}.",
                                     DefaultAwsTokenProvider.class,
                                     SdkAdvancedClientOption.class,
                                     BearerTokenSigner.class)
                         .addStatement("throw new $T()", UnsupportedOperationException.class)
                         .build();
    }

    @Override
    public ClassName className() {
        return builderInterfaceName;
    }

    private boolean hasClientContextParams() {
        return model.getClientContextParams() != null && !model.getClientContextParams().isEmpty();
    }

    private boolean hasSdkClientContextParams() {
        return model.getCustomizationConfig() != null
               && model.getCustomizationConfig().getCustomClientContextParams() != null
               && !model.getCustomizationConfig().getCustomClientContextParams().isEmpty();
    }

    private MethodSpec sigv4aSigningRegionSetMethod() {
        return MethodSpec.methodBuilder("sigv4aSigningRegionSet")
                         .addModifiers(Modifier.PUBLIC, Modifier.DEFAULT)
                         .addParameter(RegionSet.class, "sigv4aSigningRegionSet")
                         .addJavadoc("Sets the {@link $T} to be used for operations using Sigv4a signing requests.\n" +
                                     "This is optional; if not provided, the following precedence is used:\n" +
                                     "<ol>\n" +
                                     "    <li>{@link $T#AWS_SIGV4A_SIGNING_REGION_SET}.</li>\n" +
                                     "    <li>as <code>sigv4a_signing_region_set</code> in the configuration file.</li>\n" +
                                     "    <li>The region configured for the client.</li>\n" +
                                     "</ol>\n",
                                     RegionSet.class,
                                     SdkSystemSetting.class)
                         .returns(TypeVariableName.get("B"))
                         .addStatement("throw new $T()", UnsupportedOperationException.class)
                         .build();
    }

    private boolean hasRequestAlgorithmMember(IntermediateModel model) {
        return model.getOperations().values().stream()
                    .anyMatch(opModel -> opModel.getHttpChecksum() != null
                                         && opModel.getHttpChecksum().getRequestAlgorithmMember() != null);
    }

    private boolean hasResponseAlgorithms(IntermediateModel model) {
        return model.getOperations().values().stream()
                    .anyMatch(opModel -> opModel.getHttpChecksum() != null
                                         && opModel.getHttpChecksum().getResponseAlgorithms() != null);
    }
}
