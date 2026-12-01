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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.internal.interceptor.DefaultFailedExecutionContext;
import software.amazon.awssdk.core.protocol.VoidSdkResponse;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.Abortable;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.SdkHttpResponse;
import utils.ValidSdkObjects;

class ExecutionInterceptorChainTest {
    private static final String INTERCEPTOR_FAILURE_MESSAGE = "interceptor failure";

    private final List<String> calls = new ArrayList<>();

    @Test
    void modifyHttpResponseThrows_closesResponseBody() {
        assertResponseBodyClosedWhenInterceptorThrows(new ExecutionInterceptor() {
            @Override
            public SdkHttpResponse modifyHttpResponse(Context.ModifyHttpResponse context,
                                                      ExecutionAttributes executionAttributes) {
                throw new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
            }
        }, Hook.MODIFY_HTTP_RESPONSE);
    }

    @Test
    void modifyHttpResponseContentThrows_closesResponseBody() {
        assertResponseBodyClosedWhenInterceptorThrows(new ExecutionInterceptor() {
            @Override
            public Optional<InputStream> modifyHttpResponseContent(Context.ModifyHttpResponse context,
                                                                   ExecutionAttributes executionAttributes) {
                throw new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
            }
        }, Hook.MODIFY_HTTP_RESPONSE);
    }

    @Test
    void modifyHttpResponse_whenNoInterceptorThrows_doesNotCloseResponseBody() {
        TrackableInputStream responseBody = new TrackableInputStream();
        ExecutionInterceptorChain chain =
            new ExecutionInterceptorChain(Collections.singletonList(new ExecutionInterceptor() {
            }));

        InterceptorContext result =
            chain.modifyHttpResponse(contextWithBody(responseBody), new ExecutionAttributes());

        assertThat(result.responseBody()).contains(responseBody);
        assertThat(responseBody.closed).isFalse();
    }

    @Test
    void afterTransmissionThrows_closesResponseBody() {
        assertResponseBodyClosedWhenInterceptorThrows(new ExecutionInterceptor() {
            @Override
            public void afterTransmission(Context.AfterTransmission context,
                                          ExecutionAttributes executionAttributes) {
                throw new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
            }
        }, Hook.AFTER_TRANSMISSION);
    }

    @Test
    void afterTransmissionThrows_withAbortableResponseBody_abortsBeforeClose() {
        TrackableAbortableInputStream responseBody = new TrackableAbortableInputStream(false);
        ExecutionInterceptor interceptor = new ExecutionInterceptor() {
            @Override
            public void afterTransmission(Context.AfterTransmission context,
                                          ExecutionAttributes executionAttributes) {
                throw new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
            }
        };
        ExecutionInterceptorChain chain =
            new ExecutionInterceptorChain(Collections.singletonList(interceptor));

        assertThatThrownBy(() -> chain.afterTransmission(contextWithBody(responseBody), new ExecutionAttributes()))
            .isExactlyInstanceOf(RuntimeException.class)
            .hasMessage(INTERCEPTOR_FAILURE_MESSAGE);
        assertThat(responseBody.aborted).isTrue();
        assertThat(responseBody.closed).isTrue();
        assertThat(responseBody.abortCalledBeforeClose).isTrue();
    }

    @Test
    void responseBodyAbortThrows_preservesInterceptorExceptionAndClosesResponseBody() {
        RuntimeException interceptorException = new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
        TrackableAbortableInputStream responseBody = new TrackableAbortableInputStream(true);
        ExecutionInterceptor interceptor = new ExecutionInterceptor() {
            @Override
            public SdkHttpResponse modifyHttpResponse(Context.ModifyHttpResponse context,
                                                      ExecutionAttributes executionAttributes) {
                throw interceptorException;
            }
        };
        ExecutionInterceptorChain chain =
            new ExecutionInterceptorChain(Collections.singletonList(interceptor));

        assertThatThrownBy(() -> chain.modifyHttpResponse(contextWithBody(responseBody), new ExecutionAttributes()))
            .isSameAs(interceptorException);
        assertThat(responseBody.aborted).isTrue();
        assertThat(responseBody.closed).isTrue();
        assertThat(responseBody.abortCalledBeforeClose).isTrue();
    }

