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

package software.amazon.awssdk.protocol.smithytests;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Records the callbacks of an event stream response handler, for generated event stream response tests. The generated
 * test wires it into the operation's generated handler builder:
 *
 * <pre>{@code
 * EventStreamRecorder<OutputStreamResponse, EventStream> recorder = new EventStreamRecorder<>();
 * OutputStreamResponseHandler handler = OutputStreamResponseHandler.builder()
 *     .onResponse(recorder::responseReceived)
 *     .subscriber(recorder::event)
 *     .onError(recorder::exceptionOccurred)
 *     .onComplete(recorder::complete)
 *     .build();
 * }</pre>
 *
 * <p>Thread safe: the SDK may call the handler on its own threads.
 *
 * @param <R> the initial response type
 * @param <E> the event union type
 */
public final class EventStreamRecorder<R, E> {
    private final List<R> responses = new CopyOnWriteArrayList<>();
    private final List<E> events = new CopyOnWriteArrayList<>();
    private final List<Throwable> exceptions = new CopyOnWriteArrayList<>();
    private final AtomicInteger completions = new AtomicInteger();

    public void responseReceived(R response) {
        responses.add(response);
    }

    public void event(E event) {
        events.add(event);
    }

    public void exceptionOccurred(Throwable throwable) {
        exceptions.add(throwable);
    }

    public void complete() {
        completions.incrementAndGet();
    }

    /**
     * The events received so far, in order.
     */
    public List<E> events() {
        return Collections.unmodifiableList(new ArrayList<>(events));
    }

    /**
     * The initial response.
     *
     * @throws AssertionError unless exactly one initial response was received
     */
    public R response() {
        if (responses.size() != 1) {
            throw new AssertionError("Expected one initial response but the handler received " + responses.size() + ": "
                                     + responses);
        }
        return responses.get(0);
    }

    /**
     * The stream succeeded: the handler received one initial response, no exception, and one completion.
     */
    public void assertSucceeded() {
        if (!exceptions.isEmpty()) {
            AssertionError error = new AssertionError("Expected the event stream to succeed, but the handler received "
                                                      + exceptions.size() + " exceptions; the first is "
                                                      + exceptions.get(0));
            error.initCause(exceptions.get(0));
            throw error;
        }
        response();
        if (completions.get() != 1) {
            throw new AssertionError("Expected the handler to complete once, but it completed " + completions.get()
                                     + " times");
        }
    }
}
