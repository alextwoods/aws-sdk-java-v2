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

/**
 * A model package whose protocol has no HTTP bindings (an RPC protocol), for {@code SdkFieldsFromSchemaTest}.
 */
@SdkFieldsSettings(wireNames = WireNaming.XML)
package software.amazon.awssdk.core.schema.fieldsettings.nobindings;

import software.amazon.awssdk.core.schema.SdkFieldsFromSchema.WireNaming;
import software.amazon.awssdk.core.schema.SdkFieldsSettings;