    @Test
    void beforeUnmarshallingThrows_closesResponseBody() {
        assertResponseBodyClosedWhenInterceptorThrows(new ExecutionInterceptor() {
            @Override
            public void beforeUnmarshalling(Context.BeforeUnmarshalling context,
                                            ExecutionAttributes executionAttributes) {
                throw new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
            }
        }, Hook.BEFORE_UNMARSHALLING);
    }

    @Test
    void afterExecutionThrows_closesResponseBody() {
        assertResponseBodyClosedWhenInterceptorThrows(new ExecutionInterceptor() {
            @Override
            public void afterExecution(Context.AfterExecution context,
                                       ExecutionAttributes executionAttributes) {
                throw new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
            }
        }, Hook.AFTER_EXECUTION);
    }

    @Test
    void modifyHttpResponseThrows_withNoResponseBody_preservesInterceptorException() {
        RuntimeException interceptorException = new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
        ExecutionInterceptor interceptor = new ExecutionInterceptor() {
            @Override
            public SdkHttpResponse modifyHttpResponse(Context.ModifyHttpResponse context,
                                                      ExecutionAttributes executionAttributes) {
                throw interceptorException;
            }
        };
        ExecutionInterceptorChain chain =
            new ExecutionInterceptorChain(Collections.singletonList(interceptor));

        assertThatThrownBy(() -> chain.modifyHttpResponse(contextWithBody(null), new ExecutionAttributes()))
            .isSameAs(interceptorException);
    }

    @Test
    void modifyAsyncHttpResponseContentThrows_cancelsResponsePublisher() {
        RuntimeException interceptorException = new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
        TrackablePublisher responsePublisher = new TrackablePublisher();
        ExecutionInterceptor interceptor = new ExecutionInterceptor() {
            @Override
            public Optional<Publisher<ByteBuffer>> modifyAsyncHttpResponseContent(
                Context.ModifyHttpResponse context,
                ExecutionAttributes executionAttributes) {

                throw interceptorException;
            }
        };
        ExecutionInterceptorChain chain =
            new ExecutionInterceptorChain(Collections.singletonList(interceptor));

        assertThatThrownBy(() -> chain.modifyAsyncHttpResponse(contextWithPublisher(responsePublisher),
                                                               new ExecutionAttributes()))
            .isSameAs(interceptorException);
        assertThat(responsePublisher.cancelled).isTrue();
        assertThat(responsePublisher.requested).isFalse();
    }

    @Test
    void modifyAsyncHttpResponse_whenNoInterceptorThrows_doesNotCancelResponsePublisher() {
        TrackablePublisher responsePublisher = new TrackablePublisher();
        ExecutionInterceptorChain chain =
            new ExecutionInterceptorChain(Collections.singletonList(new ExecutionInterceptor() {
            }));

        InterceptorContext result =
            chain.modifyAsyncHttpResponse(contextWithPublisher(responsePublisher), new ExecutionAttributes());

        assertThat(result.responsePublisher()).contains(responsePublisher);
        assertThat(responsePublisher.cancelled).isFalse();
        assertThat(responsePublisher.requested).isFalse();
    }

    @Test
    void modifyAsyncHttpResponseContentThrows_withNoResponsePublisher_preservesInterceptorException() {
        RuntimeException interceptorException = new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
        ExecutionInterceptor interceptor = new ExecutionInterceptor() {
            @Override
            public Optional<Publisher<ByteBuffer>> modifyAsyncHttpResponseContent(
                Context.ModifyHttpResponse context,
                ExecutionAttributes executionAttributes) {

                throw interceptorException;
            }
        };
        ExecutionInterceptorChain chain =
            new ExecutionInterceptorChain(Collections.singletonList(interceptor));

        assertThatThrownBy(() -> chain.modifyAsyncHttpResponse(contextWithPublisher(null), new ExecutionAttributes()))
            .isSameAs(interceptorException);
    }

    @Test
    void responsePublisherCancellationThrows_preservesInterceptorException() {
        RuntimeException interceptorException = new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
        ExecutionInterceptor interceptor = new ExecutionInterceptor() {
            @Override
            public Optional<Publisher<ByteBuffer>> modifyAsyncHttpResponseContent(
                Context.ModifyHttpResponse context,
                ExecutionAttributes executionAttributes) {

                throw interceptorException;
            }
        };
        ExecutionInterceptorChain chain =
            new ExecutionInterceptorChain(Collections.singletonList(interceptor));

        assertThatThrownBy(() -> chain.modifyAsyncHttpResponse(contextWithPublisher(subscriber -> {
            throw new RuntimeException("cancel failed");
        }), new ExecutionAttributes()))
            .isSameAs(interceptorException);
    }

