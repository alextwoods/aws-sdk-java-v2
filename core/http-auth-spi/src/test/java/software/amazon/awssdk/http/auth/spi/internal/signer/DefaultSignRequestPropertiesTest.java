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

package software.amazon.awssdk.http.auth.spi.internal.signer;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.auth.spi.scheme.AuthSchemeOption;
import software.amazon.awssdk.http.auth.spi.signer.AsyncSignRequest;
import software.amazon.awssdk.http.auth.spi.signer.SignRequest;
import software.amazon.awssdk.http.auth.spi.signer.SignerProperty;
import software.amazon.awssdk.identity.spi.Identity;
import software.amazon.awssdk.identity.spi.IdentityProperty;

/**
 * Tests that a sign request given an auth scheme option through {@link DefaultBaseSignRequest#putSignerProperties} shows
 * the same properties as one the option's properties were copied into after the other puts.
 */
class DefaultSignRequestPropertiesTest {

    private static final SignerProperty<String> REGION =
        SignerProperty.create(DefaultSignRequestPropertiesTest.class, "Region");
    private static final SignerProperty<String> NAME =
        SignerProperty.create(DefaultSignRequestPropertiesTest.class, "Name");
    private static final SignerProperty<String> CLOCK =
        SignerProperty.create(DefaultSignRequestPropertiesTest.class, "Clock");
    private static final SignerProperty<String> ABSENT =
        SignerProperty.create(DefaultSignRequestPropertiesTest.class, "Absent");
    private static final Identity IDENTITY = new Identity() {
    };
    private static final SdkHttpRequest REQUEST = SdkHttpRequest.builder()
                                                                .protocol("https")
                                                                .host("example.com")
                                                                .method(SdkHttpMethod.GET)
                                                                .build();

    private static AuthSchemeOption option() {
        return AuthSchemeOption.builder()
                               .schemeId("test")
                               .putSignerProperty(REGION, "us-east-1")
                               .putSignerProperty(NAME, "svc")
                               .build();
    }

    private static SignRequest.Builder<Identity> builder() {
        return SignRequest.builder(IDENTITY).request(REQUEST);
    }

    private static SignRequest<Identity> copied(SignRequest.Builder<Identity> builder, AuthSchemeOption option) {
        option.forEachSignerProperty(builder::putProperty);
        return builder.build();
    }

    private static SignRequest<Identity> readThrough(SignRequest.Builder<Identity> builder, AuthSchemeOption option) {
        DefaultBaseSignRequest.putSignerProperties(builder, option);
        return builder.build();
    }

    @Test
    void property_withOption_readsOptionAndRequestLevelProperties() {
        SignRequest<Identity> request = readThrough(builder().putProperty(CLOCK, "clock"), option());

        assertThat(request.property(REGION)).isEqualTo("us-east-1");
        assertThat(request.property(NAME)).isEqualTo("svc");
        assertThat(request.property(CLOCK)).isEqualTo("clock");
        assertThat(request.hasProperty(REGION)).isTrue();
        assertThat(request.requireProperty(NAME)).isEqualTo("svc");
        assertThat(request.property(ABSENT)).isNull();
    }

    @Test
    void property_whenOptionAndRequestLevelShareAKey_optionWins() {
        SignRequest<Identity> request = readThrough(builder().putProperty(REGION, "request-level"), option());

        assertThat(request.property(REGION)).isEqualTo("us-east-1");
        assertThat(request.property(REGION)).isEqualTo(copied(builder().putProperty(REGION, "request-level"), option())
                                                          .property(REGION));
    }

    @Test
    void property_whenOptionMapsSharedKeyToNull_returnsNullAsTheCopyDid() {
        AuthSchemeOption option = option().toBuilder().putSignerProperty(CLOCK, null).build();

        SignRequest<Identity> request = readThrough(builder().putProperty(CLOCK, "clock"), option);

        assertThat(request.property(CLOCK)).isNull();
        assertThat(copied(builder().putProperty(CLOCK, "clock"), option).property(CLOCK)).isNull();
        assertThat(request.toBuilder().build().property(CLOCK)).isNull();
    }

