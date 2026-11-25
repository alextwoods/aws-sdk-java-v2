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

package software.amazon.awssdk.schemaserde.eventstream;

import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.schemaserde.eventstream.EventStreamRequestParityTest.map;

import io.reactivex.Flowable;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.schemaserde.eventstream.CapturingAsyncHttpClient.ScriptedResponse;
import software.amazon.awssdk.schemaserde.eventstream.ParityClients.ServiceCopy;
import software.amazon.awssdk.utils.BinaryUtils;
import software.amazon.awssdk.utils.DateUtils;

/**
 * Sends the same scripted response to the legacy and the schema client of each protocol and compares what the
 * operation's response handler sees: the handler callbacks in order, the subscriber's signals in order, the events (by
 * class simple name, event type and member values), the initial response (members, request ID and HTTP response), and
 * every failure (class, message, status code, request IDs, every {@code AwsErrorDetails} field, modeled members and
 * cause), both as given to {@code exceptionOccurred} and as the call's future fails.
 *
 * <p>Differences, each asserted exactly:
 * <ul>
 *     <li><b>Smithy-required:</b> the schema client accepts an {@code @eventHeader} member sent as a header of its own
 *     type, which the legacy client cannot read ({@link #typedHeaders_acceptedBySchemaClientOnly},
 *     {@link #blobHeader_readBySchemaClientOnly}).</li>
 *     <li><b>D4</b> (restXml): the legacy restXml client reads no event-stream error headers. Every {@code exception}
 *     and {@code error} message becomes the service's base exception with no error code or error message, status code
 *     0 and the message {@code (Service: ..., Status Code: 0, ...)}. The schema client gives the modeled exception of
 *     {@code :exception-type} (the Smithy event stream specification), the error code from {@code :exception-type}
 *     or {@code :error-code}, the error message from {@code :error-message} or the modeled member, and status code
 *     500, or the modeled {@code @httpError} code, as both clients do for the JSON and CBOR protocols. The request IDs,
 *     raw payload, HTTP response and callback order are the same. Accepted deviation (user decision 2026-11-03: it
 *     aligns with the Smithy specification and the other AWS SDKs); {@link #assertRestXmlErrorDeviation}.</li>
 * </ul>
 *
 * <p>Both clients report a stream failure to {@code exceptionOccurred} twice: once from the response transformer, and
 * once from the generated method when the call's future fails (with {@code (SDK Attempt Count: 1)} appended).
 */
class EventStreamResponseParityTest {
    private static final Instant TIMESTAMP = Instant.parse("2024-11-01T12:34:56Z");
    private static final String ATTEMPT_COUNT = " (SDK Attempt Count: 1)";

    private final CapturingAsyncHttpClient http = new CapturingAsyncHttpClient();
    private ParityClients clients;

    @AfterEach
    void close() {
        if (clients != null) {
            clients.close();
        }
    }

    static Stream<Arguments> cases() {
        List<Arguments> cases = new ArrayList<>();
        for (WireProtocol protocol : WireProtocol.values()) {
            for (String operation : protocol.outputStreamOperations()) {
                for (Scenario scenario : Scenario.values()) {
                    cases.add(Arguments.of(protocol, operation, scenario));
                }
            }
        }
        return cases.stream();
    }

