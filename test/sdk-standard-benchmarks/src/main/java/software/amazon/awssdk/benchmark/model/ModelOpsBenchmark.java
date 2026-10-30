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

package software.amazon.awssdk.benchmark.model;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;
import software.amazon.awssdk.benchmark.serde.BenchmarkTestCaseLoader;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.core.SdkPojo;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.protocol.reflect.ShapeModelReflector;
import software.amazon.awssdk.protocols.core.OperationInfo;
import software.amazon.awssdk.protocols.json.AwsJsonProtocol;
import software.amazon.awssdk.protocols.json.AwsJsonProtocolMetadata;
import software.amazon.awssdk.protocols.json.internal.AwsStructuredPlainJsonFactory;
import software.amazon.awssdk.protocols.json.internal.marshall.JsonProtocolMarshallerBuilder;
import software.amazon.awssdk.protocols.json.internal.unmarshall.JsonProtocolUnmarshaller;
import software.amazon.awssdk.protocols.query.internal.marshall.QueryProtocolMarshaller;
import software.amazon.awssdk.services.jsonrpc10dataplane.model.StandardUnit;
import software.amazon.awssdk.utils.builder.ToCopyableBuilder;

/**
 * JMH benchmark for the generated model operations that the size levers change: {@code equals}, {@code hashCode},
 * {@code toBuilder().build()} (the copiers), {@code sdkFields()}, enum {@code fromValue}, and the legacy
 * {@code SdkField}-driven marshallers and unmarshaller, which call {@code sdkFields()} on every structure they visit.
 *
 * <p>The models are loaded as the {@code serde} benchmarks load them: requests through {@link ShapeModelReflector} from
 * the marshall test data, the response through the legacy JSON unmarshaller from the unmarshall test data. Public model
 * API only, so it compiles against every arm.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 2, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 2, timeUnit = TimeUnit.SECONDS)
@Fork(2)
public class ModelOpsBenchmark {
    private static final URI ENDPOINT = URI.create("http://localhost/");
    private static final String JSON_CONTENT_TYPE = "application/x-amz-json-1.0";
    private static final String JSON_MODEL = "models/awsjsonrpc10dataplane-1999-12-31-intermediate.json";
    private static final String JSON_INPUT = "serde-tests/json-rpc-1-0/input/json_1_0.json";
    private static final String JSON_OUTPUT = "serde-tests/json-rpc-1-0/output/json_1_0.json";
    private static final String JSON_PACKAGE = "software.amazon.awssdk.services.jsonrpc10dataplane.model.";
    private static final String QUERY_MODEL = "models/awsquerydataplane-1999-12-31-intermediate.json";
    private static final String QUERY_INPUT = "serde-tests/query/input/query.json";

    @Param({
            "awsJson1_0_PutItemRequest_MixedItem_M",
            "awsJson1_0_GetItemOutput_M",
            "awsQuery_PutMetricDataRequest_M"
    })
    private String testCaseId;

    private SdkPojo model;
    private Object equalCopy;
    private Supplier<Object> legacySerde;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        if (testCaseId.startsWith("awsJson1_0_GetItemOutput")) {
            BenchmarkTestCaseLoader.UnmarshallTestCase testCase = unmarshallCase(testCaseId);
            byte[] body = testCase.getResponseBody().getBytes(StandardCharsets.UTF_8);
            Method builder = Class.forName(JSON_PACKAGE + testCase.getOperationName() + "Response").getMethod("builder");
            SdkResponse emptyResponse = ((SdkResponse.Builder) builder.invoke(null)).build();
            this.model = jsonUnmarshall(body, emptyResponse);
            this.equalCopy = jsonUnmarshall(body, emptyResponse);
            this.legacySerde = () -> jsonUnmarshall(body, emptyResponse);
        } else if (testCaseId.startsWith("awsJson1_0_")) {
            MarshallInput input = marshallInput(JSON_MODEL, JSON_INPUT, testCaseId);
            this.model = input.request;
            this.equalCopy = marshallInput(JSON_MODEL, JSON_INPUT, testCaseId).request;
            this.legacySerde = () -> jsonMarshall(input);
        } else {
            MarshallInput input = marshallInput(QUERY_MODEL, QUERY_INPUT, testCaseId);
            this.model = input.request;
            this.equalCopy = marshallInput(QUERY_MODEL, QUERY_INPUT, testCaseId).request;
            this.legacySerde = () -> queryMarshall(input);
        }
        if (!model.equals(equalCopy) || model == equalCopy) {
            throw new IllegalStateException("The copy of " + testCaseId + " is not an equal, distinct instance");
        }
    }

    @Benchmark
    public boolean equalsCopy() {
        return model.equals(equalCopy);
    }

    @Benchmark
    public int hashCodeOf() {
        return model.hashCode();
    }

    @Benchmark
    public Object toBuilderBuild() {
        return ((ToCopyableBuilder<?, ?>) model).toBuilder().build();
    }

    @Benchmark
    public void sdkFieldsWalk(Blackhole bh) {
        for (SdkField<?> field : model.sdkFields()) {
            bh.consume(field.getValueOrDefault(model));
        }
    }

    @Benchmark
    public void enumFromValue(Blackhole bh) {
        bh.consume(StandardUnit.fromValue("Seconds"));
        bh.consume(StandardUnit.fromValue("x-unknown"));
    }

    /**
     * The legacy {@code SdkField} path over the model: the JSON or Query marshaller for a request, the JSON
     * unmarshaller for the response. The marshaller is built per call, as its JSON writer is single-use.
     */
    @Benchmark
    public Object legacySerde() {
        return legacySerde.get();
    }

    /**
     * Loads the model of a test case as {@link #setup()} does: an {@code awsJson1_0_GetItemOutput*} response from the
     * unmarshall test data, else an {@code awsJson1_0_*} or {@code awsQuery_*} request from the marshall test data.
     * Every call returns a new instance.
     */
    static SdkPojo loadModel(String testCaseId) throws Exception {
        if (testCaseId.startsWith("awsJson1_0_GetItemOutput")) {
            BenchmarkTestCaseLoader.UnmarshallTestCase testCase = unmarshallCase(testCaseId);
            byte[] body = testCase.getResponseBody().getBytes(StandardCharsets.UTF_8);
            Method builder = Class.forName(JSON_PACKAGE + testCase.getOperationName() + "Response").getMethod("builder");
            return jsonUnmarshall(body, ((SdkResponse.Builder) builder.invoke(null)).build());
        }
        if (testCaseId.startsWith("awsJson1_0_")) {
            return marshallInput(JSON_MODEL, JSON_INPUT, testCaseId).request;
        }
        return marshallInput(QUERY_MODEL, QUERY_INPUT, testCaseId).request;
    }

    private static MarshallInput marshallInput(String modelPath, String dataPath, String testCaseId) {
        BenchmarkTestCaseLoader.MarshallTestCase testCase = BenchmarkTestCaseLoader.loadMarshallTestCases(dataPath)
                .stream()
                .filter(tc -> tc.getId().equals(testCaseId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Test case not found: " + testCaseId));
        IntermediateModel intermediateModel = BenchmarkTestCaseLoader.loadIntermediateModel(modelPath);
        ShapeModelReflector reflector = new ShapeModelReflector(intermediateModel,
                                                                testCase.getOperationName() + "Request",
                                                                testCase.getInputData());
        SdkPojo request = (SdkPojo) reflector.createShapeObject();
        return new MarshallInput(request, BenchmarkTestCaseLoader.buildOperationInfo(intermediateModel, testCase));
    }

    private static BenchmarkTestCaseLoader.UnmarshallTestCase unmarshallCase(String testCaseId) {
        return BenchmarkTestCaseLoader.loadUnmarshallTestCases(JSON_OUTPUT)
                .stream()
                .filter(tc -> tc.getId().equals(testCaseId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Test case not found: " + testCaseId));
    }

    private static SdkHttpFullRequest jsonMarshall(MarshallInput input) {
        AwsJsonProtocolMetadata metadata = AwsJsonProtocolMetadata.builder()
                .protocol(AwsJsonProtocol.AWS_JSON)
                .contentType(JSON_CONTENT_TYPE)
                .build();
        return JsonProtocolMarshallerBuilder.create()
                .endpoint(ENDPOINT)
                .jsonGenerator(AwsStructuredPlainJsonFactory.SDK_JSON_FACTORY.createWriter(JSON_CONTENT_TYPE))
                .contentType(JSON_CONTENT_TYPE)
                .operationInfo(input.operationInfo)
                .sendExplicitNullForPayload(false)
                .protocolMetadata(metadata)
                .build()
                .marshall(input.request);
    }

    private static SdkHttpFullRequest queryMarshall(MarshallInput input) {
        return QueryProtocolMarshaller.builder()
                .endpoint(ENDPOINT)
                .operationInfo(input.operationInfo)
                .build()
                .marshall(input.request);
    }

    private static SdkPojo jsonUnmarshall(byte[] body, SdkResponse emptyResponse) {
        SdkHttpFullResponse response = SdkHttpFullResponse.builder()
                .statusCode(200)
                .putHeader("Content-Type", JSON_CONTENT_TYPE)
                .content(AbortableInputStream.create(new ByteArrayInputStream(body)))
                .build();
        try {
            return JsonProtocolUnmarshaller.builder()
                    .enableFastUnmarshalling(true)
                    .protocolUnmarshallDependencies(JsonProtocolUnmarshaller.defaultProtocolUnmarshallDependencies())
                    .build()
                    .unmarshall((SdkPojo) emptyResponse.toBuilder(), response);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to unmarshall " + emptyResponse.getClass().getName(), e);
        }
    }

    private static final class MarshallInput {
        private final SdkPojo request;
        private final OperationInfo operationInfo;

        private MarshallInput(SdkPojo request, OperationInfo operationInfo) {
            this.request = request;
            this.operationInfo = operationInfo;
        }
    }
}
