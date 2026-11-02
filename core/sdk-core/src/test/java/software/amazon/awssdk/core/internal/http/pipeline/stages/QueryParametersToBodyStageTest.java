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
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.Protocol;
import software.amazon.awssdk.core.SdkProtocolMetadata;
import software.amazon.awssdk.core.http.ExecutionContext;
import software.amazon.awssdk.core.http.NoopTestRequest;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.core.internal.http.RequestExecutionContext;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.utils.IoUtils;

public class QueryParametersToBodyStageTest {
    public static final URI HTTP_LOCALHOST = URI.create("http://localhost:8080");
    private QueryParametersToBodyStage stage;
    private SdkHttpFullRequest.Builder requestBuilder;

    @BeforeEach
    public void setup() {
        stage = new QueryParametersToBodyStage();
        requestBuilder = SdkHttpFullRequest.builder()
                                           .protocol(Protocol.HTTPS.toString())
                                           .method(SdkHttpMethod.POST)
                                           .putRawQueryParameter("key", singletonList("value"))
                                           .uri(HTTP_LOCALHOST);
    }

    private void verifyParametersMovedToBody(SdkHttpFullRequest output) throws Exception {
        assertThat(output.rawQueryParameters()).hasSize(0);
        assertThat(output.headers())
            .containsEntry("Content-Length", singletonList("9"))
            .containsEntry("Content-Type", singletonList("application/x-www-form-urlencoded; charset=utf-8"));
        assertThat(output.contentStreamProvider()).isNotEmpty();
        String bodyContent = new String(IoUtils.toByteArray(output.contentStreamProvider().get().newStream()));
        assertThat(bodyContent).isEqualTo("key=value");

    }

    private void verifyParametersUnaltered(SdkHttpFullRequest output, int numOfParams) {
        assertThat(output.rawQueryParameters()).hasSize(numOfParams);
        assertThat(output.headers()).isEmpty();
    }

    @Test
    public void postRequestWithNoBody_queryProtocol_parametersAreMovedToTheBody() throws Exception {
        RequestExecutionContext requestExecutionContext = createRequestExecutionContext("query");
        SdkHttpFullRequest output = stage.execute(requestBuilder, requestExecutionContext).build();

        verifyParametersMovedToBody(output);
    }

    @Test
    public void postRequestWithNoBody_ec2Protocol_parametersAreMovedToTheBody() throws Exception {
        RequestExecutionContext requestExecutionContext = createRequestExecutionContext("ec2");
        SdkHttpFullRequest output = stage.execute(requestBuilder, requestExecutionContext).build();

        verifyParametersMovedToBody(output);
    }

    @Test
    public void postRequestWithNoBody_nonQueryProtocol_isUnaltered() throws Exception {
        RequestExecutionContext requestExecutionContext = createRequestExecutionContext("json");
        SdkHttpFullRequest output = stage.execute(requestBuilder, requestExecutionContext).build();

        int numOfParams = 1;
        verifyParametersUnaltered(output, numOfParams);
        assertThat(output.contentStreamProvider()).isEmpty();
    }

    @Test
    public void nonPostRequestsWithNoBodyAreUnaltered() {
        Stream.of(SdkHttpMethod.values())
              .filter(m -> !m.equals(SdkHttpMethod.POST))
              .forEach(method -> {
                  try {
                      nonPostRequestsUnaltered(method);
                  } catch (Exception e) {
                      fail("Exception thrown during stage execution");
                  }
              });
    }

    @Test
    public void postWithContentIsUnaltered() throws Exception {
        byte[] contentBytes = "hello".getBytes(StandardCharsets.UTF_8);
        ContentStreamProvider contentProvider = () -> new ByteArrayInputStream(contentBytes);

        requestBuilder = requestBuilder.contentStreamProvider(contentProvider);
        RequestExecutionContext requestExecutionContext = createRequestExecutionContext("query");
        SdkHttpFullRequest output = stage.execute(requestBuilder, requestExecutionContext).build();

        int numOfParams = 1;
        verifyParametersUnaltered(output, numOfParams);
        assertThat(IoUtils.toByteArray(output.contentStreamProvider().get().newStream())).isEqualTo(contentBytes);
    }

    @Test
    public void postWithFormBody_queryProtocol_parametersAreAppendedToTheBody() throws Exception {
        SdkHttpFullRequest output = executeWithBody("query", "application/x-www-form-urlencoded; charset=utf-8",
                                                    "Action=Op&Version=1");

        verifyParametersAppendedToBody(output, "Action=Op&Version=1&key=value",
                                       "application/x-www-form-urlencoded; charset=utf-8");
    }

    @Test
    public void postWithFormBody_ec2Protocol_contentTypeIsMatchedIgnoringCase() throws Exception {
        SdkHttpFullRequest output = executeWithBody("ec2", "Application/X-WWW-Form-Urlencoded", "Action=Op");

        verifyParametersAppendedToBody(output, "Action=Op&key=value", "Application/X-WWW-Form-Urlencoded");
    }

