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

package software.amazon.awssdk.core.internal;

import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.core.client.config.ClientOption;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptorChain;

/**
 * Client options that the request pipeline computes once per client configuration and reads on every call. They are not
 * part of any public or protected configuration surface.
 */
@SdkInternalApi
public final class SdkInternalClientOption<T> extends ClientOption<T> {
    /**
     * The {@link ExecutionInterceptorChain} over the client's {@link SdkClientOption#EXECUTION_INTERCEPTORS}.
     * <p>
     * A chain is immutable and safe to share between calls. The client builder registers this as a lazy option derived
     * from {@code EXECUTION_INTERCEPTORS}, so a configuration whose interceptor list changes (for example from a
     * request-level plugin) gets a matching chain.
     */
    public static final SdkInternalClientOption<ExecutionInterceptorChain> EXECUTION_INTERCEPTOR_CHAIN =
        new SdkInternalClientOption<>(ExecutionInterceptorChain.class);

    private SdkInternalClientOption(Class<T> valueClass) {
        super(valueClass);
    }

    /**
     * Returns the interceptor chain for the provided configuration: the one the client builder derived, or a new chain
     * over {@link SdkClientOption#EXECUTION_INTERCEPTORS} when the configuration was not built by a client builder.
     */
    public static ExecutionInterceptorChain interceptorChain(SdkClientConfiguration configuration) {
        ExecutionInterceptorChain chain = configuration.option(EXECUTION_INTERCEPTOR_CHAIN);
        if (chain != null) {
            return chain;
        }
        return new ExecutionInterceptorChain(configuration.option(SdkClientOption.EXECUTION_INTERCEPTORS));
    }
}
