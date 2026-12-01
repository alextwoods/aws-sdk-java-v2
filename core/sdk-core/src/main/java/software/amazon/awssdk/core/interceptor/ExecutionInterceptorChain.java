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

package software.amazon.awssdk.core.interceptor;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import software.amazon.awssdk.annotations.SdkProtectedApi;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.internal.interceptor.DeclaredInterceptorHooks;
import software.amazon.awssdk.core.internal.interceptor.DeclaredInterceptorHooks.Hook;
import software.amazon.awssdk.core.internal.interceptor.DefaultFailedExecutionContext;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.Abortable;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.utils.IoUtils;
import software.amazon.awssdk.utils.Logger;
import software.amazon.awssdk.utils.Validate;

/**
 * A wrapper for a list of {@link ExecutionInterceptor}s that ensures the interceptors are executed in the correct order as it
 * is documented in the {@link ExecutionInterceptor} documentation.
 *
 * Interceptors are invoked in forward order up to {@link #beforeTransmission} and in reverse order after (and including)
 * {@link #afterTransmission}. This ensures the last interceptors to modify the request are the first interceptors to see the
 * response.
 *
 * <p>Each hook visits only the interceptors whose class hierarchy declares that hook, in the same relative order. An
 * interceptor that only inherits the no-op default of a hook would return the message it was given, so skipping it does not
 * change the result.
 */
@SdkProtectedApi
public class ExecutionInterceptorChain {
    private static final Logger LOG = Logger.loggerFor(ExecutionInterceptorChain.class);

    private final ExecutionInterceptor[] beforeExecution;
    private final ExecutionInterceptor[] modifyRequest;
    private final ExecutionInterceptor[] beforeMarshalling;
    private final ExecutionInterceptor[] afterMarshalling;
    private final ExecutionInterceptor[] modifyHttpRequestAndHttpContent;
    private final ExecutionInterceptor[] beforeTransmission;
    private final ExecutionInterceptor[] afterTransmission;
    private final ExecutionInterceptor[] modifyHttpResponse;
    private final ExecutionInterceptor[] modifyAsyncHttpResponse;
    private final ExecutionInterceptor[] beforeUnmarshalling;
    private final ExecutionInterceptor[] afterUnmarshalling;
    private final ExecutionInterceptor[] modifyResponse;
    private final ExecutionInterceptor[] afterExecution;
    private final ExecutionInterceptor[] modifyException;
    private final ExecutionInterceptor[] onExecutionFailure;

    /**
     * Create a chain that will execute the provided interceptors in the order they are provided.
     */
    public ExecutionInterceptorChain(List<ExecutionInterceptor> interceptors) {
        List<ExecutionInterceptor> ordered = new ArrayList<>(Validate.paramNotNull(interceptors, "interceptors"));
        LOG.debug(() -> "Creating an interceptor chain that will apply interceptors in the following order: " + interceptors);

        List<Set<Hook>> declaredHooks = new ArrayList<>(ordered.size());
        for (ExecutionInterceptor interceptor : ordered) {
            declaredHooks.add(DeclaredInterceptorHooks.of(interceptor));
        }

        this.beforeExecution = declaring(ordered, declaredHooks, Hook.BEFORE_EXECUTION);
        this.modifyRequest = declaring(ordered, declaredHooks, Hook.MODIFY_REQUEST);
        this.beforeMarshalling = declaring(ordered, declaredHooks, Hook.BEFORE_MARSHALLING);
        this.afterMarshalling = declaring(ordered, declaredHooks, Hook.AFTER_MARSHALLING);
        this.modifyHttpRequestAndHttpContent = declaring(ordered, declaredHooks, Hook.MODIFY_HTTP_REQUEST,
                                                         Hook.MODIFY_HTTP_CONTENT, Hook.MODIFY_ASYNC_HTTP_CONTENT);
        this.beforeTransmission = declaring(ordered, declaredHooks, Hook.BEFORE_TRANSMISSION);
        this.afterTransmission = declaring(ordered, declaredHooks, Hook.AFTER_TRANSMISSION);
        this.modifyHttpResponse = declaring(ordered, declaredHooks, Hook.MODIFY_HTTP_RESPONSE,
                                            Hook.MODIFY_HTTP_RESPONSE_CONTENT);
        this.modifyAsyncHttpResponse = declaring(ordered, declaredHooks, Hook.MODIFY_ASYNC_HTTP_RESPONSE_CONTENT);
        this.beforeUnmarshalling = declaring(ordered, declaredHooks, Hook.BEFORE_UNMARSHALLING);
        this.afterUnmarshalling = declaring(ordered, declaredHooks, Hook.AFTER_UNMARSHALLING);
        this.modifyResponse = declaring(ordered, declaredHooks, Hook.MODIFY_RESPONSE);
        this.afterExecution = declaring(ordered, declaredHooks, Hook.AFTER_EXECUTION);
        this.modifyException = declaring(ordered, declaredHooks, Hook.MODIFY_EXCEPTION);
        this.onExecutionFailure = declaring(ordered, declaredHooks, Hook.ON_EXECUTION_FAILURE);
    }

