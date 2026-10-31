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

package software.amazon.awssdk.benchmark.marshaller.dynamodb;

import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.runtime.transform.Marshaller;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.protocols.core.OperationInfo;
import software.amazon.awssdk.protocols.core.ProtocolMarshaller;
import software.amazon.awssdk.protocols.json.BaseAwsJsonProtocolFactory;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.utils.Validate;

/**
 * The DynamoDB {@code PutItem} request marshaller that codegen generates for a service on the generated marshallers
 * (a copy of the generated {@code services.dynamodb.transform.PutItemRequestMarshaller}). DynamoDB uses schema-based
 * serialization, so its module no longer contains that class; the benchmarks keep measuring the generated JSON
 * marshaller with this copy.
 */
public final class LegacyPutItemRequestMarshaller implements Marshaller<PutItemRequest> {
    private static final OperationInfo SDK_OPERATION_BINDING = OperationInfo.builder()
                                                                            .requestUri("/")
                                                                            .httpMethod(SdkHttpMethod.POST)
                                                                            .hasExplicitPayloadMember(false)
                                                                            .hasImplicitPayloadMembers(true)
                                                                            .hasPayloadMembers(true)
                                                                            .operationIdentifier("DynamoDB_20120810.PutItem")
                                                                            .build();

    private final BaseAwsJsonProtocolFactory protocolFactory;

    public LegacyPutItemRequestMarshaller(BaseAwsJsonProtocolFactory protocolFactory) {
        this.protocolFactory = protocolFactory;
    }

    @Override
    public SdkHttpFullRequest marshall(PutItemRequest putItemRequest) {
        Validate.paramNotNull(putItemRequest, "putItemRequest");
        try {
            ProtocolMarshaller<SdkHttpFullRequest> protocolMarshaller =
                protocolFactory.createProtocolMarshaller(SDK_OPERATION_BINDING);
            return protocolMarshaller.marshall(putItemRequest);
        } catch (Exception e) {
            throw SdkClientException.builder()
                                    .message("Unable to marshall request to JSON: " + e.getMessage())
                                    .cause(e)
                                    .build();
        }
    }
}
