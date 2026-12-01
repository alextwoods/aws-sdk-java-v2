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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.core.internal.interceptor.DeclaredInterceptorHooks.Hook;
import software.amazon.awssdk.core.sync.RequestBody;
import utils.BeforeExecutionOnlyInterceptor;

class DeclaredInterceptorHooksTest {
    @Test
    void of_interceptorDeclaringNoHooks_returnsNoHooks() {
        assertThat(DeclaredInterceptorHooks.of(new ExecutionInterceptor() {
        })).isEmpty();
    }

    @Test
    void of_interceptorDeclaringSomeHooks_returnsOnlyThoseHooks() {
        assertThat(DeclaredInterceptorHooks.of(new BeforeTransmissionAndModifyHttpContent()))
            .containsExactlyInAnyOrder(Hook.BEFORE_TRANSMISSION, Hook.MODIFY_HTTP_CONTENT);
    }

    @Test
    void of_hookDeclaredOnSuperclass_includesThatHook() {
        assertThat(DeclaredInterceptorHooks.of(new SubclassDeclaringNothing()))
            .containsExactlyInAnyOrder(Hook.BEFORE_TRANSMISSION, Hook.MODIFY_HTTP_CONTENT);
    }

    @Test
    void of_hookDeclaredAsInterfaceDefault_includesThatHook() {
        assertThat(DeclaredInterceptorHooks.of(new ViaInterfaceDefault())).containsExactly(Hook.AFTER_EXECUTION);
    }

    @Test
    void of_interfaceDefaultWithExecutionInterceptorAlsoImplemented_includesThatHook() {
        assertThat(DeclaredInterceptorHooks.of(new ViaInterfaceDefaultAndBase())).containsExactly(Hook.AFTER_EXECUTION);
    }

    @Test
    void of_methodWithHookNameButOtherParameterCount_isNotAHook() {
        assertThat(DeclaredInterceptorHooks.of(new OverloadWithOneParameter())).isEmpty();
    }

    @Test
    void of_jdkProxy_returnsEveryHook() {
        ExecutionInterceptor proxy = (ExecutionInterceptor) Proxy.newProxyInstance(getClass().getClassLoader(),
                                                                                    new Class<?>[] {ExecutionInterceptor.class},
                                                                                    (p, method, args) -> null);

        assertThat(DeclaredInterceptorHooks.of(proxy)).isEqualTo(EnumSet.allOf(Hook.class));
    }

    @Test
    void of_mockitoMock_returnsEveryHook() {
        assertThat(DeclaredInterceptorHooks.of(mock(ExecutionInterceptor.class))).isEqualTo(EnumSet.allOf(Hook.class));
    }

    @Test
    void of_nonSdkInterceptorDeclaringOneHook_returnsEveryHook() {
        assertThat(DeclaredInterceptorHooks.of(new BeforeExecutionOnlyInterceptor())).isEqualTo(EnumSet.allOf(Hook.class));
    }

    @Test
    void of_nullInterceptor_returnsEveryHook() {
        assertThat(DeclaredInterceptorHooks.of(null)).isEqualTo(EnumSet.allOf(Hook.class));
    }

    @Test
    void of_sameClassTwice_returnsSameResult() {
        assertThat(DeclaredInterceptorHooks.of(new BeforeTransmissionAndModifyHttpContent()))
            .isSameAs(DeclaredInterceptorHooks.of(new BeforeTransmissionAndModifyHttpContent()));
    }

    @Test
    void hook_everyExecutionInterceptorMethod_hasAHook() {
        long hookMethods = Arrays.stream(ExecutionInterceptor.class.getDeclaredMethods())
                                 .filter(m -> m.getParameterCount() == 2 && !m.isSynthetic())
                                 .count();

        assertThat(Hook.values()).hasSize((int) hookMethods);
        assertThat(DeclaredInterceptorHooks.of(new DeclaresEveryHook())).isEqualTo(EnumSet.allOf(Hook.class));
    }

    private static class BeforeTransmissionAndModifyHttpContent implements ExecutionInterceptor {
        @Override
        public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes executionAttributes) {
        }

