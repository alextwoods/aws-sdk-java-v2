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
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.model.intermediate.Metadata;
import software.amazon.awssdk.codegen.utils.ProtocolUtils;
import software.amazon.smithy.model.Model;
import software.amazon.smithy.model.knowledge.ServiceIndex;
import software.amazon.smithy.model.shapes.ServiceShape;
import software.amazon.smithy.model.shapes.ShapeId;

/**
 * The runtime protocol selection of a client generated with schema-based serialization (design A.11, Requirements
 * 12.1–12.4): the default protocol, picked from the protocol traits the service declares in
 * {@link ProtocolUtils#CLIENT_PROTOCOL_PRIORITY} order, and the {@code ClientProtocolFactory} the generated base
 * builder references for it.
 *
 * <p>A client gets runtime protocol selection only when the factory of its default protocol is available to it:
 * <ul>
 *     <li>{@link #FACTORIES}, available to every service: {@code smithy.protocols#rpcv2Cbor};</li>
 *     <li>{@link #STAGED_FACTORIES}, available only to services whose {@code customization.config} sets
 *     {@code stagedClientProtocols} (the Protocol_Test_Services): {@code aws.protocols#awsJson1_0},
 *     {@code aws.protocols#awsJson1_1}, {@code aws.protocols#restJson1}, {@code aws.protocols#restXml},
 *     {@code aws.protocols#awsQuery} and {@code aws.protocols#ec2Query}. Phase 4 adds each new protocol here so its
 *     protocol tests run on the new path, while the prototype services that default to it keep the legacy path until
 *     phase 5 (tasks 9.2–9.4) moves them.</li>
 * </ul>
 * A service whose default protocol has no available factory keeps the legacy builder, because its calls still run on
 * the legacy marshallers and would ignore a configured protocol. A runtime override ({@code protocol(...)}) of a client
 * that has runtime protocol selection may use any registered factory, staged or not.
 *
 * <p>Staging restricts only the default. A client that has runtime protocol selection also gets a {@code <Svc>Protocol}
 * enum ({@link #protocolEnumClass()}) with one constant per {@linkplain #declaredProtocols() declared protocol}, whose
 * factory may be any factory class, staged or not (Requirements 12.8–12.10, task 15.2).
 */
@SdkInternalApi
public final class ClientProtocolSelection {
    private static final Map<ShapeId, ClassName> FACTORIES;
    private static final Map<ShapeId, ClassName> STAGED_FACTORIES;
    /**
     * The name of each protocol's constant in a {@code <Svc>Protocol} enum.
     */
    private static final Map<ShapeId, String> CONSTANT_NAMES;

    static {
        Map<ShapeId, String> constantNames = new HashMap<>();
        constantNames.put(ShapeId.from("smithy.protocols#rpcv2Cbor"), "RPC_V2_CBOR");
        constantNames.put(ShapeId.from("aws.protocols#awsJson1_0"), "AWS_JSON_1_0");
        constantNames.put(ShapeId.from("aws.protocols#awsJson1_1"), "AWS_JSON_1_1");
        constantNames.put(ShapeId.from("aws.protocols#restJson1"), "REST_JSON_1");
        constantNames.put(ShapeId.from("aws.protocols#restXml"), "REST_XML");
        constantNames.put(ShapeId.from("aws.protocols#awsQuery"), "AWS_QUERY");
        constantNames.put(ShapeId.from("aws.protocols#ec2Query"), "EC2_QUERY");
        CONSTANT_NAMES = Collections.unmodifiableMap(constantNames);

        Map<ShapeId, ClassName> factories = new HashMap<>();
        factories.put(ShapeId.from("smithy.protocols#rpcv2Cbor"),
                      ClassName.get("software.amazon.awssdk.protocols.client.rpcv2", "RpcV2CborProtocol", "Factory"));
        FACTORIES = Collections.unmodifiableMap(factories);

        Map<ShapeId, ClassName> staged = new HashMap<>();
        staged.put(ShapeId.from("aws.protocols#awsJson1_0"),
                   ClassName.get("software.amazon.awssdk.protocols.client.awsjson", "AwsJson1Protocol", "Factory"));
        staged.put(ShapeId.from("aws.protocols#awsJson1_1"),
                   ClassName.get("software.amazon.awssdk.protocols.client.awsjson", "AwsJson11Protocol", "Factory"));
        staged.put(ShapeId.from("aws.protocols#restJson1"),
                   ClassName.get("software.amazon.awssdk.protocols.client.restjson", "RestJsonClientProtocol", "Factory"));
        staged.put(ShapeId.from("aws.protocols#restXml"),
                   ClassName.get("software.amazon.awssdk.protocols.client.restxml", "RestXmlClientProtocol", "Factory"));
        staged.put(ShapeId.from("aws.protocols#awsQuery"),
                   ClassName.get("software.amazon.awssdk.protocols.client.awsquery", "AwsQueryClientProtocol", "Factory"));
        staged.put(ShapeId.from("aws.protocols#ec2Query"),
                   ClassName.get("software.amazon.awssdk.protocols.client.awsquery", "Ec2QueryClientProtocol", "Factory"));
        STAGED_FACTORIES = Collections.unmodifiableMap(staged);
    }

    private final ShapeId defaultProtocol;
    private final ClassName factoryClass;
    private final List<DeclaredProtocol> declaredProtocols;
    private final ClassName protocolEnumClass;
    private final ClassName serviceSchemasClass;
    private final ClassName baseExceptionClass;
    private final String serviceVersion;

