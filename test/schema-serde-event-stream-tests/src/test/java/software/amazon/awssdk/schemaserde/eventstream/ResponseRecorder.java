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

package software.amazon.awssdk.schemaserde.eventstream;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

/**
 * Records the callbacks of an operation's generated response handler interface ({@code <Op>ResponseHandler}), which it
 * implements through a {@link Proxy}, and of a subscriber to the event publisher it receives.
 *
 * <p>Handler callbacks and stream signals are recorded in two lists, because the order between a handler callback and
 * a stream signal of the same call (for example {@code complete} and the subscriber's {@code onComplete}) depends on
 * thread scheduling in both clients.
 */
final class ResponseRecorder implements InvocationHandler {
    private final List<String> handlerCalls = Collections.synchronizedList(new ArrayList<>());
    private final List<String> streamSignals = Collections.synchronizedList(new ArrayList<>());
    private final List<Object> events = Collections.synchronizedList(new ArrayList<>());
    private final List<Throwable> exceptions = Collections.synchronizedList(new ArrayList<>());
    private final CompletableFuture<Void> streamDone = new CompletableFuture<>();
    private volatile Object response;
    private volatile boolean subscribed;

    <T> T as(Class<T> handlerInterface) {
        return handlerInterface.cast(Proxy.newProxyInstance(handlerInterface.getClassLoader(),
                                                            new Class<?>[] {handlerInterface}, this));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
        switch (method.getName()) {
            case "responseReceived":
                handlerCalls.add("responseReceived");
                response = args[0];
                return null;
            case "onEventStream":
                handlerCalls.add("onEventStream");
                subscribe((Publisher<?>) args[0]);
                return null;
            case "exceptionOccurred":
                handlerCalls.add("exceptionOccurred");
                exceptions.add((Throwable) args[0]);
                return null;
            case "complete":
                handlerCalls.add("complete");
                return null;
            case "toString":
                return "ResponseRecorder";
            case "hashCode":
                return System.identityHashCode(proxy);
            case "equals":
                return proxy == args[0];
            default:
                throw new UnsupportedOperationException(method.toString());
        }
    }

    private void subscribe(Publisher<?> publisher) {
        subscribed = true;
        publisher.subscribe(new Subscriber<Object>() {
            @Override
            public void onSubscribe(Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(Object event) {
                streamSignals.add("onNext");
                events.add(event);
            }

            @Override
            public void onError(Throwable t) {
                streamSignals.add("onError " + t.getClass().getSimpleName());
                streamDone.complete(null);
            }

            @Override
            public void onComplete() {
                streamSignals.add("onComplete");
                streamDone.complete(null);
            }
        });
    }

    /**
     * Waits until the event publisher, if the handler received one, has signalled its end.
     */
    void awaitStreamEnd() throws Exception {
        if (subscribed) {
            streamDone.get(10, TimeUnit.SECONDS);
        }
    }

    List<String> handlerCalls() {
        return snapshot(handlerCalls);
    }

    List<String> streamSignals() {
        return snapshot(streamSignals);
    }

    List<Object> events() {
        return snapshot(events);
    }

    List<Throwable> exceptions() {
        return snapshot(exceptions);
    }

    Object response() {
        return response;
    }

    private static <T> List<T> snapshot(List<T> list) {
        synchronized (list) {
            return new ArrayList<>(list);
        }
    }
}
