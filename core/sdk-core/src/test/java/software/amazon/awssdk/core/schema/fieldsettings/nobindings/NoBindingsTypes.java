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

package software.amazon.awssdk.core.schema.fieldsettings.nobindings;

import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.core.exception.SdkServiceException;

/**
 * Request, response and exception classes of a package without HTTP bindings. {@code SdkFieldsFromSchema.settingsFor}
 * only looks at a class's package and supertypes, so abstract classes are enough.
 */
public final class NoBindingsTypes {
    private NoBindingsTypes() {
    }

    public abstract static class Request extends SdkRequest {
    }

    public abstract static class Response extends SdkResponse {
        protected Response(Builder builder) {
            super(builder);
        }
    }

    public abstract static class ServiceError extends SdkServiceException {
        private static final long serialVersionUID = 1L;

        protected ServiceError(Builder builder) {
            super(builder);
        }
    }
}
