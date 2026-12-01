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

package software.amazon.awssdk.core.internal.useragent;

import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.core.client.config.SdkAdvancedClientOption.USER_AGENT_PREFIX;
import static software.amazon.awssdk.core.client.config.SdkAdvancedClientOption.USER_AGENT_SUFFIX;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.ApiName;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.SdkRequestOverrideConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.http.ExecutionContext;
import software.amazon.awssdk.core.http.NoopTestRequest;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.InterceptorContext;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.core.internal.http.HttpClientDependencies;
import software.amazon.awssdk.core.internal.http.RequestExecutionContext;
import software.amazon.awssdk.core.internal.http.pipeline.stages.ApplyUserAgentStage;
import software.amazon.awssdk.core.useragent.AdditionalMetadata;
import software.amazon.awssdk.core.useragent.BusinessMetricCollection;
import software.amazon.awssdk.http.SdkHttpFullRequest;

class UserAgentHeaderCacheTest {
    private static final String CLIENT_USER_AGENT = "aws-sdk-java/2.x test";

    @Test
    void forConfiguration_whenSameInstance_returnsTheRetainedSnapshot() {
        UserAgentHeaderCache cache = new UserAgentHeaderCache();
        SdkClientConfiguration config = config(null, null);

        UserAgentHeaderCache.Snapshot first = cache.forConfiguration(config);

        assertThat(cache.forConfiguration(config)).isSameAs(first);
        assertThat(cache.forConfiguration(config(null, null))).isNotSameAs(first);
    }

    @Test
    void forConfiguration_whenEveryCallMisses_stopsRetainingAfterTheMissLimit() {
        UserAgentHeaderCache cache = new UserAgentHeaderCache();
        for (int i = 0; i < UserAgentHeaderCache.MAX_CONSECUTIVE_MISSES; i++) {
            cache.forConfiguration(config(null, null));
        }
        SdkClientConfiguration ninth = config(null, null);

        UserAgentHeaderCache.Snapshot first = cache.forConfiguration(ninth);

        assertThat(cache.forConfiguration(ninth)).isNotSameAs(first);
    }

    @Test
    void snapshot_whenConfigured_holdsTrimmedPrefixAndSuffix() {
        UserAgentHeaderCache.Snapshot snapshot =
            new UserAgentHeaderCache().forConfiguration(config("  my-prefix ", " my-suffix  "));

        assertThat(snapshot.prefix()).isEqualTo("my-prefix " + CLIENT_USER_AGENT);
        assertThat(snapshot.suffix()).isEqualTo("my-suffix");
        assertThat(snapshot.userAgentInAdditionalHeaders()).isFalse();
    }

    @Test
    void headerValue_whenListsEqualTheRetainedOnes_returnsTheRetainedValue() {
        UserAgentHeaderCache.Snapshot snapshot = new UserAgentHeaderCache().forConfiguration(config(null, null));
        List<String> metrics = new ArrayList<>(Arrays.asList("A", "B"));
        List<AdditionalMetadata> metadata = new ArrayList<>(Collections.singletonList(metadata("rb", "s")));
        snapshot.retainHeaderValue(metrics, metadata, "value");
        metrics.add("C");

        assertThat(snapshot.headerValue(Arrays.asList("A", "B"), Collections.singletonList(metadata("rb", "s"))))
            .isEqualTo("value");
        assertThat(snapshot.headerValue(metrics, metadata)).isNull();
        assertThat(snapshot.headerValue(Arrays.asList("A", "B"), null)).isNull();
    }

    @Test
    void execute_whenMetricsMatchThePreviousCall_reusesTheHeaderValue() throws Exception {
        ApplyUserAgentStage stage = new ApplyUserAgentStage(dependencies(config(null, null)));

        String first = userAgent(stage, attributes("A"), request(null));
        String second = userAgent(stage, attributes("A"), request(null));

        assertThat(first).isEqualTo(CLIENT_USER_AGENT + " m/A");
        assertThat(second).isSameAs(first);
    }

    @Test
    void execute_whenMetricsDiffer_buildsANewHeaderValue() throws Exception {
        ApplyUserAgentStage stage = new ApplyUserAgentStage(dependencies(config(null, null)));

        userAgent(stage, attributes("A"), request(null));

        assertThat(userAgent(stage, attributes("B"), request(null))).isEqualTo(CLIENT_USER_AGENT + " m/B");
        assertThat(userAgent(stage, attributes(), request(null))).isEqualTo(CLIENT_USER_AGENT);
    }

