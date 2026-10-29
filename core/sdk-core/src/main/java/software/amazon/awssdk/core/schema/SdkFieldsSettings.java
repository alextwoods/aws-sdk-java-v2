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

package software.amazon.awssdk.core.schema;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import software.amazon.awssdk.annotations.SdkProtectedApi;

/**
 * The {@link SdkFieldsFromSchema} settings of the generated model classes in a package, on the package's
 * {@code package-info}. The inherited {@code SdkPojo.sdkFields()} of a generated class reads them through
 * {@link SdkFieldsFromSchema#settingsFor(Class)}, so the classes do not override {@code sdkFields()} themselves.
 */
@SdkProtectedApi
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PACKAGE)
public @interface SdkFieldsSettings {
    /**
     * @return the member name trait that names a member on the wire
     */
    SdkFieldsFromSchema.WireNaming wireNames();

    /**
     * @return whether the protocol binds operation input and output members to HTTP locations: requests then use
     *     {@link SdkFieldsFromSchema.HttpBindingMode#REQUEST}, and responses and errors
     *     {@link SdkFieldsFromSchema.HttpBindingMode#RESPONSE}
     */
    boolean httpBindings() default false;

    /**
     * @return whether required members get a {@code RequiredTrait} ({@link SdkFieldsFromSchema.Builder#requiredTraits})
     */
    boolean requiredTraits() default false;
}
