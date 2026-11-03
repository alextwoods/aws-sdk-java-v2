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

package software.amazon.awssdk.protocol.smithytests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class EventStreamRecorderTest {

    @Test
    void successfulStream_recordsTheResponseAndEventsInOrder() {
        EventStreamRecorder<String, Integer> recorder = new EventStreamRecorder<>();
        recorder.responseReceived("initial");
        recorder.event(1);
        recorder.event(2);
        recorder.complete();

        assertThatCode(recorder::assertSucceeded).doesNotThrowAnyException();
        assertThat(recorder.response()).isEqualTo("initial");
        assertThat(recorder.events()).containsExactly(1, 2);
    }

    @Test
    void assertSucceeded_withAnException_failsWithItAsTheCause() {
        EventStreamRecorder<String, Integer> recorder = new EventStreamRecorder<>();
        IllegalStateException failure = new IllegalStateException("boom");
        recorder.responseReceived("initial");
        recorder.exceptionOccurred(failure);

        assertThatThrownBy(recorder::assertSucceeded).isInstanceOf(AssertionError.class)
                                                     .hasMessageContaining("boom")
                                                     .hasCause(failure);
    }

    @Test
    void assertSucceeded_withoutAResponseOrCompletion_fails() {
        EventStreamRecorder<String, Integer> noResponse = new EventStreamRecorder<>();
        noResponse.complete();
        EventStreamRecorder<String, Integer> notCompleted = new EventStreamRecorder<>();
        notCompleted.responseReceived("initial");

        assertThatThrownBy(noResponse::assertSucceeded).isInstanceOf(AssertionError.class)
                                                       .hasMessageContaining("one initial response");
        assertThatThrownBy(notCompleted::assertSucceeded).isInstanceOf(AssertionError.class)
                                                         .hasMessageContaining("completed 0 times");
    }
}
