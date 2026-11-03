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

import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * Runs one generated event stream protocol test case against an async client of type {@code C} without opening a
 * network connection. Each call builds a fresh client, as {@link ProtocolTestHarness} does, and waits for the future the
 * client method returns.
 *
 * <p>Example, as emitted by the protocol test generator for {@code @eventStreamTests} cases:
 * <pre>{@code
 * CapturedRequest r = HARNESS.captureRequest(c -> c.inputStream(input, SdkPublisher.fromIterable(events)),
 *                                            "https://example.com");
 * EventStreamAsserts.eventsMatch(EventStreamFrames.events(r.body()), expected);
 *
 * HARNESS.respondWith(response, c -> c.outputStream(input, handler));
 * }</pre>
 *
 * Generated classes obtain a harness through {@link ProtocolTestHarnesses#forAsyncClient}.
 *
 * @param <C> the async client type the harness builds
 */
public interface AsyncProtocolTestHarness<C> {
    /**
     * Build a client whose endpoint is {@code endpoint}, invoke {@code call} with it, and return the request the client
     * handed to its transport, with the whole request body (for an event stream, every frame of a finite event
     * publisher). The transport records the request and fails the call; no response is processed.
     *
     * @param call     invokes exactly one operation on the client and returns its future
     * @param endpoint the client endpoint, built from the test case {@code host} (for example {@code https://example.com})
     * @return the request as it reached the transport boundary
     * @throws AssertionError if the call completes, or does not send, without the client sending a request in time
     * @throws RuntimeException the cause of the call's failure when it fails before anything is sent
     */
    CapturedRequest captureRequest(Function<? super C, ? extends CompletableFuture<?>> call, String endpoint);

    /**
     * Build a client whose transport answers every request with {@code response}, invoke {@code call} with it, wait for
     * the returned future and return its value. When the future fails, the cause of the failure is thrown, without the
     * {@link java.util.concurrent.CompletionException} or {@link java.util.concurrent.ExecutionException} wrappers.
     *
     * @param response the status code, headers and body (for an event stream, the encoded frames) to answer with
     * @param call     invokes exactly one operation on the client and returns its future
     * @param <T>      the output type
     * @return the value of the future
     * @throws AssertionError if the future does not complete in time
     */
    <T> T respondWith(StubbedResponse response, Function<? super C, ? extends CompletableFuture<? extends T>> call);
}