    public void beforeExecution(Context.BeforeExecution context, ExecutionAttributes executionAttributes) {
        ExecutionInterceptor[] targets = beforeExecution;
        for (int i = 0; i < targets.length; i++) {
            targets[i].beforeExecution(context, executionAttributes);
        }
    }

    public InterceptorContext modifyRequest(InterceptorContext context, ExecutionAttributes executionAttributes) {
        InterceptorContext result = context;
        ExecutionInterceptor[] targets = modifyRequest;
        for (int i = 0; i < targets.length; i++) {
            ExecutionInterceptor interceptor = targets[i];
            SdkRequest interceptorResult = interceptor.modifyRequest(result, executionAttributes);

            if (interceptorResult != result.request()) {
                validateInterceptorResult(result.request(), interceptorResult, interceptor, "modifyRequest");
                result = result.copy(b -> b.request(interceptorResult));
            }
        }
        return result;
    }

    public void beforeMarshalling(Context.BeforeMarshalling context, ExecutionAttributes executionAttributes) {
        ExecutionInterceptor[] targets = beforeMarshalling;
        for (int i = 0; i < targets.length; i++) {
            targets[i].beforeMarshalling(context, executionAttributes);
        }
    }

    public void afterMarshalling(Context.AfterMarshalling context, ExecutionAttributes executionAttributes) {
        ExecutionInterceptor[] targets = afterMarshalling;
        for (int i = 0; i < targets.length; i++) {
            targets[i].afterMarshalling(context, executionAttributes);
        }
    }

    public InterceptorContext modifyHttpRequestAndHttpContent(InterceptorContext context,
                                                              ExecutionAttributes executionAttributes) {
        InterceptorContext result = context;
        ExecutionInterceptor[] targets = modifyHttpRequestAndHttpContent;
        for (int i = 0; i < targets.length; i++) {
            ExecutionInterceptor interceptor = targets[i];
            AsyncRequestBody asyncRequestBody = interceptor.modifyAsyncHttpContent(result, executionAttributes).orElse(null);
            RequestBody requestBody = interceptor.modifyHttpContent(result, executionAttributes).orElse(null);
            SdkHttpRequest interceptorResult = interceptor.modifyHttpRequest(result, executionAttributes);

            if (asyncRequestBody != result.asyncRequestBody().orElse(null) ||
                requestBody != result.requestBody().orElse(null) ||
                interceptorResult != result.httpRequest()) {

                validateInterceptorResult(result.httpRequest(), interceptorResult, interceptor, "modifyHttpRequest");
                result = result.copy(r -> r.httpRequest(interceptorResult)
                                           .asyncRequestBody(asyncRequestBody)
                                           .requestBody(requestBody));
            }
        }
        return result;
    }

