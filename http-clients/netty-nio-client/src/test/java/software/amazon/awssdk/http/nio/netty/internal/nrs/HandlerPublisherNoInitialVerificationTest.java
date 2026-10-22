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
 *
 * Original source licensed under the Apache License 2.0 by playframework.
 */

package software.amazon.awssdk.http.nio.netty.internal.nrs;

/**
 * {@link HandlerPublisherVerificationBase} with no elements published before the subscriber is received.
 */
public class HandlerPublisherNoInitialVerificationTest extends HandlerPublisherVerificationBase {
    public HandlerPublisherNoInitialVerificationTest() {
        super(DEFAULT_BATCH_SIZE, 0, DEFAULT_SCHEDULED);
    }
}
