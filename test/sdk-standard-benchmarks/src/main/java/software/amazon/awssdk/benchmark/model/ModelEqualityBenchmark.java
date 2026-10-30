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

import java.util.concurrent.TimeUnit;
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
import software.amazon.awssdk.core.SdkPojo;

/**
 * JMH benchmark of model {@code equals} and {@code hashCode} on small, medium and large values of three shapes: a
 * JSON RPC request whose item is a map of union values ({@code PutItemRequest_MixedItem}), a Query request with a list
 * of structures of many members ({@code PutMetricDataRequest}) and a JSON RPC response read by the legacy unmarshaller
 * ({@code GetItemOutput}). {@code equals} compares two equal, distinct instances, so every member and element is
 * compared. The models are loaded as {@link ModelOpsBenchmark} loads them; public model API only.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 2, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 2, timeUnit = TimeUnit.SECONDS)
@Fork(2)
public class ModelEqualityBenchmark {
    @Param({
            "awsJson1_0_PutItemRequest_MixedItem_S",
            "awsJson1_0_PutItemRequest_MixedItem_M",
            "awsJson1_0_PutItemRequest_MixedItem_L",
            "awsQuery_PutMetricDataRequest_S",
            "awsQuery_PutMetricDataRequest_M",
            "awsQuery_PutMetricDataRequest_L",
            "awsJson1_0_GetItemOutput_S",
            "awsJson1_0_GetItemOutput_M",
            "awsJson1_0_GetItemOutput_L"
    })
    private String testCaseId;

    private SdkPojo model;
    private Object equalCopy;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        this.model = ModelOpsBenchmark.loadModel(testCaseId);
        this.equalCopy = ModelOpsBenchmark.loadModel(testCaseId);
        if (!model.equals(equalCopy) || model == equalCopy || model.hashCode() != equalCopy.hashCode()) {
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
}
