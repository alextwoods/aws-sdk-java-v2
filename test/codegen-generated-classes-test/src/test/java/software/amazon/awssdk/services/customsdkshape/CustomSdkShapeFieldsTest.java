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

package software.amazon.awssdk.services.customsdkshape;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.services.protocolrestxml.model.AllTypesRequest;
import software.amazon.awssdk.services.protocolrestxml.model.SdkPartType;

/**
 * A member that targets a shape of the {@code customSdkShapes} customization is not an {@code SdkField}, as on the SDK
 * before the Smithy route, and its accessors keep working.
 */
class CustomSdkShapeFieldsTest {
    @Test
    void customSdkShapeMember_isNotAnSdkField() {
        assertThat(AllTypesRequest.builder().sdkFields()).extracting(SdkField::memberName).doesNotContain("SdkPartType");
        assertThat(AllTypesRequest.builder().build().sdkFields()).extracting(SdkField::memberName)
                                                                 .doesNotContain("SdkPartType");
        assertThat(AllTypesRequest.builder().build().sdkFieldNameToField()).doesNotContainKey("SdkPartType");
    }

    @Test
    void customSdkShapeMember_accessorsRoundTrip() {
        AllTypesRequest request = AllTypesRequest.builder().sdkPartType("LAST").build();
        assertThat(request.sdkPartType()).isEqualTo(SdkPartType.LAST);
        assertThat(request.sdkPartTypeAsString()).isEqualTo("LAST");
        assertThat(request.toBuilder().build().sdkPartType()).isEqualTo(SdkPartType.LAST);
    }
}
