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

package software.amazon.awssdk.awscore.client.builder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.ClientType;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.client.protocol.ClientProtocol;
import software.amazon.awssdk.core.client.protocol.ClientProtocolFactory;
import software.amazon.awssdk.core.client.protocol.HttpMessageExchange;
import software.amazon.awssdk.core.client.protocol.MessageExchange;
import software.amazon.awssdk.core.client.protocol.ProtocolSettings;
import software.amazon.awssdk.schema.Schema;
import software.amazon.awssdk.schema.ShapeId;
import software.amazon.awssdk.schema.traits.AwsJson1_0Trait;
import software.amazon.awssdk.schema.traits.AwsQueryTrait;
import software.amazon.awssdk.schema.traits.Rpcv2CborTrait;

/**
 * Runtime protocol selection support for generated builders.
 */
class ClientProtocolSupportTest {
    private static final ShapeId SERVICE_ID = ShapeId.fromParts("demo", "DemoService");
    private static final Rpcv2CborTrait CBOR_TRAIT = new Rpcv2CborTrait();
    private static final Schema SERVICE = Schema.createService(SERVICE_ID, new AwsJson1_0Trait(), CBOR_TRAIT);

    private static final MessageExchange<String, String> STRING_EXCHANGE = new MessageExchange<String, String>() {
        @Override
        public String toString() {
            return "StringExchange(request=java.lang.String, response=java.lang.String)";
        }
    };

    @Test
    void createProtocol_passesTheServiceSchemaTraitWithTheFactoryId() {
        RecordingFactory factory = new RecordingFactory();
        ProtocolSettings settings = ProtocolSettings.builder().serviceSchema(SERVICE).build();

        ClientProtocol<?, ?> protocol = ClientProtocolSupport.createProtocol(factory, settings);

        assertThat(protocol).isSameAs(factory.created);
        assertThat(factory.trait.get()).isSameAs(CBOR_TRAIT);
        assertThat(factory.settings.get()).isSameAs(settings);
    }

    @Test
    void createProtocol_passesNullWhenTheServiceDoesNotDeclareTheProtocol() {
        RecordingFactory factory = new RecordingFactory();

        ClientProtocolSupport.createProtocol(factory, ProtocolSettings.builder()
                                                                      .serviceSchema(Schema.createService(SERVICE_ID))
                                                                      .build());
        assertThat(factory.trait.get()).isNull();

        ClientProtocolSupport.createProtocol(factory, ProtocolSettings.builder().service(SERVICE_ID).build());
        assertThat(factory.trait.get()).isNull();
    }