    @Test
    void execute_whenMetadataDiffers_buildsANewHeaderValue() throws Exception {
        ApplyUserAgentStage stage = new ApplyUserAgentStage(dependencies(config(null, null)));
        ExecutionAttributes withMetadata = attributes("A").putAttribute(
            SdkInternalExecutionAttribute.USER_AGENT_METADATA,
            new ArrayList<>(Collections.singletonList(metadata("rb", "s"))));

        userAgent(stage, attributes("A"), request(null));

        assertThat(userAgent(stage, withMetadata, request(null))).isEqualTo(CLIENT_USER_AGENT + " md/rb#s m/A");
    }

    @Test
    void execute_whenRequestHasApiNames_includesThemAndDoesNotReuseTheValue() throws Exception {
        ApplyUserAgentStage stage = new ApplyUserAgentStage(dependencies(config(null, null)));
        String plain = userAgent(stage, attributes("A"), request(null));

        String withApiName = userAgent(stage, attributes("A"),
                                       request(ApiName.builder().name("myLib").version("1.0").build()));

        assertThat(withApiName).isEqualTo(CLIENT_USER_AGENT + " m/A myLib/1.0");
        assertThat(userAgent(stage, attributes("A"), request(null))).isSameAs(plain);
    }

    @Test
    void execute_whenSdkMetricsApiNameIsPresent_reusesOnlyForTheSameMetrics() throws Exception {
        ApplyUserAgentStage stage = new ApplyUserAgentStage(dependencies(config(null, null)));
        ApiName sdkMetric = ApiName.builder().name(ApplyUserAgentStage.SDK_METRICS).version("B").build();

        userAgent(stage, attributes("A"), request(null));

        assertThat(userAgent(stage, attributes("A"), request(sdkMetric))).isEqualTo(CLIENT_USER_AGENT + " m/A,B");
    }

    @Test
    void execute_whenDependenciesAreCopiedWithAnotherConfiguration_usesThatConfiguration() throws Exception {
        HttpClientDependencies dependencies = dependencies(config(null, null));
        HttpClientDependencies requestDependencies =
            dependencies.toBuilder().clientConfiguration(config(null, "plugin-suffix")).build();

        String client = userAgent(new ApplyUserAgentStage(dependencies), attributes("A"), request(null));
        String perRequest = userAgent(new ApplyUserAgentStage(requestDependencies), attributes("A"), request(null));

        assertThat(client).isEqualTo(CLIENT_USER_AGENT + " m/A");
        assertThat(perRequest).isEqualTo(CLIENT_USER_AGENT + " m/A plugin-suffix");
        assertThat(requestDependencies.userAgentHeaderCache()).isSameAs(dependencies.userAgentHeaderCache());
    }

    private static SdkClientConfiguration config(String prefix, String suffix) {
        return SdkClientConfiguration.builder()
                                     .option(SdkClientOption.CLIENT_USER_AGENT, CLIENT_USER_AGENT)
                                     .option(USER_AGENT_PREFIX, prefix)
                                     .option(USER_AGENT_SUFFIX, suffix)
                                     .build();
    }

    private static HttpClientDependencies dependencies(SdkClientConfiguration config) {
        return HttpClientDependencies.builder().clientConfiguration(config).build();
    }

    private static AdditionalMetadata metadata(String name, String value) {
        return AdditionalMetadata.builder().name(name).value(value).build();
    }

    private static ExecutionAttributes attributes(String... metrics) {
        BusinessMetricCollection collection = new BusinessMetricCollection();
        for (String metric : metrics) {
            collection.addMetric(metric);
        }
        return new ExecutionAttributes().putAttribute(SdkInternalExecutionAttribute.BUSINESS_METRICS, collection);
    }

    private static SdkRequest request(ApiName apiName) {
        SdkRequestOverrideConfiguration override =
            apiName == null ? null : SdkRequestOverrideConfiguration.builder().addApiName(apiName).build();
        return NoopTestRequest.builder().overrideConfiguration(override).build();
    }

    private static String userAgent(ApplyUserAgentStage stage, ExecutionAttributes attributes, SdkRequest request)
        throws Exception {
        ExecutionContext executionContext =
            ExecutionContext.builder()
                            .interceptorContext(InterceptorContext.builder().request(request).build())
                            .executionAttributes(attributes)
                            .build();
        RequestExecutionContext context = RequestExecutionContext.builder()
                                                                 .executionContext(executionContext)
                                                                 .originalRequest(request)
                                                                 .build();
        return stage.execute(SdkHttpFullRequest.builder(), context).headers().get(ApplyUserAgentStage.HEADER_USER_AGENT).get(0);
    }
}
