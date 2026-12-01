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

package software.amazon.awssdk.core.internal.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;

class PipelineCacheTest {
    private SdkClientConfiguration clientConfiguration;
    private HttpClientDependencies clientDependencies;
    private AtomicInteger builds;
    /**
     * The "pipeline" each build returns is the dependencies it was built over, so tests can check them.
     */
    private PipelineCache<HttpClientDependencies> cache;

    @BeforeEach
    void setUp() {
        clientConfiguration = configuration("client");
        clientDependencies = HttpClientDependencies.builder().clientConfiguration(clientConfiguration).build();
        builds = new AtomicInteger();
        cache = new PipelineCache<>(clientDependencies, dependencies -> {
            builds.incrementAndGet();
            return dependencies;
        });
    }

    @Test
    void forConfiguration_sameInstanceTwice_buildsOnceOverACopyOfTheClientDependencies() {
        SdkClientConfiguration perCall = configuration("per-call");

        HttpClientDependencies first = cache.forConfiguration(perCall);
        HttpClientDependencies second = cache.forConfiguration(perCall);

        assertThat(second).isSameAs(first);
        assertThat(builds.get()).isEqualTo(1);
        assertThat(first).isNotSameAs(clientDependencies);
        assertThat(first.clientConfiguration()).isSameAs(perCall);
        assertThat(first.clockSkewAdjuster()).isSameAs(clientDependencies.clockSkewAdjuster());
    }

    @Test
    void forConfiguration_clientConfiguration_buildsOverTheClientDependencies() {
        assertThat(cache.forConfiguration(clientConfiguration)).isSameAs(clientDependencies);
    }

    @Test
    void forConfiguration_equalButDistinctInstances_buildsForEach() {
        SdkClientConfiguration a = configuration("same");
        SdkClientConfiguration b = configuration("same");

        HttpClientDependencies forA = cache.forConfiguration(a);
        HttpClientDependencies forB = cache.forConfiguration(b);

        assertThat(forB).isNotSameAs(forA);
        assertThat(forA.clientConfiguration()).isSameAs(a);
        assertThat(forB.clientConfiguration()).isSameAs(b);
        assertThat(builds.get()).isEqualTo(2);
    }

    @Test
    void forDependencies_calledTwice_buildsEachTimeOverTheSuppliedDependencies() {
        HttpClientDependencies supplied =
            HttpClientDependencies.builder().clientConfiguration(configuration("supplied")).build();

        assertThat(cache.forDependencies(supplied)).isSameAs(supplied);
        assertThat(cache.forDependencies(supplied)).isSameAs(supplied);
        assertThat(builds.get()).isEqualTo(2);
    }

    private static SdkClientConfiguration configuration(String serviceName) {
        return SdkClientConfiguration.builder().option(SdkClientOption.SERVICE_NAME, serviceName).build();
    }
}
