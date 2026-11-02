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

package software.amazon.awssdk.core.internal.http.pipeline.stages;

import static java.util.Collections.singletonList;
import static software.amazon.awssdk.utils.StringUtils.lowerCase;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.core.SdkProtocolMetadata;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.core.internal.http.RequestExecutionContext;
import software.amazon.awssdk.core.internal.http.pipeline.MutableRequestToRequestPipeline;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.utils.BinaryUtils;
import software.amazon.awssdk.utils.IoUtils;
import software.amazon.awssdk.utils.StringUtils;

/**
 * Moves the query parameters of a POST request of a query or EC2 protocol service into the request body:
 * <ul>
 *     <li>When the request has no body, the query parameters become an {@code application/x-www-form-urlencoded}
 *     body.</li>
 *     <li>When the request already has an {@code application/x-www-form-urlencoded} body, the query parameters are
 *     appended to it, so parameters added after marshalling (for example by an interceptor) are sent in the form.</li>
 * </ul>
 * Requests without query parameters, and requests with any other body, are unchanged.
 */
@SdkInternalApi
public class QueryParametersToBodyStage implements MutableRequestToRequestPipeline {

    private static final String FORM_CONTENT_TYPE = "application/x-www-form-urlencoded";
    private static final String DEFAULT_CONTENT_TYPE = "application/x-www-form-urlencoded; charset=" +
                                                       lowerCase(StandardCharsets.UTF_8.toString());

    @Override
    public SdkHttpFullRequest.Builder execute(SdkHttpFullRequest.Builder request, RequestExecutionContext context)
            throws Exception {

        if (shouldPutParamsInBody(request.build(), context)) {
            return changeQueryParametersToFormData(request.build()).toBuilder();
        }
        if (shouldAppendParamsToFormBody(request, context)) {
            return appendQueryParametersToFormBody(request.build()).toBuilder();
        }
        return request;
    }

    private boolean shouldPutParamsInBody(SdkHttpFullRequest request, RequestExecutionContext context) {
        return isQueryProtocol(context) &&
               request.method() == SdkHttpMethod.POST &&
               !request.contentStreamProvider().isPresent() &&
               request.numRawQueryParameters() > 0;
    }

    private boolean shouldAppendParamsToFormBody(SdkHttpFullRequest.Builder request, RequestExecutionContext context) {
        return request.method() == SdkHttpMethod.POST &&
               request.contentStreamProvider() != null &&
               request.numRawQueryParameters() > 0 &&
               isFormContentType(request.firstMatchingHeader("Content-Type").orElse("")) &&
               isQueryProtocol(context);
    }

    private static boolean isFormContentType(String contentType) {
        return StringUtils.startsWithIgnoreCase(contentType, FORM_CONTENT_TYPE);
    }

    private static boolean isQueryProtocol(RequestExecutionContext context) {
        SdkProtocolMetadata protocolMetadata =
            context.executionAttributes().getAttribute(SdkInternalExecutionAttribute.PROTOCOL_METADATA);
        if (protocolMetadata == null) {
            return false;
        }
        String protocol = protocolMetadata.serviceProtocol();
        return "query".equalsIgnoreCase(protocol) || "ec2".equalsIgnoreCase(protocol);
    }

    private SdkHttpFullRequest appendQueryParametersToFormBody(SdkHttpFullRequest request) throws IOException {
        byte[] body = bodyBytes(request.contentStreamProvider().get());
        byte[] params = request.encodedQueryParametersAsFormData().orElse("")
                               .getBytes(StandardCharsets.UTF_8);
        int separatorLength = body.length == 0 ? 0 : 1;
        byte[] form = Arrays.copyOf(body, body.length + separatorLength + params.length);
        if (separatorLength == 1) {
            form[body.length] = '&';
        }
        System.arraycopy(params, 0, form, body.length + separatorLength, params.length);

        return request.toBuilder().clearQueryParameters()
                      .contentStreamProvider(ContentStreamProvider.fromByteArrayUnsafe(form))
                      .putHeader("Content-Length", singletonList(String.valueOf(form.length)))
                      .build();
    }

    private static byte[] bodyBytes(ContentStreamProvider provider) throws IOException {
        ByteBuffer buffer = provider.contentAsByteBufferOrNull();
        if (buffer != null) {
            return BinaryUtils.copyBytesFrom(buffer);
        }
        try (InputStream stream = provider.newStream()) {
            return IoUtils.toByteArray(stream);
        }
    }

    private SdkHttpFullRequest changeQueryParametersToFormData(SdkHttpFullRequest request) {
        byte[] params = request.encodedQueryParametersAsFormData().orElse("")
                             .getBytes(StandardCharsets.UTF_8);

        return request.toBuilder().clearQueryParameters()
                    .contentStreamProvider(() -> new ByteArrayInputStream(params))
                    .putHeader("Content-Length", singletonList(String.valueOf(params.length)))
                    .putHeader("Content-Type", singletonList(DEFAULT_CONTENT_TYPE))
                    .build();
    }
}
