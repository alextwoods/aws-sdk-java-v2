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

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.eventstream.Message;

class EventStreamAssertsTest {
    private static final Message EVENT = message(headers(":message-type", HeaderValue.fromString("event"),
                                                         ":event-type", HeaderValue.fromString("headers"),
                                                         ":content-type", HeaderValue.fromString("application/json"),
                                                         "booleanHeader", HeaderValue.fromBoolean(true),
                                                         "byteHeader", HeaderValue.fromByte((byte) 1),
                                                         "blobHeader", HeaderValue.fromByteArray(new byte[] {'f', 'o', 'o'}),
                                                         "timestampHeader",
                                                         HeaderValue.fromTimestamp(Instant.parse("2024-10-31T14:15:14Z"))),
                                                 "{\"b\":2, \"a\":1}");

    @Test
    void eventMatches_withEveryHeaderTypeAndValue_andOtherHeadersPresent_passes() {
        ExpectedEvent expected = ExpectedEvent.builder()
                                              .header(":message-type", HeaderValue.fromString("event"))
                                              .header("booleanHeader", HeaderValue.fromBoolean(true))
                                              .header("byteHeader", HeaderValue.fromByte((byte) 1))
                                              .header("blobHeader", HeaderValue.fromByteArray("foo".getBytes(
                                                  StandardCharsets.UTF_8)))
                                              .header("timestampHeader",
                                                      HeaderValue.fromTimestamp(Instant.ofEpochMilli(1730384114000L)))
                                              .requireHeaders(Collections.singletonList(":event-type"))
                                              .forbidHeaders(Collections.singletonList("missing"))
                                              .build();

        assertThatCode(() -> EventStreamAsserts.eventMatches(EVENT, expected)).doesNotThrowAnyException();
    }

    @Test
    void eventMatches_withADifferentHeaderType_failsNamingBothTypes() {
        Message stringHeader = message(headers("booleanHeader", HeaderValue.fromString("true")), "");
        ExpectedEvent expected = ExpectedEvent.builder().header("booleanHeader", HeaderValue.fromBoolean(true)).build();

        assertThatThrownBy(() -> EventStreamAsserts.eventMatches(stringHeader, expected))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("booleanHeader: expected boolean true but was string \"true\"");
    }

    @Test
    void eventMatches_withADifferentValue_fails() {
        ExpectedEvent expected = ExpectedEvent.builder()
                                              .header("blobHeader", HeaderValue.fromByteArray(new byte[] {'b', 'a', 'r'}))
                                              .build();

        assertThatThrownBy(() -> EventStreamAsserts.eventMatches(EVENT, expected))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("blobHeader: expected blob 0x626172 but was blob 0x666f6f");
    }

    @Test
    void eventMatches_withMissingForbiddenOrUnrequiredHeaders_failsListingEach() {
        ExpectedEvent expected = ExpectedEvent.builder()
                                              .header("stringHeader", HeaderValue.fromString("foo"))
                                              .forbidHeaders(Collections.singletonList(":content-type"))
                                              .requireHeaders(Collections.singletonList("other"))
                                              .build();

        assertThatThrownBy(() -> EventStreamAsserts.eventMatches(EVENT, expected))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("stringHeader: expected string \"foo\" but the header is absent")
            .hasMessageContaining(":content-type: expected the header to be absent")
            .hasMessageContaining("other: expected the header to be present");
    }

    @Test
    void eventMatches_comparesTheBodyByMediaType_andIgnoresThePayloadWithoutABody() {
        ExpectedEvent sameJson = ExpectedEvent.builder().body("{\"a\":1,\"b\":2}", "application/json").build();
        ExpectedEvent otherJson = ExpectedEvent.builder().body("{\"a\":1}", "application/json").build();
        ExpectedEvent noBody = ExpectedEvent.builder().build();

        assertThatCode(() -> EventStreamAsserts.eventMatches(EVENT, sameJson)).doesNotThrowAnyException();
        assertThatCode(() -> EventStreamAsserts.eventMatches(EVENT, noBody)).doesNotThrowAnyException();
        assertThatThrownBy(() -> EventStreamAsserts.eventMatches(EVENT, otherJson)).isInstanceOf(AssertionError.class);
    }

    @Test
    void eventMatches_withoutAMediaType_comparesTheBodyBytes() {
        Message text = message(headers(), "foo");

        assertThatCode(() -> EventStreamAsserts.eventMatches(text, ExpectedEvent.builder().body("foo", null).build()))
            .doesNotThrowAnyException();
        assertThatThrownBy(() -> EventStreamAsserts.eventMatches(text, ExpectedEvent.builder().body("bar", null).build()))
            .isInstanceOf(AssertionError.class);
    }

    @Test
    void eventsMatch_comparesCountThenEachEventByPosition() {
        ExpectedEvent event = ExpectedEvent.builder().header(":event-type", HeaderValue.fromString("headers")).build();
        ExpectedEvent other = ExpectedEvent.builder().header(":event-type", HeaderValue.fromString("other")).build();

        assertThatCode(() -> EventStreamAsserts.eventsMatch(Arrays.asList(EVENT, EVENT), Arrays.asList(event, event)))
            .doesNotThrowAnyException();
        assertThatThrownBy(() -> EventStreamAsserts.eventsMatch(Collections.singletonList(EVENT),
                                                                Arrays.asList(event, event)))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("Expected 2 events but the client sent 1");
        assertThatThrownBy(() -> EventStreamAsserts.eventsMatch(Arrays.asList(EVENT, EVENT), Arrays.asList(event, other)))
            .isInstanceOf(AssertionError.class)
            .hasMessageStartingWith("Event 1: ");
    }

    private static Map<String, HeaderValue> headers(Object... namesAndValues) {
        Map<String, HeaderValue> headers = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            headers.put((String) namesAndValues[i], (HeaderValue) namesAndValues[i + 1]);
        }
        return headers;
    }

    private static Message message(Map<String, HeaderValue> headers, String payload) {
        return new Message(headers, payload.getBytes(StandardCharsets.UTF_8));
    }
}