    private ClientProtocolSelection(ShapeId defaultProtocol, ClassName factoryClass,
                                    List<DeclaredProtocol> declaredProtocols, Metadata metadata) {
        this.defaultProtocol = defaultProtocol;
        this.factoryClass = factoryClass;
        this.declaredProtocols = Collections.unmodifiableList(declaredProtocols);
        this.protocolEnumClass = ClassName.get(metadata.getFullClientPackageName(),
                                               metadata.getServiceName() + "Protocol");
        this.serviceSchemasClass = ServiceSchemasGenerator.className(metadata.getFullInternalPackageName(),
                                                                     metadata.getServiceName());
        this.baseExceptionClass = ClassName.get(metadata.getFullModelPackageName(), metadata.getBaseExceptionName());
        this.serviceVersion = metadata.getApiVersion();
    }

    /**
     * Returns the runtime protocol selection of a client.
     *
     * @param model the intermediate model
     * @return the selection, or empty if the client is not generated with schema-based serialization
     *     ({@link SchemaCodegen#isApplicable(IntermediateModel)}) or its default protocol has no factory available to
     *     it: none yet, or a staged one without {@code stagedClientProtocols}
     * @throws IllegalArgumentException if the service is generated with schema-based serialization and declares none of
     *     the supported protocols ({@link ProtocolUtils#resolveDefaultClientProtocol})
     */
    public static Optional<ClientProtocolSelection> forModel(IntermediateModel model) {
        if (!SchemaCodegen.isApplicable(model)) {
            return Optional.empty();
        }
        Model smithy = model.smithyModel();
        ServiceShape service = smithy.expectShape(model.serviceId(), ServiceShape.class);
        ShapeId selected = ProtocolUtils.resolveDefaultClientProtocol(ServiceIndex.of(smithy), service);
        ClassName factory = FACTORIES.get(selected);
        if (factory == null && model.getCustomizationConfig().isStagedClientProtocols()) {
            factory = STAGED_FACTORIES.get(selected);
        }
        if (factory == null) {
            return Optional.empty();
        }
        return Optional.of(new ClientProtocolSelection(selected, factory, declaredProtocols(smithy, service),
                                                       model.getMetadata()));
    }

    /**
     * The protocol definition traits the service applies that have a factory class, in
     * {@link ProtocolUtils#CLIENT_PROTOCOL_PRIORITY} order.
     */
    private static List<DeclaredProtocol> declaredProtocols(Model smithy, ServiceShape service) {
        Set<ShapeId> applied = ServiceIndex.of(smithy).getProtocols(service).keySet();
        List<DeclaredProtocol> declared = new ArrayList<>();
        for (ShapeId protocol : ProtocolUtils.CLIENT_PROTOCOL_PRIORITY) {
            ClassName factory = FACTORIES.containsKey(protocol) ? FACTORIES.get(protocol) : STAGED_FACTORIES.get(protocol);
            if (applied.contains(protocol) && factory != null) {
                declared.add(new DeclaredProtocol(protocol, CONSTANT_NAMES.get(protocol), factory));
            }
        }
        return declared;
    }

    /**
     * @return the shape ID of the default protocol's definition trait
     */
    public ShapeId defaultProtocol() {
        return defaultProtocol;
    }

    /**
     * @return the factory class of the default protocol, whose {@code INSTANCE} the base builder sets as
     *     {@code SdkClientOption.CLIENT_PROTOCOL_FACTORY}
     */
    public ClassName factoryClass() {
        return factoryClass;
    }

    /**
     * @return the protocols the service declares that a user can select by constant, in
     *     {@link ProtocolUtils#CLIENT_PROTOCOL_PRIORITY} order; the first is the {@linkplain #defaultProtocol() default}
     */
    public List<DeclaredProtocol> declaredProtocols() {
        return declaredProtocols;
    }

    /**
     * @return the generated enum of the declared protocols, {@code <Svc>Protocol} in the client package
     */
    public ClassName protocolEnumClass() {
        return protocolEnumClass;
    }

    /**
     * @return the expression of the service schema, {@code <Svc>ServiceSchemas.SERVICE}
     */
    public CodeBlock serviceSchema() {
        return CodeBlock.of("$T.$L", serviceSchemasClass, ServiceSchemasGenerator.SERVICE_FIELD);
    }

    /**
     * @return the service's base exception class, such as {@code CloudWatchException}
     */
    public ClassName baseExceptionClass() {
        return baseExceptionClass;
    }

    /**
     * @return the service API version, such as {@code 2010-08-01}
     */
    public String serviceVersion() {
        return serviceVersion;
    }

    /**
     * One constant of a {@code <Svc>Protocol} enum: a protocol the service declares.
     */
    @SdkInternalApi
    public static final class DeclaredProtocol {
        private final ShapeId id;
        private final String constantName;
        private final ClassName factoryClass;

        private DeclaredProtocol(ShapeId id, String constantName, ClassName factoryClass) {
            this.id = id;
            this.constantName = constantName;
            this.factoryClass = factoryClass;
        }

        /**
         * @return the shape ID of the protocol definition trait
         */
        public ShapeId id() {
            return id;
        }

        /**
         * @return the name of the enum constant, such as {@code AWS_JSON_1_0}
         */
        public String constantName() {
            return constantName;
        }

        /**
         * @return the protocol's factory class, whose {@code INSTANCE} the constant references
         */
        public ClassName factoryClass() {
            return factoryClass;
        }

        @Override
        public String toString() {
            return constantName + "(" + id + ", " + factoryClass.reflectionName() + ")";
        }
    }
}
