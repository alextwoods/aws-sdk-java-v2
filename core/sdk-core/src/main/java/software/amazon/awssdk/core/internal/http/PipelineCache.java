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

package software.amazon.awssdk.core.internal.http;

import java.util.function.Function;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.internal.util.SingleEntryIdentityCache;

/**
 * Holds the stage graph that {@link AmazonSyncHttpClient} or {@link AmazonAsyncHttpClient} built for the last client
 * configuration it saw, keyed by the configuration's identity.
 *
 * <p>The stages hold nothing but values derived from the {@link HttpClientDependencies} they were built over; every
 * per-call input travels on the {@link RequestExecutionContext}. A generated client passes the same configuration
 * instance on every call unless the request has plugins, so the common case reuses one graph. A request with plugins
 * brings a new configuration and gets a graph built over it (see {@link SingleEntryIdentityCache} for when the cache
 * stops retaining).
 *
 * @param <P> the pipeline type
 */
@SdkInternalApi
@ThreadSafe
final class PipelineCache<P> {
    private final HttpClientDependencies clientDependencies;
    private final Function<HttpClientDependencies, P> factory;
    private final SingleEntryIdentityCache<SdkClientConfiguration, P> cache = new SingleEntryIdentityCache<>();

    PipelineCache(HttpClientDependencies clientDependencies, Function<HttpClientDependencies, P> factory) {
        this.clientDependencies = clientDependencies;
        this.factory = factory;
    }

    /**
     * Returns the pipeline for this configuration: the retained one if it was built for this same instance, otherwise
     * one built now over the client's dependencies with this configuration substituted.
     */
    P forConfiguration(SdkClientConfiguration clientConfiguration) {
        return cache.get(clientConfiguration, this::build);
    }

    /**
     * Returns a pipeline built now over the given dependencies, without retaining it.
     */
    P forDependencies(HttpClientDependencies dependencies) {
        return factory.apply(dependencies);
    }

    private P build(SdkClientConfiguration clientConfiguration) {
        if (clientConfiguration == clientDependencies.clientConfiguration()) {
            return factory.apply(clientDependencies);
        }
        return factory.apply(clientDependencies.toBuilder().clientConfiguration(clientConfiguration).build());
    }
}
