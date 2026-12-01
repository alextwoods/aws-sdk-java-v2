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

import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.auth.signer.AwsSignerExecutionAttribute;
import software.amazon.awssdk.core.SelectedAuthScheme;
import software.amazon.awssdk.core.client.config.ClientOption;
import software.amazon.awssdk.core.internal.interceptor.ExecutionAttributesTemplate;

/**
 * Client options that the AWS request pipeline computes once per client configuration and reads on every call. They are
 * not part of any public or protected configuration surface.
 */
@SdkInternalApi
public final class AwsInternalClientOption<T> extends ClientOption<T> {

    /**
     * The {@link SelectedAuthScheme} that writing the client's {@link AwsSignerExecutionAttribute#SERVICE_SIGNING_NAME}
     * and then its {@link AwsSignerExecutionAttribute#SIGNING_REGION} produces on execution attributes that hold no auth
     * scheme.
     * <p>
     * Both attributes are mapped onto an {@code "unset"} auth scheme, and both values are client constants, so the
     * result is the same on every call. The client builder derives it from the client configuration, and
     * {@link AwsExecutionContextBuilder} installs it when a call's execution attributes hold no auth scheme yet.
     */
    public static final AwsInternalClientOption<SelectedAuthScheme<?>> PLACEHOLDER_AUTH_SCHEME =
        new AwsInternalClientOption<>(new UnsafeValueType(SelectedAuthScheme.class));

    /**
     * The execution attributes that {@link AwsExecutionContextBuilder} seeds on every call and that depend only on the
     * client configuration (region, service name, endpoint and auth scheme settings, checksum preferences and the like),
     * captured once. The client builder derives it with
     * {@link AwsExecutionContextBuilder#clientConstantExecutionAttributes}, so a configuration change to any option it
     * reads derives a new one.
     */
    public static final AwsInternalClientOption<ExecutionAttributesTemplate> CLIENT_EXECUTION_ATTRIBUTES =
        new AwsInternalClientOption<>(new UnsafeValueType(ExecutionAttributesTemplate.class));

    /**
     * The retry mode business metric that {@code BusinessMetricsUtils.resolveRetryMode} derives from the client's retry
     * policy and retry strategy, or the empty string if they map to none.
     */
    public static final AwsInternalClientOption<String> RETRY_MODE_BUSINESS_METRIC =
        new AwsInternalClientOption<>(new UnsafeValueType(String.class));

    private AwsInternalClientOption(UnsafeValueType unsafeValueType) {
        super(unsafeValueType);
    }
}