    @Test
    void toBuilder_withOption_carriesEveryProperty() {
        SignRequest<Identity> request = readThrough(builder().putProperty(CLOCK, "clock"), option());

        SignRequest<Identity> copy = request.toBuilder().build();

        assertThat(copy.property(REGION)).isEqualTo("us-east-1");
        assertThat(copy.property(NAME)).isEqualTo("svc");
        assertThat(copy.property(CLOCK)).isEqualTo("clock");
    }

    @Test
    void toBuilder_thenPutProperty_overridesOptionProperty() {
        SignRequest<Identity> request = readThrough(builder(), option());

        SignRequest<Identity> copy = request.toBuilder().putProperty(REGION, "eu-west-1").build();

        assertThat(copy.property(REGION)).isEqualTo("eu-west-1");
        assertThat(request.property(REGION)).isEqualTo("us-east-1");
    }

    @Test
    void build_whenBuilderReusedAfterBuild_doesNotChangeBuiltRequest() {
        SignRequest.Builder<Identity> builder = builder().putProperty(CLOCK, "first");
        SignRequest<Identity> first = builder.build();

        SignRequest<Identity> second = builder.putProperty(CLOCK, "second").build();

        assertThat(first.property(CLOCK)).isEqualTo("first");
        assertThat(second.property(CLOCK)).isEqualTo("second");
    }

    @Test
    void toString_withOption_includesOptionProperties() {
        SignRequest<Identity> request = readThrough(builder().putProperty(CLOCK, "clock"), option());

        assertThat(request.toString()).contains("us-east-1").contains("svc").contains("clock");
    }

    @Test
    void putSignerProperties_withAsyncRequest_readsOptionProperties() {
        AsyncSignRequest.Builder<Identity> builder = AsyncSignRequest.builder(IDENTITY)
                                                                     .request(REQUEST)
                                                                     .putProperty(CLOCK, "clock");
        DefaultBaseSignRequest.putSignerProperties(builder, option());

        AsyncSignRequest<Identity> request = builder.build();

        assertThat(request.property(REGION)).isEqualTo("us-east-1");
        assertThat(request.property(CLOCK)).isEqualTo("clock");
        assertThat(request.toBuilder().build().property(NAME)).isEqualTo("svc");
        assertThat(request.toString()).contains("svc");
    }

    @Test
    void putSignerProperties_withCustomOption_copiesProperties() {
        AuthSchemeOption custom = new ForwardingAuthSchemeOption(option());

        SignRequest<Identity> request = readThrough(builder().putProperty(REGION, "request-level"), custom);

        assertThat(request.property(REGION)).isEqualTo("us-east-1");
        assertThat(request.property(NAME)).isEqualTo("svc");
    }

    private static final class ForwardingAuthSchemeOption implements AuthSchemeOption {
        private final AuthSchemeOption delegate;

        private ForwardingAuthSchemeOption(AuthSchemeOption delegate) {
            this.delegate = delegate;
        }

        @Override
        public String schemeId() {
            return delegate.schemeId();
        }

        @Override
        public <T> T identityProperty(IdentityProperty<T> property) {
            return delegate.identityProperty(property);
        }

        @Override
        public <T> T signerProperty(SignerProperty<T> property) {
            return delegate.signerProperty(property);
        }

        @Override
        public void forEachIdentityProperty(IdentityPropertyConsumer consumer) {
            delegate.forEachIdentityProperty(consumer);
        }

        @Override
        public void forEachSignerProperty(SignerPropertyConsumer consumer) {
            delegate.forEachSignerProperty(consumer);
        }

        @Override
        public Builder toBuilder() {
            return delegate.toBuilder();
        }
    }
}
