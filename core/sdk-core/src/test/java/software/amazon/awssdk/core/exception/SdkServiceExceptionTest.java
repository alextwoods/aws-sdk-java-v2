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

package software.amazon.awssdk.core.exception;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * {@link SdkServiceException#sdkFields()} and its builder's derive fields from the schema of generated modeled
 * exceptions only; every other exception keeps an empty list.
 */
class SdkServiceExceptionTest {
    @Test
    void sdkFields_ofAnExceptionThatIsNotASchemaStruct_isEmpty() {
        PlainServiceException.PlainBuilder builder = new PlainServiceException.PlainBuilder();
        builder.message("m").statusCode(400);
        assertThat(builder.sdkFields()).isEmpty();
        assertThat(builder.build().sdkFields()).isEmpty();
    }

    @Test
    void sdkFields_ofTheBaseExceptionAndItsBuilder_isEmpty() {
        SdkServiceException.Builder builder = SdkServiceException.builder().message("m").statusCode(500);
        assertThat(builder.sdkFields()).isEmpty();
        assertThat(builder.build().sdkFields()).isEmpty();
        assertThat(builder.build().toBuilder().sdkFields()).isEmpty();
    }

    /**
     * A hand-written service exception, as a library or test might write one: neither the exception nor its builder
     * has a schema.
     */
    private static final class PlainServiceException extends SdkServiceException {
        private static final long serialVersionUID = 1L;

        private PlainServiceException(PlainBuilder builder) {
            super(builder);
        }

        private static final class PlainBuilder extends SdkServiceException.BuilderImpl {
            @Override
            public PlainServiceException build() {
                return new PlainServiceException(this);
            }
        }
    }
}
