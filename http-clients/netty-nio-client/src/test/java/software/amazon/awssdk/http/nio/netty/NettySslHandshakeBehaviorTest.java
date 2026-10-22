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

package software.amazon.awssdk.http.nio.netty;

import org.junit.jupiter.api.extension.RegisterExtension;
import software.amazon.awssdk.http.SdkAsyncHttpClientSslHandshakeBehaviorTestSuite;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;

public class NettySslHandshakeBehaviorTest extends SdkAsyncHttpClientSslHandshakeBehaviorTestSuite {
    // Keeps the shared event loop group alive for the class, so each test's client close() skips its 2 s quiet period.
    @RegisterExtension
    static final SharedEventLoopGroupKeepAlive EVENT_LOOP_KEEP_ALIVE = new SharedEventLoopGroupKeepAlive();

    @Override
    protected SdkAsyncHttpClient createSdkAsyncHttpClient() {
        return NettyNioAsyncHttpClient.builder().build();
    }
}