    @Test
    void modifyAsyncHttpResponse_whenLaterInterceptorThrows_cancelsLatestResponsePublisher() {
        TrackablePublisher originalResponsePublisher = new TrackablePublisher();
        TrackablePublisher modifiedResponsePublisher = new TrackablePublisher(originalResponsePublisher);
        ExecutionInterceptor throwingInterceptor = new ExecutionInterceptor() {
            @Override
            public Optional<Publisher<ByteBuffer>> modifyAsyncHttpResponseContent(
                Context.ModifyHttpResponse context,
                ExecutionAttributes executionAttributes) {

                throw new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
            }
        };
        ExecutionInterceptor modifyingInterceptor = new ExecutionInterceptor() {
            @Override
            public Optional<Publisher<ByteBuffer>> modifyAsyncHttpResponseContent(
                Context.ModifyHttpResponse context,
                ExecutionAttributes executionAttributes) {

                return Optional.of(modifiedResponsePublisher);
            }
        };
        ExecutionInterceptorChain chain =
            new ExecutionInterceptorChain(Arrays.asList(throwingInterceptor, modifyingInterceptor));

        assertThatThrownBy(() -> chain.modifyAsyncHttpResponse(contextWithPublisher(originalResponsePublisher),
                                                               new ExecutionAttributes()))
            .isExactlyInstanceOf(RuntimeException.class)
            .hasMessage(INTERCEPTOR_FAILURE_MESSAGE);
        assertThat(modifiedResponsePublisher.cancelled).isTrue();
        assertThat(modifiedResponsePublisher.requested).isFalse();
        // The test publisher models a wrapping interceptor that propagates cancellation to its delegate.
        assertThat(originalResponsePublisher.cancelled).isTrue();
        assertThat(originalResponsePublisher.requested).isFalse();
    }

    @Test
    void modifyAsyncHttpResponse_whenInterceptorReturnsEmptyAndLaterInterceptorThrows_cancelsOriginalPublisher() {
        RuntimeException interceptorException = new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
        TrackablePublisher originalResponsePublisher = new TrackablePublisher();
        ExecutionInterceptor throwingInterceptor = new ExecutionInterceptor() {
            @Override
            public Optional<Publisher<ByteBuffer>> modifyAsyncHttpResponseContent(
                Context.ModifyHttpResponse context,
                ExecutionAttributes executionAttributes) {

                throw interceptorException;
            }
        };
        ExecutionInterceptor emptyPublisherInterceptor = new ExecutionInterceptor() {
            @Override
            public Optional<Publisher<ByteBuffer>> modifyAsyncHttpResponseContent(
                Context.ModifyHttpResponse context,
                ExecutionAttributes executionAttributes) {

                return Optional.empty();
            }
        };
        ExecutionInterceptorChain chain =
            new ExecutionInterceptorChain(Arrays.asList(throwingInterceptor, emptyPublisherInterceptor));

        assertThatThrownBy(() -> chain.modifyAsyncHttpResponse(contextWithPublisher(originalResponsePublisher),
                                                               new ExecutionAttributes()))
            .isSameAs(interceptorException);
        assertThat(originalResponsePublisher.cancelled).isTrue();
        assertThat(originalResponsePublisher.requested).isFalse();
    }

    @Test
    void modifyHttpResponse_whenInterceptorReturnsEmptyAndLaterInterceptorThrows_closesOriginalResponseBody() {
        RuntimeException interceptorException = new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
        TrackableInputStream originalResponseBody = new TrackableInputStream();
        ExecutionInterceptor throwingInterceptor = new ExecutionInterceptor() {
            @Override
            public SdkHttpResponse modifyHttpResponse(Context.ModifyHttpResponse context,
                                                      ExecutionAttributes executionAttributes) {
                throw interceptorException;
            }
        };
        ExecutionInterceptor emptyResponseBodyInterceptor = new ExecutionInterceptor() {
            @Override
            public Optional<InputStream> modifyHttpResponseContent(Context.ModifyHttpResponse context,
                                                                   ExecutionAttributes executionAttributes) {
                return Optional.empty();
            }
        };
        ExecutionInterceptorChain chain =
            new ExecutionInterceptorChain(Arrays.asList(throwingInterceptor, emptyResponseBodyInterceptor));

        assertThatThrownBy(() -> chain.modifyHttpResponse(contextWithBody(originalResponseBody),
                                                          new ExecutionAttributes()))
            .isSameAs(interceptorException);
        assertThat(originalResponseBody.closed).isTrue();
    }

