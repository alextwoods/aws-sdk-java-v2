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

package software.amazon.awssdk.codegen.poet.protocoltest;

import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.CodeBlock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Assertions;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.model.intermediate.MemberModel;
import software.amazon.awssdk.codegen.model.intermediate.OperationModel;
import software.amazon.awssdk.codegen.model.intermediate.ShapeModel;
import software.amazon.awssdk.codegen.poet.PoetExtension;
import software.amazon.awssdk.codegen.poet.eventstream.EventStreamUtils;
import software.amazon.awssdk.codegen.poet.model.EventStreamSpecHelper;
import software.amazon.awssdk.core.async.SdkPublisher;
import software.amazon.smithy.model.Model;
import software.amazon.smithy.model.node.Node;
import software.amazon.smithy.model.node.ObjectNode;
import software.amazon.smithy.model.node.StringNode;
import software.amazon.smithy.model.shapes.MemberShape;
import software.amazon.smithy.model.shapes.OperationShape;
import software.amazon.smithy.model.shapes.Shape;
import software.amazon.smithy.model.shapes.ShapeId;
import software.amazon.smithy.model.traits.StreamingTrait;
import software.amazon.smithy.protocoltests.traits.HttpRequestTestCase;
import software.amazon.smithy.protocoltests.traits.TestFailureExpectation;
import software.amazon.smithy.protocoltests.traits.eventstream.Event;
import software.amazon.smithy.protocoltests.traits.eventstream.EventHeaderValue;
import software.amazon.smithy.protocoltests.traits.eventstream.EventStreamTestCase;
import software.amazon.smithy.protocoltests.traits.eventstream.EventType;

/**
 * Generates the body of the test method for one Smithy {@code eventStreamTests} case, run through an
 * {@code AsyncProtocolTestHarness} held in the class's {@code HARNESS} field.
 *
 * <p>A case checks one side of the stream:
 *
 * <ul>
 *     <li>Request side (request events or an {@code initialRequest}): the async client method is called with the input
 *     built from {@code initialRequestParams} and a finite publisher of the events built from each event's
 *     {@code params} (through the union's {@code <member>Builder()} methods); the captured HTTP request is checked
 *     against {@code initialRequest} with {@code ProtocolAsserts}, and each event message the client sent against the
 *     case event with {@code EventStreamAsserts}.</li>
 *     <li>Response side (response events, an {@code initialResponse} or {@code initialResponseParams}): the transport
 *     answers with the {@code initialResponse} status and headers and, as the body, the concatenated {@code bytes} of the
 *     events (or the {@code initialResponse} body). An {@code EventStreamRecorder} records the generated response
 *     handler's callbacks; on success the initial response and the events are compared with
 *     {@code ProtocolAsserts.outputEquals}. A {@code failure} expectation asserts the call fails with the generated
 *     exception class of its {@code errorId}, or with any exception.</li>
 * </ul>
 *
 * Only the HTTP binding protocols ({@code restJson1}, {@code restXml}) are generated: there the initial request and
 * response are the HTTP request and response. A case that cannot be expressed this way throws
 * {@link UngeneratableCaseException} with the reason.
 */
