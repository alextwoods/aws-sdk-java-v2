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

package software.amazon.awssdk.schema;

import software.amazon.awssdk.annotations.SdkProtectedApi;

/**
 * Supplies the generated class of a shape on first request, so a schema can name its class without loading it.
 *
 * <p>{@link Schema#shapeClass()} calls the supplier until it returns a non-null class, then caches that class. A null
 * result is not cached, and an exception propagates without caching anything. Every call must return the same class.
 *
 * <p>A {@link SchemaBuilder#builderSupplier builder supplier} that also implements this interface becomes the class
 * source of the built schema when no class is set with {@link SchemaBuilder#shapeClass(Class)}.
 */
@SdkProtectedApi
public interface ShapeClassSupplier {
    /**
     * Returns the generated class of the shape.
     *
     * @return the generated class, or null if there is none
     */
    Class<?> shapeClass();
}