    @Test
    void modifyHttpResponse_whenLaterInterceptorThrows_closesLatestResponseBody() {
        TrackableInputStream originalResponseBody = new TrackableInputStream();
        TrackableInputStream modifiedResponseBody = new TrackableInputStream(originalResponseBody);
        ExecutionInterceptor throwingInterceptor = new ExecutionInterceptor() {
            @Override
            public SdkHttpResponse modifyHttpResponse(Context.ModifyHttpResponse context,
                                                      ExecutionAttributes executionAttributes) {
                throw new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
            }
        };
        ExecutionInterceptor modifyingInterceptor = new ExecutionInterceptor() {
            @Override
            public Optional<InputStream> modifyHttpResponseContent(Context.ModifyHttpResponse context,
                                                                   ExecutionAttributes executionAttributes) {
                return Optional.of(modifiedResponseBody);
            }
        };
        ExecutionInterceptorChain chain =
            new ExecutionInterceptorChain(Arrays.asList(throwingInterceptor, modifyingInterceptor));

        assertThatThrownBy(() -> chain.modifyHttpResponse(contextWithBody(originalResponseBody), new ExecutionAttributes()))
            .isExactlyInstanceOf(RuntimeException.class)
            .hasMessage(INTERCEPTOR_FAILURE_MESSAGE);
        assertThat(modifiedResponseBody.closed).isTrue();
        assertThat(originalResponseBody.closed).isTrue();
    }

    @Test
    void responseBodyCloseThrows_preservesInterceptorException() {
        RuntimeException interceptorException = new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
        ExecutionInterceptor interceptor = new ExecutionInterceptor() {
            @Override
            public SdkHttpResponse modifyHttpResponse(Context.ModifyHttpResponse context,
                                                      ExecutionAttributes executionAttributes) {
                throw interceptorException;
            }
        };
        ExecutionInterceptorChain chain =
            new ExecutionInterceptorChain(Collections.singletonList(interceptor));

        assertThatThrownBy(() -> chain.modifyHttpResponse(contextWithBody(new FailingCloseInputStream()),
                                                          new ExecutionAttributes()))
            .isSameAs(interceptorException);
    }

    @Test
    void modifyHttpResponse_whenNoOpInterceptorSitsBetweenModifyingAndThrowing_closesLatestResponseBody() {
        TrackableInputStream originalResponseBody = new TrackableInputStream();
        TrackableInputStream modifiedResponseBody = new TrackableInputStream(originalResponseBody);
        ExecutionInterceptor throwingInterceptor = new ExecutionInterceptor() {
            @Override
            public SdkHttpResponse modifyHttpResponse(Context.ModifyHttpResponse context,
                                                      ExecutionAttributes executionAttributes) {
                assertThat(context.responseBody()).contains(modifiedResponseBody);
                throw new RuntimeException(INTERCEPTOR_FAILURE_MESSAGE);
            }
        };
        ExecutionInterceptor modifyingInterceptor = new ExecutionInterceptor() {
            @Override
            public Optional<InputStream> modifyHttpResponseContent(Context.ModifyHttpResponse context,
                                                                   ExecutionAttributes executionAttributes) {
                return Optional.of(modifiedResponseBody);
            }
        };
        ExecutionInterceptorChain chain =
            new ExecutionInterceptorChain(Arrays.asList(throwingInterceptor, new ExecutionInterceptor() {
            }, modifyingInterceptor));

        assertThatThrownBy(() -> chain.modifyHttpResponse(contextWithBody(originalResponseBody), new ExecutionAttributes()))
            .isExactlyInstanceOf(RuntimeException.class)
            .hasMessage(INTERCEPTOR_FAILURE_MESSAGE);
        assertThat(modifiedResponseBody.closed).isTrue();
        assertThat(originalResponseBody.closed).isTrue();
    }