@SdkInternalApi
final class EventStreamCaseGenerator {
    /** The protocols whose initial request and response members travel in the HTTP request and response. */
    private static final Set<ShapeId> HTTP_BINDING_PROTOCOLS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
        ShapeId.from("aws.protocols#restJson1"),
        ShapeId.from("aws.protocols#restXml"))));

    private static final int DEFAULT_STATUS = 200;

    private final IntermediateModel intermediateModel;
    private final Model model;
    private final ShapeValueLiteralGenerator literals;
    private final PoetExtension poetExtensions;
    private final String harness;

    EventStreamCaseGenerator(IntermediateModel intermediateModel, ShapeValueLiteralGenerator literals, String harness) {
        this.intermediateModel = intermediateModel;
        this.model = intermediateModel.smithyModel();
        this.literals = literals;
        this.poetExtensions = new PoetExtension(intermediateModel);
        this.harness = harness;
    }

    CodeBlock body(EventStreamTestCase testCase, OperationShape operationShape, OperationModel operation) {
        if (!operation.hasEventStreamInput() && !operation.hasEventStreamOutput()) {
            throw new UngeneratableCaseException("operation " + operationShape.getId().getName()
                                                 + " has no event stream");
        }
        if (!HTTP_BINDING_PROTOCOLS.contains(testCase.getProtocol())) {
            throw new UngeneratableCaseException("event stream cases are generated for the HTTP binding protocols "
                                                 + HTTP_BINDING_PROTOCOLS + " only; " + testCase.getProtocol()
                                                 + " sends initial-request and initial-response messages, which the "
                                                 + "generator does not model");
        }
        List<Event> requestEvents = events(testCase, EventType.REQUEST);
        List<Event> responseEvents = events(testCase, EventType.RESPONSE);
        boolean requestSide = !requestEvents.isEmpty() || testCase.getInitialRequest().isPresent();
        boolean responseSide = !responseEvents.isEmpty() || testCase.getInitialResponse().isPresent()
                               || testCase.getInitialResponseParams().isPresent();
        if (requestSide && responseSide) {
            throw new UngeneratableCaseException("the case has both request and response events or initial messages; "
                                                 + "a generated test checks one side of the stream");
        }
        if (responseSide) {
            return responseBody(testCase, responseEvents, operationShape, operation);
        }
        if (requestSide || testCase.getInitialRequestParams().isPresent()) {
            return requestBody(testCase, requestEvents, operationShape, operation);
        }
        throw new UngeneratableCaseException("the case has no events and no initial request or response");
    }

    private static List<Event> events(EventStreamTestCase testCase, EventType type) {
        return testCase.getEvents().stream().filter(e -> e.getType() == type).collect(Collectors.toList());
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Request side
    // ---------------------------------------------------------------------------------------------------------------

    private CodeBlock requestBody(EventStreamTestCase testCase, List<Event> requestEvents, OperationShape operationShape,
                                  OperationModel operation) {
        if (testCase.getExpectation().isFailure()) {
            throw new UngeneratableCaseException("the case expects the client to fail while sending, which a captured "
                                                 + "request cannot show");
        }
        if (!requestEvents.isEmpty() && !operation.hasEventStreamInput()) {
            throw new UngeneratableCaseException("the case has request events, but operation "
                                                 + operationShape.getId().getName() + " has no input event stream");
        }
        Optional<HttpRequestTestCase> initialRequest = testCase.getInitialRequest().map(n -> initialRequest(testCase, n));
        CodeBlock.Builder code = CodeBlock.builder();
        addInput(code, testCase, operationShape, operation);
        if (operation.hasEventStreamInput()) {
            ShapeModel union = EventStreamUtils.getEventStreamInRequest(operation.getInputShape());
            Shape smithyUnion = streamUnion(operationShape.getInputShape());
            List<CodeBlock> events = new ArrayList<>();
            for (int i = 0; i < requestEvents.size(); i++) {
                String path = "events[" + i + "]";
                ObjectNode params = requestEvents.get(i).getParams().orElseThrow(
                    () -> new UngeneratableCaseException(path + " has no params, so there is no modeled event to "
                                                         + "publish"));
                events.add(eventLiteral(union, smithyUnion, params, path + ".params"));
            }
            addPublisher(code, union, events);
        }
        if (operation.hasEventStreamOutput()) {
            addRecorderAndHandler(code, operation);
        }
        String endpoint = ProtocolTestGenerator.endpoint(initialRequest.flatMap(HttpRequestTestCase::getHost));
        code.addStatement("$T request = $N.captureRequest(c -> c.$N($L), $S)", ProtocolTestRuntimeTypes.CAPTURED_REQUEST,
                          harness, operation.getMethodName(), callArguments(operation), endpoint);
        initialRequest.ifPresent(r -> ProtocolTestGenerator.addRequestAssertions(code, r));
        if (operation.hasEventStreamInput()) {
            List<CodeBlock> expected = new ArrayList<>();
            for (int i = 0; i < requestEvents.size(); i++) {
                expected.add(expectedEvent(requestEvents.get(i), "events[" + i + "]"));
            }
            code.addStatement("$T.eventsMatch($T.events(request.body()), $L)", ProtocolTestRuntimeTypes.EVENT_STREAM_ASSERTS,
                              ProtocolTestRuntimeTypes.EVENT_STREAM_FRAMES,
                              list(ProtocolTestRuntimeTypes.EXPECTED_EVENT, expected));
        }
        return code.build();
    }

    /**
     * The case {@code initialRequest} (an {@code InitialHttpRequest}) as an HTTP request test case, so it is asserted like
     * an {@code httpRequestTests} case.
     */
    private static HttpRequestTestCase initialRequest(EventStreamTestCase testCase, ObjectNode node) {
        try {
            return HttpRequestTestCase.fromNode(withCaseIdentity(testCase, node));
        } catch (RuntimeException e) {
            throw new UngeneratableCaseException("initialRequest is not a valid HTTP request: " + e.getMessage());
        }
    }

    /**
     * An expression of an {@code ExpectedEvent} with the event's typed headers, header names and body.
     */
    private static CodeBlock expectedEvent(Event event, String path) {
        CodeBlock.Builder code = CodeBlock.builder().add("$T.builder()$>$>", ProtocolTestRuntimeTypes.EXPECTED_EVENT);
        event.getHeaders().forEach((name, value) -> code.add("\n.header($S, $L)", name,
                                                             headerValue(value, path + ".headers." + name)));
        if (!event.getForbidHeaders().isEmpty()) {
            code.add("\n.forbidHeaders($L)", ProtocolTestGenerator.stringList(event.getForbidHeaders()));
        }
        if (!event.getRequireHeaders().isEmpty()) {
            code.add("\n.requireHeaders($L)", ProtocolTestGenerator.stringList(event.getRequireHeaders()));
        }
        event.getBody().ifPresent(body -> code.add("\n.body($S, $S)", body, event.getBodyMediaType().orElse(null)));
        return code.add("\n.build()$<$<").build();
    }

    private static CodeBlock headerValue(EventHeaderValue<?> value, String path) {
        ClassName type = ProtocolTestRuntimeTypes.HEADER_VALUE;
        switch (value.getType()) {
            case BOOLEAN:
                return CodeBlock.of("$T.fromBoolean($L)", type, value.asBoolean());
            case BYTE:
                return CodeBlock.of("$T.fromByte((byte) $L)", type, value.asByte());
            case SHORT:
                return CodeBlock.of("$T.fromShort((short) $L)", type, value.asShort());
            case INTEGER:
                return CodeBlock.of("$T.fromInteger($L)", type, value.asInteger());
            case LONG:
                return CodeBlock.of("$T.fromLong($LL)", type, value.asLong());
            case BLOB:
                return CodeBlock.of("$T.fromByteArray($T.getDecoder().decode($S))", type, Base64.class,
                                    Base64.getEncoder().encodeToString(value.asBlob()));
            case STRING:
                return CodeBlock.of("$T.fromString($S)", type, value.asString());
            case TIMESTAMP:
                Instant instant = value.asTimestamp();
                if (instant.getNano() % 1_000_000 != 0) {
                    throw new UngeneratableCaseException(path + " has sub-millisecond precision, which an event header "
                                                         + "timestamp cannot hold: " + instant);
                }
                return CodeBlock.of("$T.fromTimestamp($T.ofEpochMilli($LL))", type, Instant.class, instant.toEpochMilli());
            default:
                throw new UngeneratableCaseException(path + " has the header type " + value.getType()
                                                     + ", which has no HeaderValue literal");
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Response side
    // ---------------------------------------------------------------------------------------------------------------

    private CodeBlock responseBody(EventStreamTestCase testCase, List<Event> responseEvents, OperationShape operationShape,
                                   OperationModel operation) {
        if (!operation.hasEventStreamOutput()) {
            throw new UngeneratableCaseException("the case checks the response, but operation "
                                                 + operationShape.getId().getName() + " has no output event stream");
        }
        Optional<InitialResponse> initialResponse = testCase.getInitialResponse().map(InitialResponse::fromNode);
        CodeBlock.Builder code = CodeBlock.builder();
        code.addStatement("$T response = $L", ProtocolTestRuntimeTypes.STUBBED_RESPONSE,
                          stubbedResponse(initialResponse, responseEvents));
        addInput(code, testCase, operationShape, operation);
        if (operation.hasEventStreamInput()) {
            addPublisher(code, EventStreamUtils.getEventStreamInRequest(operation.getInputShape()),
                         Collections.emptyList());
        }
        addRecorderAndHandler(code, operation);
        CodeBlock call = CodeBlock.of("c -> c.$N($L)", operation.getMethodName(), callArguments(operation));
        if (testCase.getExpectation().isFailure()) {
            ClassName failure = testCase.getExpectation().getFailure()
                                        .flatMap(TestFailureExpectation::getErrorId)
                                        .map(this::exceptionClass)
                                        .orElse(ClassName.get(Exception.class));
            code.addStatement("$T.assertThrows($T.class, () -> $N.respondWith(response, $L))", Assertions.class, failure,
                              harness, call);
            return code.build();
        }
        ShapeModel union = EventStreamUtils.getEventStreamInResponse(operation.getOutputShape());
        Shape smithyUnion = streamUnion(operationShape.getOutputShape());
        List<CodeBlock> expected = new ArrayList<>();
        for (int i = 0; i < responseEvents.size(); i++) {
            String path = "events[" + i + "]";
            ObjectNode params = responseEvents.get(i).getParams().orElseThrow(
                () -> new UngeneratableCaseException(path + " has no params, so there is no modeled event to expect"));
            expected.add(eventLiteral(union, smithyUnion, params, path + ".params"));
        }
        code.addStatement("$N.respondWith(response, $L)", harness, call);
        code.addStatement("recorder.assertSucceeded()");
        testCase.getInitialResponseParams().ifPresent(params -> {
            ShapeModel output = operation.getOutputShape();
            code.addStatement("$T.outputEquals($L, recorder.response())", ProtocolTestRuntimeTypes.PROTOCOL_ASSERTS,
                              literals.structure(output, model.expectShape(operationShape.getOutputShape()), params,
                                                 false, true, "initialResponseParams"));
        });
        code.addStatement("$T.outputEquals($L, recorder.events())", ProtocolTestRuntimeTypes.PROTOCOL_ASSERTS,
                          list(literals.modelClass(union), expected));
        return code.build();
    }

    /**
     * The transport's response: the initial response status and headers, with the case events' {@code bytes} (or the
     * initial response body) as the body.
     */
    private static CodeBlock stubbedResponse(Optional<InitialResponse> initialResponse, List<Event> events) {
        int status = initialResponse.map(r -> r.code).orElse(DEFAULT_STATUS);
        CodeBlock headers = ProtocolTestGenerator.stringMap(initialResponse.map(r -> r.headers)
                                                                           .orElse(Collections.emptyMap()));
        Optional<String> body = initialResponse.flatMap(r -> r.body);
        ClassName stubbed = ProtocolTestRuntimeTypes.STUBBED_RESPONSE;
        if (!events.isEmpty()) {
            if (body.isPresent()) {
                throw new UngeneratableCaseException("the case sets both an initialResponse body and response events");
            }
            CodeBlock.Builder frames = CodeBlock.builder();
            for (int i = 0; i < events.size(); i++) {
                String path = "events[" + i + "]";
                byte[] bytes = events.get(i).getBytes().orElseThrow(
                    () -> new UngeneratableCaseException(path + " has no bytes to send"));
                frames.add(i == 0 ? "$S" : ", $S", Base64.getEncoder().encodeToString(bytes));
            }
            return CodeBlock.of("$T.create($L, $L, $T.fromBase64($L))", stubbed, status, headers,
                                ProtocolTestRuntimeTypes.EVENT_STREAM_FRAMES, frames.build());
        }
        if (body.isPresent()) {
            return CodeBlock.of("$T.fromTestCase($L, $L, $S, $S)", stubbed, status, headers, body.get(),
                                initialResponse.flatMap(r -> r.bodyMediaType).orElse(null));
        }
        return CodeBlock.of("$T.create($L, $L, new byte[0])", stubbed, status, headers);
    }

    private ClassName exceptionClass(ShapeId errorId) {
        ShapeModel error = intermediateModel.getShape(errorId);
        if (error == null) {
            throw new UngeneratableCaseException("error " + errorId + " has no generated exception class");
        }
        return literals.modelClass(error);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Shared
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * {@code input}: the operation input built from {@code initialRequestParams}, or an empty input.
     */
    private void addInput(CodeBlock.Builder code, EventStreamTestCase testCase, OperationShape operationShape,
                          OperationModel operation) {
        ShapeModel input = operation.getInputShape();
        ObjectNode params = testCase.getInitialRequestParams().orElse(Node.objectNode());
        code.addStatement("$T input = $L", literals.modelClass(input),
                          literals.structure(input, model.expectShape(operationShape.getInputShape()), params, false, true,
                                             "initialRequestParams"));
    }

    /**
     * {@code events}: a finite publisher of the input events.
     */
    private void addPublisher(CodeBlock.Builder code, ShapeModel union, List<CodeBlock> events) {
        ClassName unionClass = literals.modelClass(union);
        code.addStatement("$T<$T> events = $T.fromIterable($L)", SdkPublisher.class, unionClass, SdkPublisher.class,
                          list(unionClass, events));
    }

    /**
     * {@code recorder} and {@code handler}: the operation's generated response handler, built to report every callback
     * to an {@code EventStreamRecorder}.
     */
    private void addRecorderAndHandler(CodeBlock.Builder code, OperationModel operation) {
        ClassName recorder = ProtocolTestRuntimeTypes.EVENT_STREAM_RECORDER;
        ClassName handler = poetExtensions.eventStreamResponseHandlerType(operation);
        code.addStatement("$T<$T, $T> recorder = new $T<>()", recorder, poetExtensions.responsePojoType(operation),
                          literals.modelClass(EventStreamUtils.getEventStreamInResponse(operation.getOutputShape())),
                          recorder);
        code.addStatement("$T handler = $T.builder()$>$>\n.onResponse(recorder::responseReceived)\n"
                          + ".subscriber(recorder::event)\n.onError(recorder::exceptionOccurred)\n"
                          + ".onComplete(recorder::complete)\n.build()$<$<", handler, handler);
    }

    /**
     * The client method's arguments: {@code input}, then {@code events} for an input stream and {@code handler} for an
     * output stream.
     */
    private static CodeBlock callArguments(OperationModel operation) {
        CodeBlock.Builder arguments = CodeBlock.builder().add("input");
        if (operation.hasEventStreamInput()) {
            arguments.add(", events");
        }
        if (operation.hasEventStreamOutput()) {
            arguments.add(", handler");
        }
        return arguments.build();
    }

    /**
     * An expression that builds the event set in {@code params} (one union member) through the union's builder method
     * for that member.
     */
    private CodeBlock eventLiteral(ShapeModel union, Shape smithyUnion, ObjectNode params, String path) {
        if (params.size() != 1) {
            throw new UngeneratableCaseException(path + " sets " + params.size() + " members of " + smithyUnion.getId()
                                                 + " instead of one event");
        }
        Map.Entry<StringNode, Node> entry = params.getMembers().entrySet().iterator().next();
        String name = entry.getKey().getValue();
        String memberPath = path + "." + name;
        MemberShape member = smithyUnion.getMember(name).orElseThrow(
            () -> new UngeneratableCaseException(memberPath + " is not a member of " + smithyUnion.getId()));
        Optional<MemberModel> event = EventStreamUtils.getEventMembers(union)
                                                      .filter(m -> name.equals(m.getC2jName()))
                                                      .findFirst();
        if (!event.isPresent()) {
            throw new UngeneratableCaseException(
                memberPath + " is not an event of the generated " + union.getShapeName() + " union: event stream "
                + "unions have no error members in the SDK (legacy and schema codegen exclude them), so a client "
                + "cannot publish or receive " + member.getTarget() + " as an event");
        }
        if (!entry.getValue().isObjectNode()) {
            throw new UngeneratableCaseException(memberPath + " is not an object");
        }
        EventStreamSpecHelper helper = new EventStreamSpecHelper(union, intermediateModel);
        CodeBlock builder = CodeBlock.of("$T.$N()", literals.modelClass(union),
                                         helper.eventBuilderMethodName(event.get()));
        return literals.event(builder, event.get().getShape(), model.expectShape(member.getTarget()),
                              entry.getValue().expectObjectNode(), memberPath);
    }

    /**
     * The {@code @streaming} union an input or output structure holds.
     */
    private Shape streamUnion(ShapeId structure) {
        return model.expectShape(structure).members().stream()
                    .map(m -> model.expectShape(m.getTarget()))
                    .filter(s -> s.isUnionShape() && s.hasTrait(StreamingTrait.class))
                    .findFirst()
                    .orElseThrow(() -> new UngeneratableCaseException(structure + " has no event stream member"));
    }

    private static CodeBlock list(ClassName elementType, List<CodeBlock> elements) {
        if (elements.isEmpty()) {
            return CodeBlock.of("$T.<$T>emptyList()", Collections.class, elementType);
        }
        CodeBlock.Builder code = CodeBlock.builder().add("$T.<$T>asList(", Arrays.class, elementType);
        for (int i = 0; i < elements.size(); i++) {
            code.add(i == 0 ? "$L" : ", $L", elements.get(i));
        }
        return code.add(")").build();
    }

    private static ObjectNode withCaseIdentity(EventStreamTestCase testCase, ObjectNode node) {
        return node.withMember("id", testCase.getId())
                   .withMember("protocol", testCase.getProtocol().toString())
                   .withMember("params", Node.objectNode());
    }

    /**
     * The case {@code initialResponse}, an {@code InitialHttpResponse}: the status code, headers and body the client
     * receives. ({@code HttpResponseTestCase} cannot be built from a node outside its package.)
     */
    private static final class InitialResponse {
        private static final Set<String> MEMBERS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            "code", "headers", "body", "bodyMediaType")));

        private final int code;
        private final Map<String, String> headers;
        private final Optional<String> body;
        private final Optional<String> bodyMediaType;

        private InitialResponse(int code, Map<String, String> headers, Optional<String> body,
                                Optional<String> bodyMediaType) {
            this.code = code;
            this.headers = headers;
            this.body = body;
            this.bodyMediaType = bodyMediaType;
        }

        private static InitialResponse fromNode(ObjectNode node) {
            for (String member : node.getMembers().keySet().stream().map(StringNode::getValue)
                                     .collect(Collectors.toList())) {
                if (!MEMBERS.contains(member)) {
                    throw new UngeneratableCaseException("initialResponse." + member + " is not supported; the "
                                                         + "generator reads " + MEMBERS);
                }
            }
            try {
                int code = node.expectNumberMember("code").getValue().intValue();
                Map<String, String> headers = new LinkedHashMap<>();
                node.getObjectMember("headers").ifPresent(h -> h.getMembers().forEach(
                    (name, value) -> headers.put(name.getValue(), value.expectStringNode().getValue())));
                return new InitialResponse(code, headers, node.getStringMember("body").map(StringNode::getValue),
                                           node.getStringMember("bodyMediaType").map(StringNode::getValue));
            } catch (RuntimeException e) {
                throw new UngeneratableCaseException("initialResponse is not a valid HTTP response: " + e.getMessage());
            }
        }
    }
}
