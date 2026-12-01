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

package software.amazon.awssdk.core.interceptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static software.amazon.awssdk.core.interceptor.SdkExecutionAttribute.RESOLVED_CHECKSUM_SPECS;

import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.checksums.DefaultChecksumAlgorithm;
import software.amazon.awssdk.core.SelectedAuthScheme;
import software.amazon.awssdk.core.checksums.ChecksumSpecs;
import software.amazon.awssdk.http.auth.aws.signer.AwsV4FamilyHttpSigner;
import software.amazon.awssdk.http.auth.spi.scheme.AuthSchemeOption;
import software.amazon.awssdk.http.auth.spi.signer.HttpSigner;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;

class SdkExecutionAttributeTest {

    private static SelectedAuthScheme<AwsCredentialsIdentity> authScheme(AuthSchemeOption option) {
        return new SelectedAuthScheme<>(CompletableFuture.completedFuture(AwsCredentialsIdentity.create("akid", "skid")),
                                        mock(HttpSigner.class),
                                        option);
    }

    private static ExecutionAttributes attributesWith(SelectedAuthScheme<?> authScheme) {
        ExecutionAttributes attributes = new ExecutionAttributes();
        attributes.putAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME, authScheme);
        return attributes;
    }

    @Test
    void putResolvedChecksumSpecs_whenNoAlgorithmOverNoAlgorithm_keepsTheAuthScheme() {
        SelectedAuthScheme<?> authScheme = authScheme(AuthSchemeOption.builder().schemeId("test").build());
        ExecutionAttributes attributes = attributesWith(authScheme);

        attributes.putAttribute(RESOLVED_CHECKSUM_SPECS, ChecksumSpecs.builder().isRequestChecksumRequired(true).build());

        assertThat(attributes.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME)).isSameAs(authScheme);
        assertThat(attributes.getAttribute(RESOLVED_CHECKSUM_SPECS).algorithmV2()).isNull();
        assertThat(attributes.getAttribute(RESOLVED_CHECKSUM_SPECS).isRequestChecksumRequired()).isTrue();
    }

    @Test
    void putResolvedChecksumSpecs_whenNullSpecsOverNoAlgorithm_keepsTheAuthScheme() {
        SelectedAuthScheme<?> authScheme = authScheme(AuthSchemeOption.builder().schemeId("test").build());
        ExecutionAttributes attributes = attributesWith(authScheme);

        attributes.putAttribute(RESOLVED_CHECKSUM_SPECS, null);

        assertThat(attributes.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME)).isSameAs(authScheme);
    }

    @Test
    void putResolvedChecksumSpecs_whenNoAlgorithmOverAnAlgorithm_clearsTheAlgorithm() {
        AuthSchemeOption option = AuthSchemeOption.builder()
                                                  .schemeId("test")
                                                  .putSignerProperty(AwsV4FamilyHttpSigner.CHECKSUM_ALGORITHM,
                                                                     DefaultChecksumAlgorithm.CRC32)
                                                  .build();
        ExecutionAttributes attributes = attributesWith(authScheme(option));

        attributes.putAttribute(RESOLVED_CHECKSUM_SPECS, ChecksumSpecs.builder().build());

        SelectedAuthScheme<?> updated = attributes.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME);
        assertThat(updated.authSchemeOption().signerProperty(AwsV4FamilyHttpSigner.CHECKSUM_ALGORITHM)).isNull();
        assertThat(updated.authSchemeOption().schemeId()).isEqualTo("test");
    }

    @Test
    void putResolvedChecksumSpecs_whenAlgorithm_setsTheAlgorithm() {
        SelectedAuthScheme<?> authScheme = authScheme(AuthSchemeOption.builder().schemeId("test").build());
        ExecutionAttributes attributes = attributesWith(authScheme);

        attributes.putAttribute(RESOLVED_CHECKSUM_SPECS,
                                ChecksumSpecs.builder().algorithmV2(DefaultChecksumAlgorithm.SHA256).build());

        SelectedAuthScheme<?> updated = attributes.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME);
        assertThat(updated).isNotSameAs(authScheme);
        assertThat(updated.authSchemeOption().signerProperty(AwsV4FamilyHttpSigner.CHECKSUM_ALGORITHM))
            .isEqualTo(DefaultChecksumAlgorithm.SHA256);
    }
}
