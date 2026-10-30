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
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.utils.SdkAutoCloseable;

/**
 * A sync and async exchange of one full HTTP request for one full HTTP response, which protocol test clients send
 * through. {@link TransportHttpClients} adapts it to the client's HTTP client.
 */
interface ProtocolTestTransport extends SdkAutoCloseable {
    /**
     * Sends {@code request} and returns the response.
     */
    SdkHttpFullResponse send(ExecutionAttributes context, SdkHttpFullRequest request);

    /**
     * Sends {@code request} and returns a future of the response, body included.
     */
    CompletableFuture<SdkHttpFullResponse> sendAsync(ExecutionAttributes context, SdkHttpFullRequest request);
}
