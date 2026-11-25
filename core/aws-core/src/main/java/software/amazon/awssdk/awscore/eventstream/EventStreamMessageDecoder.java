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

package software.amazon.awssdk.awscore.eventstream;

import software.amazon.awssdk.annotations.SdkProtectedApi;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.eventstream.Message;

/**
 * Decodes the messages of an event stream response from the raw {@link Message}, for
 * {@link EventStreamAsyncResponseTransformer.Builder#messageDecoder}. Unlike the transformer's
 * {@link software.amazon.awssdk.core.http.HttpResponseHandler}s, which receive each message as an HTTP response whose
 * headers are the message headers as strings, a decoder receives the message headers with their types, so it can read
 * typed event headers such as integers, timestamps and blobs.
 *
 * <p>The transformer classifies each message by its {@code :message-type} header (and an event by its
 * {@code :event-type} header) before calling the decoder: messages of an unknown type are dropped without reaching it.
 * An exception thrown by a method is reported to the event stream response handler's
 * {@link EventStreamResponseHandler#exceptionOccurred}, wrapped in an {@code SdkClientException} unless it is an
 * {@code SdkException}.
 *
 * @param <ResponseT> the initial response type of the event stream operation
 * @param <EventT> the base type of the events
 */
@SdkProtectedApi
public interface EventStreamMessageDecoder<ResponseT, EventT> {
    /**
     * Decodes an {@code initial-response} message, an {@code event} message whose {@code :event-type} is
     * {@code initial-response}.
     *
     * @param message the message
     * @param context the context of the response
     * @return the initial response, passed to {@link EventStreamResponseHandler#responseReceived}
     * @throws Exception if the message cannot be decoded
     */
    ResponseT decodeInitialResponse(Message message, Context context) throws Exception;

    /**
     * Decodes an {@code event} message other than the initial response.
     *
     * @param message the message
     * @param context the context of the response
     * @return the event, never null; an event of a type the decoder does not know is returned as an unknown event
     * @throws Exception if the message cannot be decoded
     */
    EventT decodeEvent(Message message, Context context) throws Exception;

    /**
     * Decodes an {@code exception} or {@code error} message into the exception that fails the event stream.
     *
     * @param message the message
     * @param context the context of the response
     * @return the exception, which the transformer throws
     * @throws Exception if the message cannot be decoded
     */
    Throwable decodeError(Message message, Context context) throws Exception;

    /**
     * What the transformer knows about the response when it passes a message to the decoder.
     */
    interface Context {
        /**
         * Returns the request ID of the HTTP response that carries the event stream ({@code x-amzn-RequestId} or
         * an equivalent header), or null if the response had none.
         *
         * @return the request ID, or null
         */
        String requestId();

        /**
         * Returns the extended request ID ({@code x-amz-id-2}) of the HTTP response that carries the event stream, or
         * null if the response had none.
         *
         * @return the extended request ID, or null
         */
        String extendedRequestId();

        /**
         * Returns new execution attributes holding the service name, as the transformer passes them to its HTTP
         * response handlers.
         *
         * @return the execution attributes
         */
        ExecutionAttributes executionAttributes();
    }
}
