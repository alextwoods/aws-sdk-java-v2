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

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.rules.ExternalResource;
import software.amazon.awssdk.http.nio.netty.internal.SharedSdkEventLoopGroup;

/**
 * Holds a reference to the {@link SharedSdkEventLoopGroup} for a whole test class.
 *
 * <p>Closing a client that uses the default (shared) event loop group shuts the group down when it releases the last
 * reference, and {@code NettyNioAsyncHttpClient#close()} waits out a 2 second quiet period for that. With this reference held,
 * a per-test {@code close()} only decrements the reference count; the group is shut down once, without a quiet period, after
 * the class. Do not use it in tests that assert the shared group's shutdown or reference count.
 *
 * <p>JUnit 5: {@code @RegisterExtension static SharedEventLoopGroupKeepAlive keepAlive = new SharedEventLoopGroupKeepAlive();}
 * <br>JUnit 4: {@code @ClassRule public static SharedEventLoopGroupKeepAlive keepAlive = new SharedEventLoopGroupKeepAlive();}
 */
public final class SharedEventLoopGroupKeepAlive extends ExternalResource implements BeforeAllCallback, AfterAllCallback {
    private SdkEventLoopGroup reference;

    @Override
    protected void before() {
        reference = SharedSdkEventLoopGroup.get();
    }

    @Override
    protected void after() {
        if (reference != null) {
            reference.eventLoopGroup().shutdownGracefully(0, 5, TimeUnit.SECONDS).awaitUninterruptibly();
            reference = null;
        }
    }

    @Override
    public void beforeAll(ExtensionContext context) {
        before();
    }

    @Override
    public void afterAll(ExtensionContext context) {
        after();
    }
}
