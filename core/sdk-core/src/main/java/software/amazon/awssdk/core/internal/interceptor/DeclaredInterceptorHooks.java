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

package software.amazon.awssdk.core.internal.interceptor;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.utils.Logger;

/**
 * Works out which {@link ExecutionInterceptor} hook methods an interceptor class declares, so that
 * {@link software.amazon.awssdk.core.interceptor.ExecutionInterceptorChain} can skip the interceptors that only inherit the
 * no-op defaults of a hook.
 * <p>
 * The detection is conservative. A method with a hook's name and two parameters, declared anywhere in the class hierarchy
 * other than on {@link ExecutionInterceptor} itself (the class, a superclass, or another interface), counts as declaring
 * that hook, even if it is an unrelated overload. A class whose hierarchy cannot be inspected counts as declaring every
 * hook. The result is computed once per class.
 */
@SdkInternalApi
public final class DeclaredInterceptorHooks {
    private static final Logger LOG = Logger.loggerFor(DeclaredInterceptorHooks.class);

    private static final Map<String, Hook> HOOKS_BY_METHOD_NAME = hooksByMethodName();

    private static final Set<Hook> ALL_HOOKS = Collections.unmodifiableSet(EnumSet.allOf(Hook.class));

    private static final ClassValue<Set<Hook>> DECLARED_HOOKS = new ClassValue<Set<Hook>>() {
        @Override
        protected Set<Hook> computeValue(Class<?> type) {
            return declaredHooks(type);
        }
    };

    private DeclaredInterceptorHooks() {
    }

    /**
     * Returns the hooks that the class of the provided interceptor declares. Returns every hook if its class hierarchy
     * could not be inspected, or if the interceptor is null (so that the chain fails on the call, as it always has).
     */
    public static Set<Hook> of(ExecutionInterceptor interceptor) {
        if (interceptor == null) {
            return ALL_HOOKS;
        }
        return DECLARED_HOOKS.get(interceptor.getClass());
    }

    private static Set<Hook> declaredHooks(Class<?> type) {
        try {
            Set<Hook> hooks = EnumSet.noneOf(Hook.class);
            collectDeclaredHooks(type, hooks, new HashSet<>());
            return Collections.unmodifiableSet(hooks);
        } catch (RuntimeException | LinkageError e) {
            LOG.debug(() -> "Could not inspect the methods of interceptor class " + type.getName()
                            + ". It will be invoked for every hook.", e);
            return ALL_HOOKS;
        }
    }

    private static void collectDeclaredHooks(Class<?> type, Set<Hook> hooks, Set<Class<?>> visited) {
        if (type == null || type == Object.class || type == ExecutionInterceptor.class || !visited.add(type)) {
            return;
        }
        for (Method method : type.getDeclaredMethods()) {
            if (method.getParameterCount() == 2 && !method.isSynthetic() && !method.isBridge()) {
                Hook hook = HOOKS_BY_METHOD_NAME.get(method.getName());
                if (hook != null) {
                    hooks.add(hook);
                }
            }
        }
        collectDeclaredHooks(type.getSuperclass(), hooks, visited);
        for (Class<?> implemented : type.getInterfaces()) {
            collectDeclaredHooks(implemented, hooks, visited);
        }
    }

    private static Map<String, Hook> hooksByMethodName() {
        Map<String, Hook> result = new HashMap<>();
        for (Hook hook : Hook.values()) {
            result.put(hook.methodName, hook);
        }
        return Collections.unmodifiableMap(result);
    }

    /**
     * The hook methods of {@link ExecutionInterceptor}.
     */
    public enum Hook {
        BEFORE_EXECUTION("beforeExecution"),
        MODIFY_REQUEST("modifyRequest"),
        BEFORE_MARSHALLING("beforeMarshalling"),
        AFTER_MARSHALLING("afterMarshalling"),
        MODIFY_HTTP_REQUEST("modifyHttpRequest"),
        MODIFY_HTTP_CONTENT("modifyHttpContent"),
        MODIFY_ASYNC_HTTP_CONTENT("modifyAsyncHttpContent"),
        BEFORE_TRANSMISSION("beforeTransmission"),
        AFTER_TRANSMISSION("afterTransmission"),
        MODIFY_HTTP_RESPONSE("modifyHttpResponse"),
        MODIFY_HTTP_RESPONSE_CONTENT("modifyHttpResponseContent"),
        MODIFY_ASYNC_HTTP_RESPONSE_CONTENT("modifyAsyncHttpResponseContent"),
        BEFORE_UNMARSHALLING("beforeUnmarshalling"),
        AFTER_UNMARSHALLING("afterUnmarshalling"),
        MODIFY_RESPONSE("modifyResponse"),
        AFTER_EXECUTION("afterExecution"),
        MODIFY_EXCEPTION("modifyException"),
        ON_EXECUTION_FAILURE("onExecutionFailure");

        private final String methodName;

        Hook(String methodName) {
            this.methodName = methodName;
        }
    }
}
