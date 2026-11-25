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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.reactivex.Flowable;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.schemaserde.eventstream.CapturingAsyncHttpClient.CapturedRequest;
import software.amazon.awssdk.schemaserde.eventstream.CapturingAsyncHttpClient.ScriptedResponse;
import software.amazon.awssdk.schemaserde.eventstream.ParityClients.ServiceCopy;
import software.amazon.awssdk.utils.DateUtils;

/**
 * Sends the same call through the legacy and the schema client of each protocol and compares the signed requests:
 * the request line, every header except {@code User-Agent} (it is not signed, and it names the client's service), and
 * the body. A request without an input event stream must be byte-identical. With an input event stream the seed
 * request (headers and signature) must be identical, and the body is a sequence of SigV4-signed envelopes, each with
 * the {@code :date} of the fixed signing clock and a signature chained from the previous one; the event messages inside
 * them are compared one by one.
 *
 * <p>The schema client sends the event messages that the Smithy event stream specification and smithy-java define,
 * which differ from the legacy client's in the ways below. Each is asserted exactly, in both directions, by
 * {@link #legacyMessageAsSchemaSendsIt}, so a change in either client is caught.
 * <ul>
 *     <li><b>Smithy-required:</b> an {@code @eventHeader} member of a non-string type is sent as a header of its own
 *     type; legacy sends its string form ({@link #typedHeaderEvent_sendsTypedHeaders},
 *     {@link #blobHeaderEvent_legacyClientCannotSendIt}).</li>
 *     <li><b>D1</b> (all protocols with input streams): legacy adds a string header {@code Content-Length} with the
 *     payload length to every event message that has a payload; the schema client does not.</li>
 *     <li><b>D2</b> (rpcv2Cbor): legacy also copies the request's {@code Accept: application/cbor} and
 *     {@code smithy-protocol: rpc-v2-cbor} headers into every event message; the schema client does not.</li>
 *     <li><b>D3</b> (awsJson1_1, rpcv2Cbor): for an event without payload members both send an empty structure
 *     payload; legacy sends no {@code :content-type}, the schema client sends the protocol's media type.</li>
 * </ul>
 * D1 to D3 are accepted deviations (user decision 2026-11-03: they align with the Smithy specification and the other
 * AWS SDKs). Because envelope signatures chain, every envelope after the first event that differs differs as well.
 */
class EventStreamRequestParityTest {
    private static final Instant TIMESTAMP = Instant.parse("2024-11-01T12:34:56Z");

    private final CapturingAsyncHttpClient http = new CapturingAsyncHttpClient();
    private ParityClients clients;

    @AfterEach
    void close() {
        if (clients != null) {
            clients.close();
        }
    }

    static Stream<Arguments> operations() {
        List<Arguments> cases = new ArrayList<>();
        for (WireProtocol protocol : WireProtocol.values()) {
            List<String> operations = new ArrayList<>(protocol.inputStreamOperations());
            protocol.outputStreamOperations().stream().filter(o -> !operations.contains(o)).forEach(operations::add);
            for (String operation : operations) {
                cases.add(Arguments.of(protocol, operation, true));
                if (!protocol.inputMembers(operation).isEmpty()) {
                    cases.add(Arguments.of(protocol, operation, false));
                }
            }
        }
        return cases.stream();
    }

    static Stream<Arguments> rpcInputStreamOperations() {
        return inputStreamOperations().filter(a -> !((WireProtocol) a.get()[0]).isRest());
    }