    @Test
    public void postWithEmptyFormBody_parametersBecomeTheBodyWithoutSeparator() throws Exception {
        SdkHttpFullRequest output = executeWithBody("query", "application/x-www-form-urlencoded", "");

        verifyParametersAppendedToBody(output, "key=value", "application/x-www-form-urlencoded");
    }

    @Test
    public void postWithStreamOnlyFormBody_parametersAreAppendedToTheBody() throws Exception {
        byte[] contentBytes = "Action=Op".getBytes(StandardCharsets.UTF_8);
        requestBuilder.contentStreamProvider(() -> new ByteArrayInputStream(contentBytes))
                      .putHeader("Content-Type", "application/x-www-form-urlencoded");

        SdkHttpFullRequest output = stage.execute(requestBuilder, createRequestExecutionContext("query")).build();

        verifyParametersAppendedToBody(output, "Action=Op&key=value", "application/x-www-form-urlencoded");
    }

    @Test
    public void postWithJsonBody_queryProtocol_isUnaltered() throws Exception {
        SdkHttpFullRequest output = executeWithBody("query", "application/json", "{}");

        assertThat(output.rawQueryParameters()).hasSize(1);
        assertThat(output.firstMatchingHeader("Content-Length")).isEmpty();
        assertThat(IoUtils.toByteArray(output.contentStreamProvider().get().newStream()))
            .isEqualTo("{}".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void getWithFormBody_isUnaltered() throws Exception {
        requestBuilder.method(SdkHttpMethod.GET);

        SdkHttpFullRequest output = executeWithBody("query", "application/x-www-form-urlencoded", "Action=Op");

        verifyFormBodyUnaltered(output);
    }

    @Test
    public void postWithFormBody_nonQueryProtocol_isUnaltered() throws Exception {
        SdkHttpFullRequest output = executeWithBody("json", "application/x-www-form-urlencoded", "Action=Op");

        verifyFormBodyUnaltered(output);
    }

    private SdkHttpFullRequest executeWithBody(String serviceProtocol, String contentType, String body) throws Exception {
        requestBuilder.contentStreamProvider(ContentStreamProvider.fromByteArray(body.getBytes(StandardCharsets.UTF_8)))
                      .putHeader("Content-Type", contentType);
        return stage.execute(requestBuilder, createRequestExecutionContext(serviceProtocol)).build();
    }

    private void verifyParametersAppendedToBody(SdkHttpFullRequest output, String expectedBody, String expectedContentType)
            throws Exception {
        byte[] expectedBytes = expectedBody.getBytes(StandardCharsets.UTF_8);
        assertThat(output.rawQueryParameters()).isEmpty();
        assertThat(output.headers())
            .containsEntry("Content-Length", singletonList(String.valueOf(expectedBytes.length)))
            .containsEntry("Content-Type", singletonList(expectedContentType));
        assertThat(IoUtils.toByteArray(output.contentStreamProvider().get().newStream())).isEqualTo(expectedBytes);
    }

    private void verifyFormBodyUnaltered(SdkHttpFullRequest output) throws Exception {
        assertThat(output.rawQueryParameters()).hasSize(1);
        assertThat(output.firstMatchingHeader("Content-Length")).isEmpty();
        assertThat(IoUtils.toByteArray(output.contentStreamProvider().get().newStream()))
            .isEqualTo("Action=Op".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void onlyAlterRequestsIfParamsArePresent() throws Exception {
        requestBuilder = requestBuilder.clearQueryParameters();
        RequestExecutionContext requestExecutionContext = createRequestExecutionContext("query");
        SdkHttpFullRequest output = stage.execute(requestBuilder, requestExecutionContext).build();

        int numOfParams = 0;
        verifyParametersUnaltered(output, numOfParams);
        assertThat(output.contentStreamProvider()).isEmpty();
    }

    private void nonPostRequestsUnaltered(SdkHttpMethod method) throws Exception {
        requestBuilder = requestBuilder.method(method);
        RequestExecutionContext requestExecutionContext = createRequestExecutionContext("query");
        SdkHttpFullRequest output = stage.execute(requestBuilder, requestExecutionContext).build();

        int numOfParams = 1;
        verifyParametersUnaltered(output, numOfParams);
        assertThat(output.contentStreamProvider()).isEmpty();
    }

    private RequestExecutionContext createRequestExecutionContext(String serviceProtocol) {
        ExecutionAttributes executionAttributes = ExecutionAttributes.builder()
                                                                     .put(SdkInternalExecutionAttribute.PROTOCOL_METADATA,
                                                                          new TestProtocolMetadata(serviceProtocol))
                                                                     .build();
        ExecutionContext executionContext = ExecutionContext.builder()
                                                            .executionAttributes(executionAttributes)
                                                            .build();
        return RequestExecutionContext.builder()
                                      .originalRequest(NoopTestRequest.builder().build())
                                      .executionContext(executionContext)
                                      .build();
    }

    private final class TestProtocolMetadata implements SdkProtocolMetadata {

        private String serviceProtocol;

        TestProtocolMetadata(String serviceProtocol) {
            this.serviceProtocol = serviceProtocol;
        }

        @Override
        public String serviceProtocol() {
            return serviceProtocol;
        }
    }
}
