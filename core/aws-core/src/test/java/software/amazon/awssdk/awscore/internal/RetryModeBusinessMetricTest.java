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

package software.amazon.awssdk.awscore.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.client.config.AwsClientOption;
import software.amazon.awssdk.awscore.client.http.NoopTestAwsRequest;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.client.handler.ClientExecutionParams;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.core.internal.retry.SdkDefaultRetryStrategy;
import software.amazon.awssdk.core.retry.RetryMode;
import software.amazon.awssdk.core.useragent.BusinessMetricFeatureId;
import software.amazon.awssdk.regions.Region;

/**
 * Tests that {@link AwsExecutionContextBuilder} reads the retry mode business metric from
 * {@link AwsInternalClientOption#RETRY_MODE_BUSINESS_METRIC}, and derives it when the option is absent.
 */
class RetryModeBusinessMetricTest {

    private static SdkClientConfiguration.Builder baseConfig() {
        return SdkClientConfiguration.builder()
                                     .option(SdkClientOption.EXECUTION_INTERCEPTORS, Collections.emptyList())
                                     .option(AwsClientOption.AWS_REGION, Region.US_WEST_2)
                                     .option(AwsClientOption.SIGNING_REGION, Region.US_WEST_2)
                                     .option(SdkClientOption.AUTH_SCHEMES, Collections.emptyMap())
                                     .option(SdkClientOption.EXECUTION_ATTRIBUTES, new ExecutionAttributes())
                                     .option(SdkClientOption.RETRY_STRATEGY,
                                             SdkDefaultRetryStrategy.forRetryMode(RetryMode.STANDARD));
    }

    private static List<String> businessMetrics(SdkClientConfiguration config) {
        ClientExecutionParams<SdkRequest, SdkResponse> params =
            new ClientExecutionParams<SdkRequest, SdkResponse>().withInput(NoopTestAwsRequest.builder().build())
                                                                .withOperationName("TestOperation");
        return AwsExecutionContextBuilder.invokeInterceptorsAndCreateExecutionContext(params, config)
                                         .executionAttributes()
                                         .getAttribute(SdkInternalExecutionAttribute.BUSINESS_METRICS)
                                         .recordedMetrics();
    }

    @Test
    void invokeInterceptors_whenOptionIsPresent_usesItsValue() {
        SdkClientConfiguration config =
            baseConfig().option(AwsInternalClientOption.RETRY_MODE_BUSINESS_METRIC, "from-option").build();

        assertThat(businessMetrics(config)).containsExactly("from-option");
    }

    @Test
    void invokeInterceptors_whenOptionIsEmpty_addsNoRetryModeMetric() {
        SdkClientConfiguration config =
            baseConfig().option(AwsInternalClientOption.RETRY_MODE_BUSINESS_METRIC, "").build();

        assertThat(businessMetrics(config)).isEmpty();
    }

    @Test
    void invokeInterceptors_whenOptionIsAbsent_derivesTheMetricFromTheRetryStrategy() {
        assertThat(businessMetrics(baseConfig().build()))
            .containsExactly(BusinessMetricFeatureId.RETRY_MODE_STANDARD.value());
    }

    @Test
    void retryModeOption_whenRetryStrategyChanges_isDerivedAgain() {
        SdkClientConfiguration config =
            baseConfig().lazyOption(AwsInternalClientOption.RETRY_MODE_BUSINESS_METRIC,
                                    AwsExecutionContextBuilder::resolveRetryModeBusinessMetric)
                        .build();
        assertThat(config.option(AwsInternalClientOption.RETRY_MODE_BUSINESS_METRIC))
            .isEqualTo(BusinessMetricFeatureId.RETRY_MODE_STANDARD.value());

        SdkClientConfiguration changed =
            config.toBuilder()
                  .option(SdkClientOption.RETRY_STRATEGY, SdkDefaultRetryStrategy.forRetryMode(RetryMode.ADAPTIVE_V2))
                  .build();

        assertThat(changed.option(AwsInternalClientOption.RETRY_MODE_BUSINESS_METRIC))
            .isEqualTo(BusinessMetricFeatureId.RETRY_MODE_ADAPTIVE.value());
        assertThat(businessMetrics(changed)).containsExactly(BusinessMetricFeatureId.RETRY_MODE_ADAPTIVE.value());
    }
}