        @Override
        public Optional<RequestBody> modifyHttpContent(Context.ModifyHttpRequest context,
                                                       ExecutionAttributes executionAttributes) {
            return context.requestBody();
        }
    }

    private static final class SubclassDeclaringNothing extends BeforeTransmissionAndModifyHttpContent {
    }

    private interface AfterExecutionDefault extends ExecutionInterceptor {
        @Override
        default void afterExecution(Context.AfterExecution context, ExecutionAttributes executionAttributes) {
        }
    }

    private static final class ViaInterfaceDefault implements AfterExecutionDefault {
    }

    private static final class ViaInterfaceDefaultAndBase implements ExecutionInterceptor, AfterExecutionDefault {
    }

    private static final class OverloadWithOneParameter implements ExecutionInterceptor {
        @SuppressWarnings("unused")
        public void beforeExecution(Context.BeforeExecution context) {
        }
    }

    private static final class DeclaresEveryHook implements ExecutionInterceptor {
        @Override
        public void beforeExecution(Context.BeforeExecution context, ExecutionAttributes executionAttributes) {
        }

        @Override
        public software.amazon.awssdk.core.SdkRequest modifyRequest(Context.ModifyRequest context,
                                                                     ExecutionAttributes executionAttributes) {
            return context.request();
        }

        @Override
        public void beforeMarshalling(Context.BeforeMarshalling context, ExecutionAttributes executionAttributes) {
        }

        @Override
        public void afterMarshalling(Context.AfterMarshalling context, ExecutionAttributes executionAttributes) {
        }

        @Override
        public software.amazon.awssdk.http.SdkHttpRequest modifyHttpRequest(Context.ModifyHttpRequest context,
                                                                             ExecutionAttributes executionAttributes) {
            return context.httpRequest();
        }

        @Override
        public Optional<RequestBody> modifyHttpContent(Context.ModifyHttpRequest context,
                                                       ExecutionAttributes executionAttributes) {
            return context.requestBody();
        }

        @Override
        public Optional<software.amazon.awssdk.core.async.AsyncRequestBody> modifyAsyncHttpContent(
            Context.ModifyHttpRequest context, ExecutionAttributes executionAttributes) {
            return context.asyncRequestBody();
        }

        @Override
        public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes executionAttributes) {
        }

        @Override
        public void afterTransmission(Context.AfterTransmission context, ExecutionAttributes executionAttributes) {
        }

        @Override
        public software.amazon.awssdk.http.SdkHttpResponse modifyHttpResponse(Context.ModifyHttpResponse context,
                                                                               ExecutionAttributes executionAttributes) {
            return context.httpResponse();
        }

        @Override
        public Optional<org.reactivestreams.Publisher<java.nio.ByteBuffer>> modifyAsyncHttpResponseContent(
            Context.ModifyHttpResponse context, ExecutionAttributes executionAttributes) {
            return context.responsePublisher();
        }

        @Override
        public Optional<java.io.InputStream> modifyHttpResponseContent(Context.ModifyHttpResponse context,
                                                                       ExecutionAttributes executionAttributes) {
            return context.responseBody();
        }

        @Override
        public void beforeUnmarshalling(Context.BeforeUnmarshalling context, ExecutionAttributes executionAttributes) {
        }

        @Override
        public void afterUnmarshalling(Context.AfterUnmarshalling context, ExecutionAttributes executionAttributes) {
        }

        @Override
        public software.amazon.awssdk.core.SdkResponse modifyResponse(Context.ModifyResponse context,
                                                                       ExecutionAttributes executionAttributes) {
            return context.response();
        }

        @Override
        public void afterExecution(Context.AfterExecution context, ExecutionAttributes executionAttributes) {
        }

        @Override
        public Throwable modifyException(Context.FailedExecution context, ExecutionAttributes executionAttributes) {
            return context.exception();
        }

        @Override
        public void onExecutionFailure(Context.FailedExecution context, ExecutionAttributes executionAttributes) {
        }
    }
}