    static Stream<Arguments> inputStreamOperations() {
        List<Arguments> cases = new ArrayList<>();
        for (WireProtocol protocol : WireProtocol.values()) {
            protocol.inputStreamOperations().forEach(o -> cases.add(Arguments.of(protocol, o)));
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "{0} {1}, input members set: {2}")
    @MethodSource("operations")
    void stringHeaderEvents_sendTheLegacyRequestWithTheAcceptedDeviations(WireProtocol protocol, String operation,
                                                                           boolean withMembers) throws Exception {
        clients = ParityClients.create(protocol, http);
        Map<String, Object> members = withMembers ? protocol.inputMembers(operation) : Collections.emptyMap();

        CapturedRequest legacy = send(protocol, operation, clients.legacy(), members, c -> events(protocol, c));
        CapturedRequest schema = send(protocol, operation, clients.schema(), members, c -> events(protocol, c));

        assertSameRequestLine(legacy, schema);
        assertThat(schema.headersWithoutUserAgent()).isEqualTo(legacy.headersWithoutUserAgent());
        if (!protocol.hasInputStream(operation)) {
            assertThat(schema.body()).isEqualTo(legacy.body());
            return;
        }
        List<Message> legacyMessages = EventFrames.unwrapSigned(legacy.body());
        List<Message> schemaMessages = EventFrames.unwrapSigned(schema.body());
        // The RPC protocols send the non-stream input members, or {}, in an initial-request message first.
        assertThat(schemaMessages).hasSize(events(protocol, clients.schema()).size() + (protocol.isRest() ? 0 : 1));
        List<Message> expectedMessages = legacyMessagesAsSchemaSendsThem(protocol, legacyMessages);
        assertThat(EventFrames.describe(schemaMessages)).isEqualTo(EventFrames.describe(expectedMessages));
        // Message.equals compares the header maps and the payload bytes, so CBOR payloads are compared byte for byte.
        assertThat(schemaMessages).as(String.join("\n", EventFrames.describe(schemaMessages)))
                                  .isEqualTo(expectedMessages);
        assertSameEnvelopeDates(legacy, schema);
        if (!protocol.isRest()) {
            // The initial-request message has none of the deviations, so the first signed envelope is identical.
            assertThat(EventFrames.decode(schema.body()).get(0)).isEqualTo(EventFrames.decode(legacy.body()).get(0));
        }
    }

    /**
     * D1, D2 and D3 on one message each, asserted on their own so that the deviation list in the class Javadoc stays
     * exact.
     */
    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("inputStreamOperations")
    void acceptedDeviations_eachAsRecorded(WireProtocol protocol, String operation) throws Exception {
        clients = ParityClients.create(protocol, http);
        Map<String, Object> members = protocol.inputMembers(operation);
        Function<ServiceCopy, List<Object>> events =
            c -> Arrays.asList(c.inputEvent("StringEvent", map("HeaderMember", "string", "StringPayload", "twelve bytes")),
                               c.inputEvent("HeadersOnlyEvent", map("HeaderMember", "headers only")));

        List<Message> legacy = withoutInitialRequest(protocol, EventFrames.unwrapSigned(
            send(protocol, operation, clients.legacy(), members, events).body()));
        List<Message> schema = withoutInitialRequest(protocol, EventFrames.unwrapSigned(
            send(protocol, operation, clients.schema(), members, events).body()));

        // D1: legacy sends the payload length as a string header.
        assertThat(legacy.get(0).getHeaders().get("Content-Length")).isEqualTo(HeaderValue.fromString("12"));
        assertThat(schema.get(0).getHeaders()).doesNotContainKey("Content-Length");
        // D2: legacy rpcv2Cbor copies the request's Accept and smithy-protocol headers.
        if (protocol == WireProtocol.RPC_V2_CBOR) {
            assertThat(legacy.get(0).getHeaders()).containsEntry("Accept", HeaderValue.fromString("application/cbor"))
                                                  .containsEntry("smithy-protocol", HeaderValue.fromString("rpc-v2-cbor"));
        } else {
            assertThat(legacy.get(0).getHeaders()).doesNotContainKeys("Accept", "smithy-protocol");
        }
        assertThat(schema.get(0).getHeaders()).doesNotContainKeys("Accept", "smithy-protocol");
        // D3: an event without payload members.
        if (protocol.isRest()) {
            assertThat(legacy.get(1).getPayload()).isEmpty();
            assertThat(schema.get(1)).isEqualTo(legacy.get(1));
        } else {
            assertThat(legacy.get(1).getHeaders()).doesNotContainKey(":content-type");
            assertThat(schema.get(1).getHeaders().get(":content-type"))
                .isEqualTo(HeaderValue.fromString(rpcMediaType(protocol)));
            assertThat(schema.get(1).getPayload()).isEqualTo(legacy.get(1).getPayload())
                                                  .isEqualTo(protocol.payloadFormat().struct("", map()));
        }
    }

    /**
     * Smithy-required difference: an {@code @eventHeader} member is sent as a header of its own type (the Smithy event
     * stream specification); the legacy client sends every header member as a string. The seed request, the events
     * without such members and every payload are as the legacy client sends them, with D1 to D3 (class Javadoc).
     */
    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("inputStreamOperations")
    void typedHeaderEvent_sendsTypedHeaders(WireProtocol protocol, String operation) throws Exception {
        clients = ParityClients.create(protocol, http);
        Map<String, Object> members = protocol.inputMembers(operation);

        CapturedRequest legacy = send(protocol, operation, clients.legacy(), members,
                                      EventStreamRequestParityTest::typedHeaderEvents);
        CapturedRequest schema = send(protocol, operation, clients.schema(), members,
                                      EventStreamRequestParityTest::typedHeaderEvents);

        assertSameRequestLine(legacy, schema);
        assertThat(schema.headersWithoutUserAgent()).isEqualTo(legacy.headersWithoutUserAgent());
        // Legacy messages with D1 to D3 applied (class Javadoc), so only the typed headers differ.
        List<Message> legacyEvents = withoutInitialRequest(protocol, legacyMessagesAsSchemaSendsThem(
            protocol, EventFrames.unwrapSigned(legacy.body())));
        List<Message> schemaEvents = withoutInitialRequest(protocol, EventFrames.unwrapSigned(schema.body()));
        assertThat(schemaEvents).hasSize(4);
        assertThat(legacyEvents).hasSize(4);
        assertThat(schemaEvents.get(0)).isEqualTo(legacyEvents.get(0));
        assertThat(schemaEvents.get(3)).isEqualTo(legacyEvents.get(3));

        Map<String, HeaderValue> legacyHeaders = new HashMap<>();
        Map<String, HeaderValue> schemaHeaders = new HashMap<>();
        for (int i = 1; i <= 2; i++) {
            Message legacyTyped = legacyEvents.get(i);
            Message schemaTyped = schemaEvents.get(i);
            assertThat(schemaTyped.getPayload()).isEqualTo(legacyTyped.getPayload());
            assertThat(schemaTyped.getHeaders().keySet()).isEqualTo(legacyTyped.getHeaders().keySet());
            legacyTyped.getHeaders().values().forEach(v -> assertThat(EventFrames.isString(v)).isTrue());
            legacyHeaders.putAll(legacyTyped.getHeaders());
            schemaHeaders.putAll(schemaTyped.getHeaders());
        }
        assertThat(schemaHeaders.get("StringHeader")).isEqualTo(legacyHeaders.get("StringHeader"));
        assertThat(schemaHeaders.get("IntegerHeader")).isEqualTo(HeaderValue.fromInteger(42));
        assertThat(legacyHeaders.get("IntegerHeader").getString()).isEqualTo("42");
        assertThat(schemaHeaders.get("LongHeader")).isEqualTo(HeaderValue.fromLong(1234567890123L));
        assertThat(legacyHeaders.get("LongHeader").getString()).isEqualTo("1234567890123");
        assertThat(schemaHeaders.get("BooleanHeader")).isEqualTo(HeaderValue.fromBoolean(true));
        assertThat(legacyHeaders.get("BooleanHeader").getString()).isEqualTo("true");
        assertThat(schemaHeaders.get("TimestampHeader")).isEqualTo(HeaderValue.fromTimestamp(TIMESTAMP));
        assertThat(legacyHeaders.get("TimestampHeader").getString()).isEqualTo(DateUtils.formatRfc822Date(TIMESTAMP));
    }

    /**
     * Smithy-required difference, as {@link #typedHeaderEvent_sendsTypedHeaders}: the schema client sends a blob
     * {@code @eventHeader} member as a {@code byte_array} header. The legacy client has no header marshaller for blobs
     * and fails the call.
     */
    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("inputStreamOperations")
    void blobHeaderEvent_legacyClientCannotSendIt(WireProtocol protocol, String operation) throws Exception {
        clients = ParityClients.create(protocol, http);
        Map<String, Object> members = protocol.inputMembers(operation);
        Function<ServiceCopy, List<Object>> events =
            c -> Collections.singletonList(c.inputEvent("BlobHeaderEvent",
                                                        map("BlobHeader", SdkBytes.fromByteArray(bytes("blob header")))));

        assertThat(failure(protocol, operation, clients.legacy(), members, events))
            .containsEntry("@class", "SdkClientException")
            .containsEntry("message", "Unable to marshall request to JSON: null (SDK Attempt Count: 1)");

        CapturedRequest schema = send(protocol, operation, clients.schema(), members, events);
        Message event = withoutInitialRequest(protocol, EventFrames.unwrapSigned(schema.body())).get(0);
        assertThat(event.getHeaders().get("BlobHeader")).isEqualTo(HeaderValue.fromByteArray(bytes("blob header")));
    }

    /**
     * The legacy awsJson1_1 and rpcv2Cbor clients cannot send an event with a structure {@code @eventPayload} member:
     * their marshaller starts the payload object inside the object it already started and fails the call. The schema
     * client sends the structure as the payload, as the REST clients of both do.
     */
    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("rpcInputStreamOperations")
    void structurePayloadEvent_legacyRpcClientCannotSendIt(WireProtocol protocol, String operation) throws Exception {
        clients = ParityClients.create(protocol, http);
        Map<String, Object> members = protocol.inputMembers(operation);
        Function<ServiceCopy, List<Object>> events = c -> Collections.singletonList(structEvent(c));

        assertThat(failure(protocol, operation, clients.legacy(), members, events))
            .containsEntry("@class", "SdkClientException")
            .hasEntrySatisfying("message", m -> assertThat((String) m).startsWith("Unable to marshall request to JSON: "
                                                                                  + "Can not start an object"));

        CapturedRequest schema = send(protocol, operation, clients.schema(), members, events);
        Message event = withoutInitialRequest(protocol, EventFrames.unwrapSigned(schema.body())).get(0);
        assertThat(event.getPayload())
            .isEqualTo(protocol.payloadFormat().struct("Nested", map("Foo", "foo", "Bar", 1)));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("inputStreamOperations")
    void unregisteredEventClass_failsTheCallAlike(WireProtocol protocol, String operation) {
        clients = ParityClients.create(protocol, http);
        Map<String, Object> members = protocol.inputMembers(operation);

        Function<ServiceCopy, List<Object>> events = c -> Collections.singletonList(c.unregisteredInputEvent());
        Map<String, Object> legacy = failure(protocol, operation, clients.legacy(), members, events);
        Map<String, Object> schema = failure(protocol, operation, clients.schema(), members, events);

        // The legacy marshaller lists the event classes in the order of a HashMap of classes; the schema client lists
        // them in model order. The names are the same.
        assertThat(withSortedEventClassNames(schema)).isEqualTo(withSortedEventClassNames(legacy));
        assertThat(String.valueOf(legacy)).contains("IllegalArgumentException",
                                                    "Event type should be one of the following types: [");
    }

    private static String withSortedEventClassNames(Map<String, Object> failure) {
        Matcher names = Pattern.compile("types: \\[([^\\]]*)]").matcher(String.valueOf(failure));
        StringBuffer sorted = new StringBuffer();
        while (names.find()) {
            List<String> list = new ArrayList<>(Arrays.asList(names.group(1).split(", ")));
            Collections.sort(list);
            names.appendReplacement(sorted, Matcher.quoteReplacement("types: " + list));
        }
        names.appendTail(sorted);
        return sorted.toString();
    }

    private Map<String, Object> failure(WireProtocol protocol, String operation, ServiceCopy copy,
                                        Map<String, Object> members, Function<ServiceCopy, List<Object>> eventList) {
        http.reset();
        http.respondWith(response(protocol, operation));
        Object request = copy.request(operation, members);
        Flowable<Object> events = Flowable.fromIterable(eventList.apply(copy));
        ResponseRecorder recorder = new ResponseRecorder();
        Throwable[] thrown = new Throwable[1];
        assertThatThrownBy(() -> copy.call(protocol, operation, request, events, recorder).join())
            .satisfies(t -> thrown[0] = t);
        return copy.describeThrowable(thrown[0]);
    }

    private CapturedRequest send(WireProtocol protocol, String operation, ServiceCopy copy, Map<String, Object> members,
                                 Function<ServiceCopy, List<Object>> events) throws Exception {
        http.reset();
        http.respondWith(response(protocol, operation));
        Object request = copy.request(operation, members);
        Flowable<Object> publisher = protocol.hasInputStream(operation) ? Flowable.fromIterable(events.apply(copy))
                                                                        : null;
        ResponseRecorder recorder = new ResponseRecorder();
        copy.call(protocol, operation, request, publisher, recorder).join();
        recorder.awaitStreamEnd();
        return http.onlyRequest();
    }

    /**
     * One event of each input union member with string headers only, and an implicit-payload event without payload
     * members. The RPC protocols leave out the structure payload event, which the legacy client cannot send
     * ({@link #structurePayloadEvent_legacyRpcClientCannotSendIt}).
     */
    private static List<Object> events(WireProtocol protocol, ServiceCopy copy) {
        List<Object> events = new ArrayList<>();
        events.add(copy.inputEvent("BlobEvent", map("HeaderMember", "blob", "BlobPayload",
                                                    SdkBytes.fromUtf8String("blob payload"))));
        events.add(copy.inputEvent("StringEvent", map("HeaderMember", "string", "StringPayload", "string payload")));
        if (protocol.isRest()) {
            events.add(structEvent(copy));
        }
        events.add(copy.inputEvent("ImplicitEvent", map("HeaderMember", "implicit", "Foo", "foo", "Bar", 2)));
        events.add(copy.inputEvent("ImplicitEvent", map("HeaderMember", "implicit without payload members")));
        events.add(copy.inputEvent("HeadersOnlyEvent", map("HeaderMember", "headers only")));
        events.add(copy.inputEvent("EmptyEvent", map()));
        return events;
    }

    private static Object structEvent(ServiceCopy copy) {
        return copy.inputEvent("StructEvent", map("HeaderMember", "struct", "StructPayload", map("Foo", "foo", "Bar", 1)));
    }

    private static List<Object> typedHeaderEvents(ServiceCopy copy) {
        List<Object> events = new ArrayList<>();
        events.add(copy.inputEvent("StringEvent", map("HeaderMember", "before", "StringPayload", "before")));
        events.add(copy.inputEvent("TypedHeadersEvent", map("StringHeader", "string header",
                                                            "IntegerHeader", 42,
                                                            "LongHeader", 1234567890123L,
                                                            "BooleanHeader", true)));
        events.add(copy.inputEvent("TimestampHeaderEvent", map("TimestampHeader", TIMESTAMP)));
        events.add(copy.inputEvent("StringEvent", map("HeaderMember", "after", "StringPayload", "after")));
        return events;
    }

    /**
     * The legacy client's event messages with the accepted deviations D1 to D3 (class Javadoc) applied: what the schema
     * client must send. Each deviation is asserted on the legacy message before it is applied, so a legacy change that
     * removes one is caught too. The {@code initial-request} message has none of them.
     */
    private static List<Message> legacyMessagesAsSchemaSendsThem(WireProtocol protocol, List<Message> legacy) {
        List<Message> converted = new ArrayList<>();
        legacy.forEach(m -> converted.add(legacyMessageAsSchemaSendsIt(protocol, m)));
        return converted;
    }

    private static Message legacyMessageAsSchemaSendsIt(WireProtocol protocol, Message legacy) {
        Map<String, HeaderValue> headers = new LinkedHashMap<>(legacy.getHeaders());
        if (HeaderValue.fromString("initial-request").equals(headers.get(":event-type"))) {
            assertThat(headers).doesNotContainKeys("Content-Length", "Accept", "smithy-protocol");
            return legacy;
        }
        byte[] payload = legacy.getPayload();
        String description = EventFrames.describe(legacy);
        // D1
        if (payload.length > 0) {
            assertThat(headers.remove("Content-Length")).as(description)
                                                        .isEqualTo(HeaderValue.fromString(String.valueOf(payload.length)));
        } else {
            assertThat(headers).as(description).doesNotContainKey("Content-Length");
        }
        // D2
        if (protocol == WireProtocol.RPC_V2_CBOR) {
            assertThat(headers.remove("Accept")).as(description).isEqualTo(HeaderValue.fromString("application/cbor"));
            assertThat(headers.remove("smithy-protocol")).as(description).isEqualTo(HeaderValue.fromString("rpc-v2-cbor"));
        }
        assertThat(headers).as(description).doesNotContainKeys("Accept", "smithy-protocol");
        // D3
        if (!protocol.isRest() && !headers.containsKey(":content-type")) {
            assertThat(payload).as(description).isEqualTo(protocol.payloadFormat().struct("", map()));
            headers.put(":content-type", HeaderValue.fromString(rpcMediaType(protocol)));
        }
        return new Message(headers, payload);
    }

    private static String rpcMediaType(WireProtocol protocol) {
        return protocol == WireProtocol.AWS_JSON ? "application/x-amz-json-1.1" : "application/cbor";
    }

    /**
     * Both clients sign the same number of envelopes with the same {@code :date} (the fixed signing clock).
     */
    private static void assertSameEnvelopeDates(CapturedRequest legacy, CapturedRequest schema) {
        List<HeaderValue> legacyDates = new ArrayList<>();
        EventFrames.decode(legacy.body()).forEach(m -> legacyDates.add(m.getHeaders().get(":date")));
        List<HeaderValue> schemaDates = new ArrayList<>();
        EventFrames.decode(schema.body()).forEach(m -> schemaDates.add(m.getHeaders().get(":date")));
        assertThat(schemaDates).isEqualTo(legacyDates)
                               .allSatisfy(d -> assertThat(d).isEqualTo(HeaderValue.fromTimestamp(
                                   ParityClients.SIGNING_INSTANT)));
    }

    private static List<Message> withoutInitialRequest(WireProtocol protocol, List<Message> messages) {
        return protocol.isRest() ? messages : messages.subList(1, messages.size());
    }

    /**
     * A successful response: an empty event stream for an operation with an output stream (with an empty
     * {@code initial-response} message for RPC), else the protocol's empty output body.
     */
    static ScriptedResponse response(WireProtocol protocol, String operation) {
        ScriptedResponse.Builder response = ScriptedResponse.builder()
                                                            .header("x-amzn-RequestId", "request-id")
                                                            .header("x-amz-id-2", "extended-request-id");
        if (protocol == WireProtocol.RPC_V2_CBOR) {
            response.header("smithy-protocol", "rpc-v2-cbor");
        }
        PayloadFormat format = protocol.payloadFormat();
        if (protocol.hasOutputStream(operation)) {
            response.header("Content-Type", "application/vnd.amazon.eventstream");
            if (!protocol.isRest()) {
                response.body(EventFrames.event("initial-response")
                                         .payload(format.contentType(), format.struct("initial-response", map()))
                                         .frame());
            }
        } else {
            response.header("Content-Type", protocol == WireProtocol.AWS_JSON ? "application/x-amz-json-1.1"
                                                                              : format.contentType());
            response.body(ByteBuffer.wrap(format.struct(operation + "Response", map("Result", "ok"))));
        }
        return response.build();
    }

    private static void assertSameRequestLine(CapturedRequest legacy, CapturedRequest schema) {
        SdkHttpRequest l = legacy.request();
        SdkHttpRequest s = schema.request();
        assertThat(s.method()).isEqualTo(l.method());
        assertThat(s.getUri()).isEqualTo(l.getUri());
    }

    static Map<String, Object> map(Object... keysAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }

    private static byte[] bytes(String text) {
        return text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
}