    @Test
    void allHooks_twoInterceptorsDeclaringEveryHook_forwardOnRequestPathReverseOnResponsePath() {
        ExecutionInterceptorChain chain =
            new ExecutionInterceptorChain(Arrays.asList(new RecordingInterceptor("a"), new RecordingInterceptor("b")));

        invokeEveryHook(chain);

        assertThat(calls).containsExactly(
            "a.beforeExecution", "b.beforeExecution",
            "a.modifyRequest", "b.modifyRequest",
            "a.beforeMarshalling", "b.beforeMarshalling",
            "a.afterMarshalling", "b.afterMarshalling",
            "a.modifyAsyncHttpContent", "a.modifyHttpContent", "a.modifyHttpRequest",
            "b.modifyAsyncHttpContent", "b.modifyHttpContent", "b.modifyHttpRequest",
            "a.beforeTransmission", "b.beforeTransmission",
            "b.afterTransmission", "a.afterTransmission",
            "b.modifyHttpResponse", "b.modifyHttpResponseContent", "a.modifyHttpResponse", "a.modifyHttpResponseContent",
            "b.modifyAsyncHttpResponseContent", "a.modifyAsyncHttpResponseContent",
            "b.beforeUnmarshalling", "a.beforeUnmarshalling",
            "b.afterUnmarshalling", "a.afterUnmarshalling",
            "b.modifyResponse", "a.modifyResponse",
            "b.afterExecution", "a.afterExecution",
            "b.modifyException", "a.modifyException",
            "a.onExecutionFailure", "b.onExecutionFailure");
    }

    @Test
    void hooks_interceptorDeclaringOneHook_keepsItsPositionOnThatHook() {
        ExecutionInterceptorChain chain = new ExecutionInterceptorChain(
            Arrays.asList(new RecordingInterceptor("a"), new BeforeTransmissionOnly("only"), new RecordingInterceptor("b")));
        InterceptorContext context = fullContext();

        chain.beforeExecution(context, new ExecutionAttributes());
        chain.beforeTransmission(context, new ExecutionAttributes());
        chain.afterTransmission(context, new ExecutionAttributes());

        assertThat(calls).containsExactly("a.beforeExecution", "b.beforeExecution",
                                          "a.beforeTransmission", "only.beforeTransmission", "b.beforeTransmission",
                                          "b.afterTransmission", "a.afterTransmission");
    }

    @Test
    void hooks_hookDeclaredOnSuperclassOrInterfaceDefault_isInvoked() {
        ExecutionInterceptorChain chain = new ExecutionInterceptorChain(
            Arrays.asList(new RecordingSubclass("sub"), new ViaInterfaceDefault(), new ViaInterfaceDefaultAndBase()));

        chain.afterExecution(fullContext(), new ExecutionAttributes());

        assertThat(calls).containsExactly("default.afterExecution", "default.afterExecution", "sub.afterExecution");
    }

