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

package software.amazon.awssdk.testutils.service;

import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestPlan;
import software.amazon.awssdk.annotations.SdkTestInternalApi;
import software.amazon.awssdk.core.internal.util.ClassLoaderHelper;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;

/**
 * Keeps the Netty client's shared event loop group alive for the whole test JVM. Registered through
 * {@code META-INF/services/org.junit.platform.launcher.TestExecutionListener}, so it runs in every module with
 * service-test-utils on its test class path.
 * <p>
 * A Netty client built without an explicit event loop group takes a reference on a JVM-wide shared group. When
 * {@code close()} releases the last reference, it shuts the group down with a 2 second quiet period and waits for it. Tests
 * that create and close a default async client per test therefore paid about 2 seconds per test, unless some earlier test
 * in the same JVM happened to leak a client. That made test times depend on which classes ran first in a fork. This
 * listener creates one Netty client when the first test plan starts and holds it, so that reference is never the last
 * one and every other {@code close()} returns without the quiet period.
 * <p>
 * The client is never closed: surefire may execute one test plan per test class in a reused fork, so closing it when a
 * plan finishes would bring the 2 second wait back once per class. Netty's event loop threads are daemon threads, so the
 * open group does not keep the JVM alive. Netty is loaded reflectively, so this does nothing in modules without
 * netty-nio-client on the test class path and service-test-utils does not depend on it.
 * <p>
 * Consequence: a test that needs to observe the shared event loop group shutting down cannot live in a module that has
 * service-test-utils on its test class path.
 * <p>
 * Where it runs: the surefire JVMs of every module with service-test-utils on its test class path (service modules,
 * codegen-generated-classes-test, protocol-tests, aws-crt-client and others), and the failsafe JVMs that run those
 * modules' integration tests ({@code src/it}). It is deactivated in test/stability-tests through that module's
 * {@code junit-platform.properties}: StabilityTestRunner fails when the peak thread count exceeds 90, and the held group
 * keeps event loop threads started by earlier tests alive. To turn it off elsewhere, set the JUnit Platform configuration
 * parameter {@code junit.platform.execution.listeners.deactivate} to this class's fully qualified name, in
 * {@code junit-platform.properties} or as a system property of the test JVM.
 */
public class SharedNettyEventLoopKeepAliveListener implements TestExecutionListener {
    private static final String NETTY_CLIENT = "software.amazon.awssdk.http.nio.netty.NettyNioAsyncHttpClient";

    private static boolean attempted;
    private static SdkAsyncHttpClient keepAlive;

    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
        startKeepAlive();
    }

    private static synchronized void startKeepAlive() {
        if (attempted) {
            return;
        }
        attempted = true;
        try {
            Class<?> nettyClient = ClassLoaderHelper.loadClass(NETTY_CLIENT, false, SharedNettyEventLoopKeepAliveListener.class);
            keepAlive = (SdkAsyncHttpClient) nettyClient.getMethod("create").invoke(null);
        } catch (ReflectiveOperationException | LinkageError e) {
            // Netty is not on this module's test class path (or cannot be loaded): there is no shared group to keep alive.
            keepAlive = null;
        }
    }

    @SdkTestInternalApi
    static synchronized boolean keepAliveActive() {
        return keepAlive != null;
    }
}
