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

package software.amazon.awssdk.core.interceptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.async.SdkPublisher;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.SdkHttpResponse;
import utils.ValidSdkObjects;

class InterceptorContextTest {

    private static InterceptorContext fullContext() {
        SdkRequest request = ValidSdkObjects.sdkRequest();
        Publisher<ByteBuffer> responsePublisher = SdkPublisher.adapt(AsyncRequestBody.fromString("response"));
        return InterceptorContext.builder()
                                 .request(request)
                                 .httpRequest(ValidSdkObjects.sdkHttpFullRequest().build())
                                 .requestBody(RequestBody.fromString("request"))
                                 .httpResponse(SdkHttpResponse.builder().statusCode(200).build())
                                 .responseBody(new ByteArrayInputStream(new byte[0]))
                                 .response(mock(SdkResponse.class))
                                 .asyncRequestBody(AsyncRequestBody.fromString("async request"))
                                 .responsePublisher(responsePublisher)
                                 .build();
    }

    private static SdkHttpRequest otherHttpRequest() {
        return SdkHttpRequest.builder()
                             .protocol("https")
                             .host("other.example.com")
                             .method(SdkHttpMethod.PUT)
                             .build();
    }

    @Test
    void withHttpRequest_whenCalled_replacesOnlyTheHttpRequest() throws Exception {
        InterceptorContext source = fullContext();
        SdkHttpRequest replacement = otherHttpRequest();

        InterceptorContext result = source.withHttpRequest(replacement);

        assertThat(result.httpRequest()).isSameAs(replacement);
        assertThat(source.httpRequest()).isNotSameAs(replacement);
        for (Field field : InterceptorContext.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.getName().equals("httpRequest")) {
                continue;
            }
            field.setAccessible(true);
            assertThat(field.get(source)).as(field.getName()).isNotNull();
            assertThat(field.get(result)).as(field.getName()).isSameAs(field.get(source));
        }
    }

    @Test
    void withHttpRequest_whenCalled_matchesCopyWithHttpRequest() throws Exception {
        InterceptorContext source = fullContext();
        SdkHttpRequest replacement = otherHttpRequest();

        InterceptorContext viaCopy = source.copy(b -> b.httpRequest(replacement));
        InterceptorContext viaWith = source.withHttpRequest(replacement);

        for (Field field : InterceptorContext.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            field.setAccessible(true);
            assertThat(field.get(viaWith)).as(field.getName()).isSameAs(field.get(viaCopy));
        }
    }

    @Test
    void withHttpRequest_whenOptionalFieldsAreEmpty_keepsThemEmpty() {
        InterceptorContext source = InterceptorContext.builder().request(ValidSdkObjects.sdkRequest()).build();

        InterceptorContext result = source.withHttpRequest(otherHttpRequest());

        assertThat(result.request()).isSameAs(source.request());
        assertThat(result.requestBody()).isEmpty();
        assertThat(result.responseBody()).isEmpty();
        assertThat(result.asyncRequestBody()).isEmpty();
        assertThat(result.responsePublisher()).isEmpty();
        assertThat(result.httpResponse()).isNull();
        assertThat(result.response()).isNull();
    }
}
