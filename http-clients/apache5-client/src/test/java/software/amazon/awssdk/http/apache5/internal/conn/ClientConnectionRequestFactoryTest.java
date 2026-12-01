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

package software.amazon.awssdk.http.apache5.internal.conn;

import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.http.apache5.internal.conn.ClientConnectionRequestFactory.THREAD_LOCAL_REQUEST_METRIC_COLLECTOR;

import org.apache.hc.client5.http.io.ConnectionEndpoint;
import org.apache.hc.client5.http.io.LeaseRequest;
import org.apache.hc.core5.util.Timeout;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.http.HttpMetric;
import software.amazon.awssdk.metrics.MetricCollector;
import software.amazon.awssdk.metrics.NoOpMetricCollector;

class ClientConnectionRequestFactoryTest {

    @AfterEach
    void removeCollector() {
        THREAD_LOCAL_REQUEST_METRIC_COLLECTOR.remove();
    }

    @Test
    void get_whenRealCollector_reportsConcurrencyAcquireDuration() throws Exception {
        MetricCollector collector = MetricCollector.create("HttpClient");
        THREAD_LOCAL_REQUEST_METRIC_COLLECTOR.set(collector);

        ClientConnectionRequestFactory.wrap(new FixedLeaseRequest()).get(Timeout.ofSeconds(1));

        assertThat(collector.collect().metricValues(HttpMetric.CONCURRENCY_ACQUIRE_DURATION)).hasSize(1);
    }

    @Test
    void get_whenNoOpCollector_returnsDelegateEndpoint() throws Exception {
        THREAD_LOCAL_REQUEST_METRIC_COLLECTOR.set(NoOpMetricCollector.create());
        FixedLeaseRequest delegate = new FixedLeaseRequest();

        ConnectionEndpoint endpoint = ClientConnectionRequestFactory.wrap(delegate).get(Timeout.ofSeconds(1));

        assertThat(endpoint).isNull();
        assertThat(delegate.calls).isEqualTo(1);
    }

    @Test
    void get_whenNoCollector_returnsDelegateEndpoint() throws Exception {
        FixedLeaseRequest delegate = new FixedLeaseRequest();

        ConnectionEndpoint endpoint = ClientConnectionRequestFactory.wrap(delegate).get(Timeout.ofSeconds(1));

        assertThat(endpoint).isNull();
        assertThat(delegate.calls).isEqualTo(1);
    }

    private static final class FixedLeaseRequest implements LeaseRequest {
        private int calls;

        @Override
        public ConnectionEndpoint get(Timeout timeout) {
            calls++;
            return null;
        }

        @Override
        public boolean cancel() {
            return false;
        }
    }
}
