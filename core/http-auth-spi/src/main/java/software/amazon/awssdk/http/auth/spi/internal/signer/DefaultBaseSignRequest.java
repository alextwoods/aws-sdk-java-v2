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

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.auth.spi.internal.scheme.DefaultAuthSchemeOption;
import software.amazon.awssdk.http.auth.spi.scheme.AuthSchemeOption;
import software.amazon.awssdk.http.auth.spi.signer.BaseSignRequest;
import software.amazon.awssdk.http.auth.spi.signer.SignerProperty;
import software.amazon.awssdk.identity.spi.Identity;
import software.amazon.awssdk.utils.Validate;

@SdkInternalApi
public abstract class DefaultBaseSignRequest<PayloadT, IdentityT extends Identity>
    implements BaseSignRequest<PayloadT, IdentityT> {

    protected final SdkHttpRequest request;
    protected final PayloadT payload;
    protected final IdentityT identity;

    /**
     * The properties put on the builder. When {@link #authSchemeOption} is set, this excludes the keys the option holds.
     */
    protected final Map<SignerProperty<?>, Object> properties;

    /**
     * The auth scheme option whose signer properties this request reads through, or null. Its properties take precedence
     * over {@link #properties}.
     */
    private final DefaultAuthSchemeOption authSchemeOption;

    protected DefaultBaseSignRequest(BuilderImpl<?, PayloadT, IdentityT> builder) {
        this.request = Validate.paramNotNull(builder.request, "request");
        this.payload = builder.payload;
        this.identity = Validate.paramNotNull(builder.identity, "identity");
        this.authSchemeOption = builder.authSchemeOption;
        this.properties = Collections.unmodifiableMap(builder.propertiesForBuild());
    }

    /**
     * Gives the builder the signer properties of {@code authSchemeOption}, which take precedence over any property put on
     * the builder, as copying them in after the other puts would.
     * <p>
     * When the builder and the option are the SDK's own implementations, the request reads the option's properties
     * through on lookup instead of copying them. Otherwise, each property is copied with {@code putProperty}.
     */
    public static void putSignerProperties(BaseSignRequest.Builder<?, ?, ?> builder, AuthSchemeOption authSchemeOption) {
        if (builder instanceof BuilderImpl && authSchemeOption instanceof DefaultAuthSchemeOption) {
            ((BuilderImpl<?, ?, ?>) builder).authSchemeOption = (DefaultAuthSchemeOption) authSchemeOption;
        } else {
            authSchemeOption.forEachSignerProperty(builder::putProperty);
        }
    }

    @Override
    public SdkHttpRequest request() {
        return request;
    }

    @Override
    public Optional<PayloadT> payload() {
        return Optional.ofNullable(payload);
    }

    @Override
    public IdentityT identity() {
        return identity;
    }

    @Override
    public <T> T property(SignerProperty<T> property) {
        if (authSchemeOption != null) {
            T value = authSchemeOption.signerProperty(property);
            if (value != null) {
                return value;
            }
        }
        return (T) properties.get(property);
    }

    /**
     * Returns every property visible through {@link #property}, including the ones read through the auth scheme option.
     */
    protected Map<SignerProperty<?>, Object> allProperties() {
        if (authSchemeOption == null) {
            return properties;
        }
        Map<SignerProperty<?>, Object> merged = new HashMap<>(properties);
        authSchemeOption.forEachSignerProperty(new AuthSchemeOption.SignerPropertyConsumer() {
            @Override
            public <T> void accept(SignerProperty<T> key, T value) {
                merged.put(key, value);
            }
        });
        return Collections.unmodifiableMap(merged);
    }

    @SdkInternalApi
    protected abstract static class BuilderImpl<B extends Builder<B, PayloadT, IdentityT>, PayloadT,
        IdentityT extends Identity> implements Builder<B, PayloadT, IdentityT> {
        private Map<SignerProperty<?>, Object> properties = new HashMap<>();
        private boolean propertiesShared;
        private DefaultAuthSchemeOption authSchemeOption;
        private SdkHttpRequest request;
        private PayloadT payload;
        private IdentityT identity;

        protected BuilderImpl() {
        }

        protected BuilderImpl(IdentityT identity) {
            this.identity = identity;
        }

        @Override
        public B request(SdkHttpRequest request) {
            this.request = request;
            return thisBuilder();
        }

        @Override
        public B payload(PayloadT payload) {
            this.payload = payload;
            return thisBuilder();
        }

        @Override
        public B identity(IdentityT identity) {
            this.identity = identity;
            return thisBuilder();
        }

        @Override
        public <T> B putProperty(SignerProperty<T> key, T value) {
            ownedProperties().put(key, value);
            return thisBuilder();
        }

        protected B properties(Map<SignerProperty<?>, Object> properties) {
            this.properties = new HashMap<>(properties);
            this.propertiesShared = false;
            this.authSchemeOption = null;
            return thisBuilder();
        }

        /**
         * Returns the properties map for a request being built. The request takes the builder's map without copying it,
         * and the builder copies it before any later change. A key that the auth scheme option maps to null is left out,
         * because the option's value shadows it.
         */
        private Map<SignerProperty<?>, Object> propertiesForBuild() {
            if (authSchemeOption != null) {
                for (SignerProperty<?> key : properties.keySet()) {
                    if (authSchemeOption.signerProperty(key) == null && authSchemeOption.containsSignerProperty(key)) {
                        Map<SignerProperty<?>, Object> unshadowed = new HashMap<>(properties);
                        unshadowed.keySet().removeIf(authSchemeOption::containsSignerProperty);
                        return unshadowed;
                    }
                }
            }
            propertiesShared = true;
            return properties;
        }

        private Map<SignerProperty<?>, Object> ownedProperties() {
            if (propertiesShared) {
                properties = new HashMap<>(properties);
                propertiesShared = false;
            }
            return properties;
        }

        private B thisBuilder() {
            return (B) this;
        }
    }
}