    @Test
    void allHooks_jdkProxyInterceptor_isInvokedForEveryHook() {
        ExecutionInterceptor proxy = (ExecutionInterceptor) Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] {ExecutionInterceptor.class},
            (p, method, args) -> {
                calls.add("proxy." + method.getName());
                return defaultResult(method.getName(), args[0]);
            });
        ExecutionInterceptorChain chain = new ExecutionInterceptorChain(Collections.singletonList(proxy));

        invokeEveryHook(chain);

        assertThat(calls).hasSize(18).allMatch(c -> c.startsWith("proxy."));
    }

    @Test
    void beforeExecution_mockitoMockInterceptor_isInvoked() {
        ExecutionInterceptor mock = mock(ExecutionInterceptor.class);

        new ExecutionInterceptorChain(Collections.singletonList(mock)).beforeExecution(fullContext(), new ExecutionAttributes());

        verify(mock).beforeExecution(any(), any());
    }

    @Test
    void modifyHooks_interceptorsDeclaringNoHooks_returnSameContext() {
        ExecutionInterceptorChain chain = new ExecutionInterceptorChain(Arrays.asList(new ExecutionInterceptor() {
        }, new ExecutionInterceptor() {
        }));
        InterceptorContext context = fullContext();

        assertThat(chain.modifyRequest(context, new ExecutionAttributes())).isSameAs(context);
        assertThat(chain.modifyHttpRequestAndHttpContent(context, new ExecutionAttributes())).isSameAs(context);
        assertThat(chain.modifyHttpResponse(context, new ExecutionAttributes())).isSameAs(context);
        assertThat(chain.modifyAsyncHttpResponse(context, new ExecutionAttributes())).isSameAs(context);
        assertThat(chain.modifyResponse(context, new ExecutionAttributes())).isSameAs(context);
    }

    @Test
    void modifyHttpRequestAndHttpContent_noOpInterceptorBetweenTwoModifying_appliesBothInOrder() {
        ExecutionInterceptor first = new ExecutionInterceptor() {
            @Override
            public SdkHttpRequest modifyHttpRequest(Context.ModifyHttpRequest context, ExecutionAttributes attributes) {
                return context.httpRequest().copy(r -> r.putHeader("x-first", "1"));
            }
        };
        ExecutionInterceptor second = new ExecutionInterceptor() {
            @Override
            public SdkHttpRequest modifyHttpRequest(Context.ModifyHttpRequest context, ExecutionAttributes attributes) {
                assertThat(context.httpRequest().firstMatchingHeader("x-first")).hasValue("1");
                return context.httpRequest().copy(r -> r.putHeader("x-second", "2"));
            }
        };
        ExecutionInterceptorChain chain = new ExecutionInterceptorChain(Arrays.asList(first, new ExecutionInterceptor() {
        }, second));

        InterceptorContext result = chain.modifyHttpRequestAndHttpContent(fullContext(), new ExecutionAttributes());

        assertThat(result.httpRequest().firstMatchingHeader("x-first")).hasValue("1");
        assertThat(result.httpRequest().firstMatchingHeader("x-second")).hasValue("2");
    }

    @Test
    void beforeExecution_nullInterceptor_failsOnTheCallNotOnConstruction() {
        ExecutionInterceptorChain chain = new ExecutionInterceptorChain(Collections.singletonList(null));

        assertThatThrownBy(() -> chain.beforeExecution(fullContext(), new ExecutionAttributes()))
            .isInstanceOf(NullPointerException.class);
    }

    private static Object defaultResult(String hook, Object hookContext) {
        if (hookContext instanceof Context.FailedExecution) {
            return "modifyException".equals(hook) ? ((Context.FailedExecution) hookContext).exception() : null;
        }
        InterceptorContext context = (InterceptorContext) hookContext;
        switch (hook) {
            case "modifyRequest":
                return context.request();
            case "modifyHttpRequest":
                return context.httpRequest();
            case "modifyHttpContent":
                return context.requestBody();
            case "modifyAsyncHttpContent":
                return context.asyncRequestBody();
            case "modifyHttpResponse":
                return context.httpResponse();
            case "modifyHttpResponseContent":
                return context.responseBody();
            case "modifyAsyncHttpResponseContent":
                return context.responsePublisher();
            case "modifyResponse":
                return context.response();
            default:
                return null;
        }
    }

    private void invokeEveryHook(ExecutionInterceptorChain chain) {
        InterceptorContext context = fullContext();
        ExecutionAttributes attributes = new ExecutionAttributes();
        DefaultFailedExecutionContext failedContext =
            DefaultFailedExecutionContext.builder()
                                         .interceptorContext(context)
                                         .exception(new RuntimeException("failure"))
                                         .build();

        chain.beforeExecution(context, attributes);
        chain.modifyRequest(context, attributes);
        chain.beforeMarshalling(context, attributes);
        chain.afterMarshalling(context, attributes);
        chain.modifyHttpRequestAndHttpContent(context, attributes);
        chain.beforeTransmission(context, attributes);
        chain.afterTransmission(context, attributes);
        chain.modifyHttpResponse(context, attributes);
        chain.modifyAsyncHttpResponse(context, attributes);
        chain.beforeUnmarshalling(context, attributes);
        chain.afterUnmarshalling(context, attributes);
        chain.modifyResponse(context, attributes);
        chain.afterExecution(context, attributes);
        chain.modifyException(failedContext, attributes);
        chain.onExecutionFailure(failedContext, attributes);
    }

    private InterceptorContext fullContext() {
        return InterceptorContext.builder()
                                 .request(ValidSdkObjects.sdkRequest())
                                 .httpRequest(ValidSdkObjects.sdkHttpFullRequest().build())
                                 .httpResponse(SdkHttpResponse.builder().statusCode(200).build())
                                 .response(VoidSdkResponse.builder().build())
                                 .build();
    }

    /**
     * Declares every hook and records each visit.
     */
    private class RecordingInterceptor implements ExecutionInterceptor {
        private final String name;

        RecordingInterceptor(String name) {
            this.name = name;
        }

        private void record(String hook) {
            calls.add(name + "." + hook);
        }

        @Override
        public void beforeExecution(Context.BeforeExecution context, ExecutionAttributes attributes) {
            record("beforeExecution");
        }

        @Override
        public SdkRequest modifyRequest(Context.ModifyRequest context, ExecutionAttributes attributes) {
            record("modifyRequest");
            return context.request();
        }

        @Override
        public void beforeMarshalling(Context.BeforeMarshalling context, ExecutionAttributes attributes) {
            record("beforeMarshalling");
        }

        @Override
        public void afterMarshalling(Context.AfterMarshalling context, ExecutionAttributes attributes) {
            record("afterMarshalling");
        }

        @Override
        public SdkHttpRequest modifyHttpRequest(Context.ModifyHttpRequest context, ExecutionAttributes attributes) {
            record("modifyHttpRequest");
            return context.httpRequest();
        }

        @Override
        public Optional<RequestBody> modifyHttpContent(Context.ModifyHttpRequest context, ExecutionAttributes attributes) {
            record("modifyHttpContent");
            return context.requestBody();
        }

        @Override
        public Optional<AsyncRequestBody> modifyAsyncHttpContent(Context.ModifyHttpRequest context,
                                                                 ExecutionAttributes attributes) {
            record("modifyAsyncHttpContent");
            return context.asyncRequestBody();
        }

        @Override
        public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes attributes) {
            record("beforeTransmission");
        }

        @Override
        public void afterTransmission(Context.AfterTransmission context, ExecutionAttributes attributes) {
            record("afterTransmission");
        }

        @Override
        public SdkHttpResponse modifyHttpResponse(Context.ModifyHttpResponse context, ExecutionAttributes attributes) {
            record("modifyHttpResponse");
            return context.httpResponse();
        }

        @Override
        public Optional<InputStream> modifyHttpResponseContent(Context.ModifyHttpResponse context,
                                                               ExecutionAttributes attributes) {
            record("modifyHttpResponseContent");
            return context.responseBody();
        }

        @Override
        public Optional<Publisher<ByteBuffer>> modifyAsyncHttpResponseContent(Context.ModifyHttpResponse context,
                                                                              ExecutionAttributes attributes) {
            record("modifyAsyncHttpResponseContent");
            return context.responsePublisher();
        }

        @Override
        public void beforeUnmarshalling(Context.BeforeUnmarshalling context, ExecutionAttributes attributes) {
            record("beforeUnmarshalling");
        }

        @Override
        public void afterUnmarshalling(Context.AfterUnmarshalling context, ExecutionAttributes attributes) {
            record("afterUnmarshalling");
        }

        @Override
        public SdkResponse modifyResponse(Context.ModifyResponse context, ExecutionAttributes attributes) {
            record("modifyResponse");
            return context.response();
        }

        @Override
        public void afterExecution(Context.AfterExecution context, ExecutionAttributes attributes) {
            record("afterExecution");
        }

        @Override
        public Throwable modifyException(Context.FailedExecution context, ExecutionAttributes attributes) {
            record("modifyException");
            return context.exception();
        }

        @Override
        public void onExecutionFailure(Context.FailedExecution context, ExecutionAttributes attributes) {
            record("onExecutionFailure");
        }
    }

    private final class RecordingSubclass extends RecordingInterceptor {
        RecordingSubclass(String name) {
            super(name);
        }
    }

    private final class BeforeTransmissionOnly implements ExecutionInterceptor {
        private final String name;

        BeforeTransmissionOnly(String name) {
            this.name = name;
        }

        @Override
        public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes attributes) {
            calls.add(name + ".beforeTransmission");
        }
    }

    private interface RecordingAfterExecutionDefault extends ExecutionInterceptor {
        List<String> calls();

        @Override
        default void afterExecution(Context.AfterExecution context, ExecutionAttributes attributes) {
            calls().add("default.afterExecution");
        }
    }

    private final class ViaInterfaceDefault implements RecordingAfterExecutionDefault {
        @Override
        public List<String> calls() {
            return calls;
        }
    }

    private final class ViaInterfaceDefaultAndBase implements ExecutionInterceptor, RecordingAfterExecutionDefault {
        @Override
        public List<String> calls() {
            return calls;
        }
    }

    private void assertResponseBodyClosedWhenInterceptorThrows(ExecutionInterceptor interceptor, Hook hook) {
        TrackableInputStream responseBody = new TrackableInputStream();
        ExecutionInterceptorChain chain =
            new ExecutionInterceptorChain(Collections.singletonList(interceptor));

        assertThatThrownBy(() -> hook.invoke(chain, contextWithBody(responseBody)))
            .isExactlyInstanceOf(RuntimeException.class)
            .hasMessage(INTERCEPTOR_FAILURE_MESSAGE);
        assertThat(responseBody.closed).isTrue();
    }

    private InterceptorContext contextWithBody(InputStream responseBody) {
        return InterceptorContext.builder()
                                 .request(ValidSdkObjects.sdkRequest())
                                 .httpResponse(SdkHttpResponse.builder().statusCode(200).build())
                                 .responseBody(responseBody)
                                 .build();
    }

    private InterceptorContext contextWithPublisher(Publisher<ByteBuffer> responsePublisher) {
        return InterceptorContext.builder()
                                 .request(ValidSdkObjects.sdkRequest())
                                 .httpResponse(SdkHttpResponse.builder().statusCode(200).build())
                                 .responsePublisher(responsePublisher)
                                 .build();
    }

    private enum Hook {
        AFTER_TRANSMISSION {
            @Override
            void invoke(ExecutionInterceptorChain chain, InterceptorContext context) {
                chain.afterTransmission(context, new ExecutionAttributes());
            }
        },
        MODIFY_HTTP_RESPONSE {
            @Override
            void invoke(ExecutionInterceptorChain chain, InterceptorContext context) {
                chain.modifyHttpResponse(context, new ExecutionAttributes());
            }
        },
        BEFORE_UNMARSHALLING {
            @Override
            void invoke(ExecutionInterceptorChain chain, InterceptorContext context) {
                chain.beforeUnmarshalling(context, new ExecutionAttributes());
            }
        },
        AFTER_EXECUTION {
            @Override
            void invoke(ExecutionInterceptorChain chain, InterceptorContext context) {
                chain.afterExecution(context, new ExecutionAttributes());
            }
        };

        abstract void invoke(ExecutionInterceptorChain chain, InterceptorContext context);
    }

    private static final class TrackableInputStream extends InputStream {
        private final InputStream delegate;
        private boolean closed;

        private TrackableInputStream() {
            this(null);
        }

        private TrackableInputStream(InputStream delegate) {
            this.delegate = delegate;
        }

        @Override
        public int read() throws IOException {
            return delegate == null ? -1 : delegate.read();
        }

        @Override
        public void close() throws IOException {
            closed = true;
            if (delegate != null) {
                delegate.close();
            }
        }
    }

    private static final class TrackableAbortableInputStream extends InputStream implements Abortable {
        private final boolean failOnAbort;
        private boolean aborted;
        private boolean closed;
        private boolean abortCalledBeforeClose;

        private TrackableAbortableInputStream(boolean failOnAbort) {
            this.failOnAbort = failOnAbort;
        }

        @Override
        public int read() {
            return -1;
        }

        @Override
        public void abort() {
            aborted = true;
            if (failOnAbort) {
                throw new RuntimeException("abort failed");
            }
        }

        @Override
        public void close() {
            abortCalledBeforeClose = aborted;
            closed = true;
        }
    }

    private static final class FailingCloseInputStream extends InputStream {
        @Override
        public int read() {
            return -1;
        }

        @Override
        public void close() throws IOException {
            throw new IOException("close failed");
        }
    }

    private static final class TrackablePublisher implements Publisher<ByteBuffer> {
        private final TrackablePublisher delegate;
        private boolean cancelled;
        private boolean requested;

        private TrackablePublisher() {
            this(null);
        }

        private TrackablePublisher(TrackablePublisher delegate) {
            this.delegate = delegate;
        }

        @Override
        public void subscribe(Subscriber<? super ByteBuffer> subscriber) {
            subscriber.onSubscribe(new Subscription() {
                @Override
                public void request(long n) {
                    requested = true;
                }

                @Override
                public void cancel() {
                    cancelled = true;
                    if (delegate != null) {
                        delegate.cancelled = true;
                    }
                }
            });
        }
    }
}