    static Stream<Arguments> operations() {
        List<Arguments> cases = new ArrayList<>();
        for (WireProtocol protocol : WireProtocol.values()) {
            protocol.outputStreamOperations().forEach(o -> cases.add(Arguments.of(protocol, o)));
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "{0} {1} {2}")
    @MethodSource("cases")
    void sameResponse_sameCallbacks(WireProtocol protocol, String operation, Scenario scenario) throws Exception {
        clients = ParityClients.create(protocol, http);
        List<ByteBuffer> messages = scenario.messages.apply(protocol, protocol.payloadFormat());

        Outcome legacy = receive(protocol, operation, clients.legacy(), messages);
        Outcome schema = receive(protocol, operation, clients.schema(), messages);

        String outcomes = "legacy: " + legacy + "\nschema: " + schema;
        assertThat(schema.handlerCalls).as(outcomes).isEqualTo(legacy.handlerCalls);
        assertThat(schema.events).as(outcomes).isEqualTo(legacy.events);
        assertThat(schema.response).as(outcomes).isEqualTo(legacy.response);
        scenario.check(legacy);
        if (protocol == WireProtocol.REST_XML && scenario.schemaError != null) {
            assertRestXmlErrorDeviation(scenario, legacy, schema);
            return;
        }
        assertThat(schema.streamSignals).as(outcomes).isEqualTo(legacy.streamSignals);
        assertThat(schema.exceptionsOccurred).as(outcomes).isEqualTo(legacy.exceptionsOccurred);
        assertThat(schema.futureFailure).as(outcomes).isEqualTo(legacy.futureFailure);
    }

    /**
     * D4 (class Javadoc): the legacy restXml client's failure is the base exception without error code or message and
     * with status code 0; the schema client's is {@link Scenario#schemaError}. All other fields are equal.
     */
    private static void assertRestXmlErrorDeviation(Scenario scenario, Outcome legacy, Outcome schema) {
        Map<String, Object> expected = scenario.schemaError;
        String schemaClass = (String) expected.get("@class");
        assertThat(legacy.streamSignals.get(legacy.streamSignals.size() - 1)).isEqualTo("onError <Service>Exception");
        List<String> expectedSignals = new ArrayList<>(legacy.streamSignals);
        expectedSignals.set(expectedSignals.size() - 1, "onError " + schemaClass);
        assertThat(schema.streamSignals).isEqualTo(expectedSignals);

        List<Map<String, Object>> legacyFailures = new ArrayList<>(legacy.exceptionsOccurred);
        legacyFailures.add(legacy.futureFailure);
        List<Map<String, Object>> schemaFailures = new ArrayList<>(schema.exceptionsOccurred);
        schemaFailures.add(schema.futureFailure);
        assertThat(schemaFailures).hasSameSizeAs(legacyFailures);
        for (int i = 0; i < legacyFailures.size(); i++) {
            Map<String, Object> legacyFailure = new LinkedHashMap<>(legacyFailures.get(i));
            Map<String, Object> schemaFailure = new LinkedHashMap<>(schemaFailures.get(i));
            String attempts = ((String) legacyFailure.get("message")).endsWith(ATTEMPT_COUNT) ? ATTEMPT_COUNT : "";
            String details = "(Service: eventstreamparity, Status Code: %d, Request ID: request-id, "
                             + "Extended Request ID: extended-request-id)" + attempts;

            assertThat(legacyFailure).containsEntry("@class", "<Service>Exception")
                                     .containsEntry("message", String.format(details, 0))
                                     .containsEntry("statusCode", 0)
                                     .containsEntry("errorCode", null)
                                     .containsEntry("errorMessage", null);
            String messagePrefix = expected.get("errorMessage") != null
                                   ? expected.get("errorMessage") + " "
                                   : "Service returned error code " + expected.get("errorCode") + " ";
            int statusCode = (Integer) expected.get("statusCode");
            assertThat(schemaFailure).containsAllEntriesOf(expected)
                                     .containsEntry("message", messagePrefix + String.format(details, statusCode));

            for (String deviating : Arrays.asList("@class", "message", "statusCode", "errorCode", "errorMessage")) {
                legacyFailure.remove(deviating);
                schemaFailure.remove(deviating);
            }
            expected.keySet().forEach(k -> schemaFailure.remove(k));
            assertThat(schemaFailure).isEqualTo(legacyFailure);
        }
    }

    /**
     * Smithy-required difference: header members sent as headers of their own types (the Smithy event stream
     * specification) are read by the schema client as the same members sent as strings are read by both clients (see
     * {@link Scenario#EVENTS}); the legacy client reads every header as a string and fails the call. The legacy
     * rpcv2Cbor client cannot read a timestamp header member even as a string: it has no header unmarshaller for
     * timestamps.
     */
    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("operations")
    void typedHeaders_acceptedBySchemaClientOnly(WireProtocol protocol, String operation) throws Exception {
        clients = ParityClients.create(protocol, http);
        PayloadFormat format = protocol.payloadFormat();
        List<ByteBuffer> stringHeaders = withEnd(protocol, format, typedHeadersEvent(false), timestampHeaderEvent(false));
        List<ByteBuffer> typedHeaders = withEnd(protocol, format, typedHeadersEvent(true), timestampHeaderEvent(true));

        Outcome legacyStringHeaders = receive(protocol, operation, clients.legacy(), stringHeaders);
        Outcome legacyTypedHeaders = receive(protocol, operation, clients.legacy(), typedHeaders);
        Outcome schemaStringHeaders = receive(protocol, operation, clients.schema(), stringHeaders);
        Outcome schemaTypedHeaders = receive(protocol, operation, clients.schema(), typedHeaders);

        assertThat(schemaTypedHeaders.futureFailure).isNull();
        assertThat(schemaTypedHeaders.events).hasSize(2).isEqualTo(schemaStringHeaders.events);
        assertThat(schemaTypedHeaders.handlerCalls).isEqualTo(schemaStringHeaders.handlerCalls);
        if (protocol == WireProtocol.RPC_V2_CBOR) {
            assertThat(legacyStringHeaders.events).hasSize(1);
            assertThat(String.valueOf(legacyStringHeaders.futureFailure)).contains("NullPointerException");
        } else {
            assertThat(legacyStringHeaders.futureFailure).isNull();
            assertThat(schemaStringHeaders.events).isEqualTo(legacyStringHeaders.events);
        }
        assertThat(legacyTypedHeaders.futureFailure).isNotNull();
        assertThat(legacyTypedHeaders.events).isEmpty();
    }

    /**
     * Smithy-required difference, as {@link #typedHeaders_acceptedBySchemaClientOnly}: the schema client reads a blob
     * header member from a {@code byte_array} header. The legacy client has no header unmarshaller for blobs and fails
     * the call even for the base64 string form.
     */
    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("operations")
    void blobHeader_readBySchemaClientOnly(WireProtocol protocol, String operation) throws Exception {
        clients = ParityClients.create(protocol, http);
        List<ByteBuffer> stringHeader = withEnd(protocol, protocol.payloadFormat(),
                                                EventFrames.event("BlobHeaderEvent")
                                                           .header("BlobHeader", BinaryUtils.toBase64(utf8("blob"))));
        List<ByteBuffer> typedHeader = withEnd(protocol, protocol.payloadFormat(),
                                               EventFrames.event("BlobHeaderEvent")
                                                          .header("BlobHeader", HeaderValue.fromByteArray(utf8("blob"))));

        Outcome legacy = receive(protocol, operation, clients.legacy(), stringHeader);
        Outcome schema = receive(protocol, operation, clients.schema(), typedHeader);

        assertThat(legacy.events).isEmpty();
        assertThat(String.valueOf(legacy.futureFailure)).contains("NullPointerException");
        assertThat(schema.futureFailure).isNull();
        assertThat(String.valueOf(schema.events)).contains("BlobHeader=bytes:YmxvYg==");
    }

    private Outcome receive(WireProtocol protocol, String operation, ServiceCopy copy, List<ByteBuffer> messages)
        throws Exception {
        http.reset();
        http.respondWith(response(protocol, messages));
        Object request = copy.request(operation, protocol.inputMembers(operation));
        ResponseRecorder recorder = new ResponseRecorder();
        Map<String, Object> futureFailure = null;
        try {
            copy.call(protocol, operation, request, Flowable.empty(), recorder).join();
        } catch (RuntimeException e) {
            futureFailure = copy.describeThrowable(e);
        }
        recorder.awaitStreamEnd();
        Outcome outcome = new Outcome();
        outcome.handlerCalls = recorder.handlerCalls();
        outcome.streamSignals = recorder.streamSignals().stream().map(copy::normalize).collect(Collectors.toList());
        outcome.events = recorder.events().stream().map(copy::describe).collect(Collectors.toList());
        outcome.response = copy.describeResponse(recorder.response());
        outcome.exceptionsOccurred = recorder.exceptions().stream().map(copy::describeThrowable)
                                             .collect(Collectors.toList());
        outcome.futureFailure = futureFailure;
        return outcome;
    }

    private static ScriptedResponse response(WireProtocol protocol, List<ByteBuffer> messages) {
        ScriptedResponse.Builder response =
            ScriptedResponse.builder()
                            .header("Content-Type", "application/vnd.amazon.eventstream")
                            .header("x-amzn-RequestId", "request-id")
                            .header("x-amz-id-2", "extended-request-id")
                            .header("X-Response-Header", "response header");
        if (protocol == WireProtocol.RPC_V2_CBOR) {
            response.header("smithy-protocol", "rpc-v2-cbor");
        }
        return response.body(messages).build();
    }

    /**
     * The messages of a response: for RPC an {@code initial-response} message with the output members first, then
     * the given messages.
     */
    private static List<ByteBuffer> withInitialResponse(WireProtocol protocol, PayloadFormat format,
                                                        List<EventFrames.MessageBuilder> messages) {
        List<ByteBuffer> frames = new ArrayList<>();
        if (!protocol.isRest()) {
            frames.add(EventFrames.event("initial-response")
                                  .payload(format.contentType(),
                                           format.struct("initial-response", map("InitialMember", "initial member")))
                                  .frame());
        }
        messages.forEach(m -> frames.add(m.frame()));
        return frames;
    }

    private static List<ByteBuffer> withEnd(WireProtocol protocol, PayloadFormat format,
                                            EventFrames.MessageBuilder... messages) {
        List<EventFrames.MessageBuilder> list = new ArrayList<>();
        for (EventFrames.MessageBuilder message : messages) {
            list.add(message);
        }
        return withInitialResponse(protocol, format, list);
    }

    /**
     * One event of each output union member but the blob header event, which the legacy clients cannot read; the
     * timestamp header event only where the legacy client can read it. Then an event that is not in the union.
     */
    private static List<EventFrames.MessageBuilder> allEvents(WireProtocol protocol, PayloadFormat format) {
        List<EventFrames.MessageBuilder> events = new ArrayList<>();
        events.add(EventFrames.event("BlobEvent").header("HeaderMember", "blob")
                              .payload("application/octet-stream", utf8("blob payload")));
        events.add(EventFrames.event("StringEvent").header("HeaderMember", "string")
                              .payload("text/plain", utf8("string payload")));
        events.add(EventFrames.event("SecondStringEvent").header("HeaderMember", "second string")
                              .payload("text/plain", utf8("second string payload")));
        events.add(EventFrames.event("StructEvent").header("HeaderMember", "struct")
                              .payload(format.contentType(), format.struct("Nested", map("Foo", "foo", "Bar", 1))));
        events.add(EventFrames.event("ImplicitEvent").header("HeaderMember", "implicit")
                              .payload(format.contentType(), format.struct("ImplicitEvent", map("Foo", "foo", "Bar", 2))));
        events.add(EventFrames.event("HeadersOnlyEvent").header("HeaderMember", "headers only"));
        events.add(EventFrames.event("EmptyEvent"));
        events.add(typedHeadersEvent(false));
        if (protocol != WireProtocol.RPC_V2_CBOR) {
            events.add(timestampHeaderEvent(false));
        }
        events.add(EventFrames.event("SomeFutureEvent").payload(format.contentType(), format.struct("SomeFutureEvent",
                                                                                                    map("Foo", "foo"))));
        return events;
    }

    private static EventFrames.MessageBuilder typedHeadersEvent(boolean typed) {
        EventFrames.MessageBuilder event = EventFrames.event("TypedHeadersEvent").header("StringHeader", "string header");
        if (typed) {
            return event.header("IntegerHeader", HeaderValue.fromInteger(42))
                        .header("LongHeader", HeaderValue.fromLong(1234567890123L))
                        .header("BooleanHeader", HeaderValue.fromBoolean(true));
        }
        return event.header("IntegerHeader", "42")
                    .header("LongHeader", "1234567890123")
                    .header("BooleanHeader", "true");
    }

    private static EventFrames.MessageBuilder timestampHeaderEvent(boolean typed) {
        return EventFrames.event("TimestampHeaderEvent")
                          .header("TimestampHeader", typed ? HeaderValue.fromTimestamp(TIMESTAMP)
                                                           : HeaderValue.fromString(DateUtils.formatRfc822Date(TIMESTAMP)));
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * The scripted responses; each ends the stream after its last message.
     */
    enum Scenario {
        EVENTS((p, f) -> withInitialResponse(p, f, allEvents(p, f))) {
            @Override
            void check(Outcome legacy) {
                assertThat(legacy.futureFailure).isNull();
                assertThat(legacy.events).hasSizeGreaterThanOrEqualTo(9).endsWith("UNKNOWN");
            }
        },
        MODELED_ERROR((p, f) -> withEnd(p, f,
                                        EventFrames.event("StringEvent").header("HeaderMember", "string")
                                                   .payload("text/plain", utf8("string payload")),
                                        EventFrames.exception("ModeledError")
                                                   .payload(f.contentType(),
                                                            f.struct("ModeledError", map("Message", "modeled message",
                                                                                         "Reason", "modeled reason")))),
                      map("@class", "ModeledErrorException", "statusCode", 500, "errorCode", "ModeledError",
                          "errorMessage", "modeled message", "member Reason", "modeled reason")),
        MODELED_FAULT_WITH_STATUS_CODE((p, f) -> withEnd(p, f,
                                                         EventFrames.exception("Unavailable")
                                                                    .payload(f.contentType(),
                                                                             f.struct("Unavailable",
                                                                                      map("Message", "unavailable")))),
                                       map("@class", "UnavailableException", "statusCode", 503,
                                           "errorCode", "Unavailable", "errorMessage", "unavailable")),
        UNKNOWN_EXCEPTION_TYPE((p, f) -> withEnd(p, f,
                                                 EventFrames.exception("NotModeled")
                                                            .payload(f.contentType(),
                                                                     f.struct("NotModeled", map("message", "not modeled")))),
                               // restXml reads no message from a payload that is not a modeled error.
                               map("@class", "<Service>Exception", "statusCode", 500, "errorCode", "NotModeled",
                                   "errorMessage", null)),
        ERROR_MESSAGE((p, f) -> withEnd(p, f, EventFrames.error("InternalFailure", "internal failure")),
                      map("@class", "<Service>Exception", "statusCode", 500, "errorCode", "InternalFailure",
                          "errorMessage", "internal failure"));

        private final BiFunction<WireProtocol, PayloadFormat, List<ByteBuffer>> messages;
        /**
         * The schema restXml client's failure fields where they differ from the legacy restXml client's (D4).
         */
        private final Map<String, Object> schemaError;

        Scenario(BiFunction<WireProtocol, PayloadFormat, List<ByteBuffer>> messages) {
            this(messages, null);
        }

        Scenario(BiFunction<WireProtocol, PayloadFormat, List<ByteBuffer>> messages, Map<String, Object> schemaError) {
            this.messages = messages;
            this.schemaError = schemaError;
        }

        /**
         * Both clients report a stream failure to {@code exceptionOccurred} twice: from the response transformer, and
         * from the generated method when the call's future fails ({@code SDK Attempt Count} added).
         */
        void check(Outcome legacy) {
            assertThat(legacy.futureFailure).isNotNull();
            assertThat(legacy.exceptionsOccurred).hasSize(2);
        }
    }

    private static final class Outcome {
        private List<String> handlerCalls;
        private List<String> streamSignals;
        private List<Object> events;
        private Object response;
        private List<Map<String, Object>> exceptionsOccurred;
        private Map<String, Object> futureFailure;

        @Override
        public String toString() {
            Map<String, Object> described = new LinkedHashMap<>();
            described.put("handlerCalls", handlerCalls);
            described.put("streamSignals", streamSignals);
            described.put("events", events);
            described.put("response", response);
            described.put("exceptionsOccurred", exceptionsOccurred);
            described.put("futureFailure", futureFailure);
            return described.toString();
        }
    }
}