    public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes executionAttributes) {
        ExecutionInterceptor[] targets = beforeTransmission;
        for (int i = 0; i < targets.length; i++) {
            targets[i].beforeTransmission(context, executionAttributes);
        }
    }

    public void afterTransmission(Context.AfterTransmission context, ExecutionAttributes executionAttributes) {
        ExecutionInterceptor[] targets = afterTransmission;
        try {
            for (int i = targets.length - 1; i >= 0; i--) {
                targets[i].afterTransmission(context, executionAttributes);
            }
        } catch (Throwable e) {
            closeResponseBody(context.responseBody().orElse(null));
            throw e;
        }
    }

    public InterceptorContext modifyHttpResponse(InterceptorContext context,
                                                 ExecutionAttributes executionAttributes) {
        InterceptorContext result = context;
        InputStream originalResponseBody = result.responseBody().orElse(null);
        InputStream responseBody = originalResponseBody;

        ExecutionInterceptor[] targets = modifyHttpResponse;
        try {
            for (int i = targets.length - 1; i >= 0; i--) {
                ExecutionInterceptor interceptor = targets[i];
                SdkHttpResponse interceptorResult = interceptor.modifyHttpResponse(result, executionAttributes);
                InputStream interceptorResponseBody =
                    interceptor.modifyHttpResponseContent(result, executionAttributes).orElse(null);
                // The response stage falls back to the original body when no replacement is returned, so failure cleanup
                // must do the same. An interceptor that replaces the body owns the previous body.
                responseBody = interceptorResponseBody != null ? interceptorResponseBody : originalResponseBody;

                if (interceptorResult != result.httpResponse() ||
                    interceptorResponseBody != result.responseBody().orElse(null)) {
                    validateInterceptorResult(result.httpResponse(), interceptorResult, interceptor, "modifyHttpResponse");
                    result = result.copy(r -> r.httpResponse(interceptorResult)
                                               .responseBody(interceptorResponseBody));
                }
            }
        } catch (Throwable e) {
            closeResponseBody(responseBody);
            throw e;
        }

        return result;
    }

    public InterceptorContext modifyAsyncHttpResponse(InterceptorContext context,
                                                      ExecutionAttributes executionAttributes) {
        InterceptorContext result = context;
        Publisher<ByteBuffer> originalResponsePublisher = result.responsePublisher().orElse(null);
        Publisher<ByteBuffer> responsePublisher = originalResponsePublisher;

        ExecutionInterceptor[] targets = modifyAsyncHttpResponse;
        try {
            for (int i = targets.length - 1; i >= 0; i--) {
                ExecutionInterceptor interceptor = targets[i];

                Publisher<ByteBuffer> newResponsePublisher =
                    interceptor.modifyAsyncHttpResponseContent(result, executionAttributes).orElse(null);
                // The response handler falls back to the original publisher when no replacement is returned, so failure
                // cleanup must do the same. An interceptor that replaces the publisher owns the previous publisher.
                responsePublisher = newResponsePublisher != null ? newResponsePublisher : originalResponsePublisher;

                if (newResponsePublisher != result.responsePublisher().orElse(null)) {
                    result = result.copy(r -> r.responsePublisher(newResponsePublisher));
                }
            }
        } catch (Throwable e) {
            cancelResponsePublisher(responsePublisher);
            throw e;
        }

        return result;
    }

    public void beforeUnmarshalling(Context.BeforeUnmarshalling context, ExecutionAttributes executionAttributes) {
        ExecutionInterceptor[] targets = beforeUnmarshalling;
        try {
            for (int i = targets.length - 1; i >= 0; i--) {
                targets[i].beforeUnmarshalling(context, executionAttributes);
            }
        } catch (Throwable e) {
            closeResponseBody(context.responseBody().orElse(null));
            throw e;
        }
    }

    public void afterUnmarshalling(Context.AfterUnmarshalling context, ExecutionAttributes executionAttributes) {
        ExecutionInterceptor[] targets = afterUnmarshalling;
        for (int i = targets.length - 1; i >= 0; i--) {
            targets[i].afterUnmarshalling(context, executionAttributes);
        }
    }

    public InterceptorContext modifyResponse(InterceptorContext context, ExecutionAttributes executionAttributes) {
        InterceptorContext result = context;
        ExecutionInterceptor[] targets = modifyResponse;
        for (int i = targets.length - 1; i >= 0; i--) {
            ExecutionInterceptor interceptor = targets[i];
            SdkResponse interceptorResult = interceptor.modifyResponse(result, executionAttributes);

            if (interceptorResult != result.response()) {
                validateInterceptorResult(result.response(), interceptorResult, interceptor, "modifyResponse");
                result = result.copy(b -> b.response(interceptorResult));
            }
        }

        return result;
    }

    public void afterExecution(Context.AfterExecution context, ExecutionAttributes executionAttributes) {
        ExecutionInterceptor[] targets = afterExecution;
        try {
            for (int i = targets.length - 1; i >= 0; i--) {
                targets[i].afterExecution(context, executionAttributes);
            }
        } catch (Throwable e) {
            closeResponseBody(context.responseBody().orElse(null));
            throw e;
        }
    }

    public DefaultFailedExecutionContext modifyException(DefaultFailedExecutionContext context,
                                                         ExecutionAttributes executionAttributes) {
        DefaultFailedExecutionContext result = context;
        ExecutionInterceptor[] targets = modifyException;
        for (int i = targets.length - 1; i >= 0; i--) {
            ExecutionInterceptor interceptor = targets[i];
            Throwable interceptorResult = interceptor.modifyException(result, executionAttributes);

            if (interceptorResult != result.exception()) {
                validateInterceptorResult(result.exception(), interceptorResult, interceptor, "modifyException");
                result = result.copy(b -> b.exception(interceptorResult));
            }
        }

        return result;
    }

    public void onExecutionFailure(Context.FailedExecution context, ExecutionAttributes executionAttributes) {
        ExecutionInterceptor[] targets = onExecutionFailure;
        for (int i = 0; i < targets.length; i++) {
            targets[i].onExecutionFailure(context, executionAttributes);
        }
    }

    /**
     * Returns the interceptors, in chain order, whose class declares at least one of the provided hooks.
     */
    private static ExecutionInterceptor[] declaring(List<ExecutionInterceptor> interceptors,
                                                    List<Set<Hook>> declaredHooks,
                                                    Hook... hooks) {
        List<ExecutionInterceptor> result = new ArrayList<>(interceptors.size());
        for (int i = 0; i < interceptors.size(); i++) {
            Set<Hook> declared = declaredHooks.get(i);
            for (Hook hook : hooks) {
                if (declared.contains(hook)) {
                    result.add(interceptors.get(i));
                    break;
                }
            }
        }
        return result.toArray(new ExecutionInterceptor[0]);
    }

    /**
     * Validate the result of calling an interceptor method that is attempting to modify the message to make sure its result is
     * valid.
     */
    private void validateInterceptorResult(Object originalMessage, Object newMessage,
                                           ExecutionInterceptor interceptor, String methodName) {
        if (!Objects.equals(originalMessage, newMessage)) {
            LOG.debug(() -> "Interceptor '" + interceptor + "' modified the message with its " + methodName + " method.");
            LOG.trace(() -> "Old: " + originalMessage + "\nNew: " + newMessage);
        }
        Validate.validState(newMessage != null,
                            "Request interceptor '%s' returned null from its %s interceptor.",
                            interceptor, methodName);
        Validate.isInstanceOf(originalMessage.getClass(), newMessage,
                              "Request interceptor '%s' returned '%s' from its %s method, but '%s' was expected.",
                              interceptor, newMessage.getClass(), methodName, originalMessage.getClass());
    }

    private void closeResponseBody(InputStream responseBody) {
        // An interceptor failure can prevent response-body ownership from reaching the next stage or caller.
        if (responseBody instanceof Abortable) {
            try {
                ((Abortable) responseBody).abort();
            } catch (Throwable e) {
                LOG.debug(() -> "Failed to abort the response body after an interceptor failure.", e);
            }
        }
        IoUtils.closeQuietlyV2(responseBody, LOG);
    }

    private void cancelResponsePublisher(Publisher<ByteBuffer> responsePublisher) {
        if (responsePublisher == null) {
            return;
        }

        try {
            // modifyAsyncHttpResponse runs before the response transformer subscribes, so this is the first subscription.
            responsePublisher.subscribe(new CancellingSubscriber());
        } catch (Throwable e) {
            LOG.debug(() -> "Failed to cancel the response publisher after an interceptor failure.", e);
        }
    }

    // No shared SDK subscriber expresses cancel-on-subscribe without first requesting response data.
    // This subscriber has no demand or signal-handling behavior for the reactive-streams TCK to exercise.
    private static final class CancellingSubscriber implements Subscriber<ByteBuffer> {
        @Override
        public void onSubscribe(Subscription subscription) {
            subscription.cancel();
        }

        @Override
        public void onNext(ByteBuffer byteBuffer) {
        }

        @Override
        public void onError(Throwable throwable) {
        }

        @Override
        public void onComplete() {
        }
    }
}