    @Test
    void createProtocol_rejectsAFactoryThatReturnsNull() {
        RecordingFactory factory = new RecordingFactory(null);

        assertThatThrownBy(() -> ClientProtocolSupport.createProtocol(factory, ProtocolSettings.builder()
                                                                                                .serviceSchema(SERVICE)
                                                                                                .build()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("null protocol")
            .hasMessageContaining("demo#DemoService");
    }

    @Test
    void createDeclaredProtocol_withADeclaredProtocol_createsItLikeCreateProtocol() {
        RecordingFactory factory = new RecordingFactory();
        ProtocolSettings settings = ProtocolSettings.builder().serviceSchema(SERVICE).build();

        ClientProtocol<?, ?> protocol = ClientProtocolSupport.createDeclaredProtocol(
            factory, Arrays.asList(AwsJson1_0Trait.ID, Rpcv2CborTrait.ID), settings);

        assertThat(protocol).isSameAs(factory.created);
        assertThat(factory.trait.get()).isSameAs(CBOR_TRAIT);
        assertThat(factory.settings.get()).isSameAs(settings);
    }

    @Test
    void createDeclaredProtocol_withAnUndeclaredProtocol_namesTheProtocolTheServiceAndTheDeclaredProtocols() {
        RecordingFactory factory = new RecordingFactory();
        ProtocolSettings settings = ProtocolSettings.builder().serviceSchema(SERVICE).build();

        assertThatThrownBy(() -> ClientProtocolSupport.createDeclaredProtocol(
            factory, Arrays.asList(AwsJson1_0Trait.ID, AwsQueryTrait.ID), settings))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("Protocol smithy.protocols#rpcv2Cbor is not declared by service demo#DemoService. "
                        + "The service declares [aws.protocols#awsJson1_0, aws.protocols#awsQuery].");
        assertThat(factory.settings.get()).as("the factory is not called").isNull();
    }

    @Test
    void createDeclaredProtocol_rejectsNullArguments() {
        RecordingFactory factory = new RecordingFactory();
        List<ShapeId> declared = Collections.singletonList(Rpcv2CborTrait.ID);
        ProtocolSettings settings = ProtocolSettings.builder().serviceSchema(SERVICE).build();

        assertThatThrownBy(() -> ClientProtocolSupport.createDeclaredProtocol(null, declared, settings))
            .isInstanceOf(NullPointerException.class).hasMessageContaining("factory");
        assertThatThrownBy(() -> ClientProtocolSupport.createDeclaredProtocol(factory, null, settings))
            .isInstanceOf(NullPointerException.class).hasMessageContaining("declaredProtocols");
        assertThatThrownBy(() -> ClientProtocolSupport.createDeclaredProtocol(factory, declared, null))
            .isInstanceOf(NullPointerException.class).hasMessageContaining("settings");
    }

    @Test
    void validateSingleProtocolSelection_withBoth_namesBothSettings() {
        assertThatThrownBy(() -> ClientProtocolSupport.validateSingleProtocolSelection(
            DemoProtocol.AWS_JSON_1_0, protocol(HttpMessageExchange.INSTANCE)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("The client builder sets both serviceProtocol(DemoProtocol.AWS_JSON_1_0) and "
                        + "protocol(TestProtocol). Set only one of them.");
        assertThatThrownBy(() -> ClientProtocolSupport.validateSingleProtocolSelection(
            "custom", protocol(HttpMessageExchange.INSTANCE)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageStartingWith("The client builder sets both serviceProtocol(custom) and protocol(TestProtocol).");
    }

    @Test
    void validateSingleProtocolSelection_withOneOrNone_passes() {
        assertThatCode(() -> ClientProtocolSupport.validateSingleProtocolSelection(DemoProtocol.AWS_JSON_1_0, null))
            .doesNotThrowAnyException();
        assertThatCode(() -> ClientProtocolSupport.validateSingleProtocolSelection(
            null, protocol(HttpMessageExchange.INSTANCE)))
            .doesNotThrowAnyException();
        assertThatCode(() -> ClientProtocolSupport.validateSingleProtocolSelection(null, null))
            .doesNotThrowAnyException();
    }

    @Test
    void validateMessageExchange_withoutAProtocol_doesNothing() {
        assertThatCode(() -> ClientProtocolSupport.validateMessageExchange(config(ClientType.SYNC, null)))
            .doesNotThrowAnyException();
    }

    @Test
    void validateMessageExchange_httpProtocol_passes() {
        ClientProtocol<?, ?> protocol = protocol(HttpMessageExchange.INSTANCE);

        assertThatCode(() -> ClientProtocolSupport.validateMessageExchange(config(ClientType.SYNC, protocol)))
            .doesNotThrowAnyException();
        assertThatCode(() -> ClientProtocolSupport.validateMessageExchange(config(ClientType.ASYNC, protocol)))
            .doesNotThrowAnyException();
    }

    @Test
    void validateMessageExchange_protocolOfAnotherExchange_namesTheProtocolItsExchangeAndTheHttpExchange() {
        ClientProtocol<?, ?> protocol = protocol(STRING_EXCHANGE);

        for (ClientType type : new ClientType[] {ClientType.SYNC, ClientType.ASYNC}) {
            assertThatThrownBy(() -> ClientProtocolSupport.validateMessageExchange(config(type, protocol)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("The client protocol must exchange SDK HTTP requests and responses. Protocol TestProtocol "
                            + "exchanges StringExchange(request=java.lang.String, response=java.lang.String); the "
                            + "request pipeline exchanges " + HttpMessageExchange.INSTANCE + ".")
                .hasMessageContaining("request=software.amazon.awssdk.http.SdkHttpFullRequest")
                .hasMessageContaining("response=software.amazon.awssdk.http.SdkHttpFullResponse");
        }
    }

    @Test
    void validateMessageExchange_protocolWithANullExchange_fails() {
        assertThatThrownBy(() -> ClientProtocolSupport.validateMessageExchange(config(ClientType.SYNC, protocol(null))))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Protocol TestProtocol exchanges null");
    }

    private static SdkClientConfiguration config(ClientType type, ClientProtocol<?, ?> protocol) {
        return SdkClientConfiguration.builder()
                                     .option(SdkClientOption.CLIENT_TYPE, type)
                                     .option(SdkClientOption.CLIENT_PROTOCOL, protocol)
                                     .build();
    }

    /**
     * A protocol that only reports its message exchange; any other call fails.
     */
    private static ClientProtocol<?, ?> protocol(MessageExchange<?, ?> exchange) {
        return (ClientProtocol<?, ?>) Proxy.newProxyInstance(
            ClientProtocolSupportTest.class.getClassLoader(), new Class<?>[] {ClientProtocol.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "messageExchange":
                        return exchange;
                    case "toString":
                        return "TestProtocol";
                    default:
                        throw new UnsupportedOperationException(method.getName());
                }
            });
    }

    /**
     * Stands in for a generated {@code <Svc>Protocol} enum.
     */
    private enum DemoProtocol {
        AWS_JSON_1_0
    }

    private static final class RecordingFactory implements ClientProtocolFactory<Rpcv2CborTrait> {
        private final ClientProtocol<?, ?> created;
        private final AtomicReference<Rpcv2CborTrait> trait = new AtomicReference<>();
        private final AtomicReference<ProtocolSettings> settings = new AtomicReference<>();

        private RecordingFactory() {
            this(protocol(HttpMessageExchange.INSTANCE));
        }

        private RecordingFactory(ClientProtocol<?, ?> created) {
            this.created = created;
        }

        @Override
        public ShapeId id() {
            return Rpcv2CborTrait.ID;
        }

        @Override
        public ClientProtocol<?, ?> createProtocol(ProtocolSettings settings, Rpcv2CborTrait protocolTrait) {
            this.settings.set(settings);
            this.trait.set(protocolTrait);
            return created;
        }
    }
}
