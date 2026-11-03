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

package software.amazon.awssdk.codegen.poet.schema;

import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.CodeBlock;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.model.intermediate.MemberModel;
import software.amazon.awssdk.codegen.model.intermediate.OperationModel;
import software.amazon.awssdk.codegen.model.intermediate.ShapeModel;
import software.amazon.awssdk.codegen.poet.eventstream.EventStreamUtils;
import software.amazon.smithy.model.shapes.ShapeId;

/**
 * Decides which generated client methods serialize with the client protocol, through the marshaller and response
 * handlers of the client's {@code ClientProtocolHandlers} adapters ({@code clientProtocol.executionParams(
 * <Svc>Operations.op())}), instead of generated marshallers and unmarshallers.
 *
 * <p>A client is routed when its default protocol has a {@code ClientProtocolFactory} ({@link ClientProtocolSelection}),
 * so the configuration's {@code CLIENT_PROTOCOL} can serialize every call. Within such a client, an operation is routed
 * unless it needs something the client protocols or the generated classes do not have yet
 * ({@link #legacyReason(OperationModel)}); those operations keep their generated marshaller and response handlers.
 */
@SdkInternalApi
public final class SchemaOperationRouting {
    /**
     * The protocols whose client protocol binds a {@code @streaming} blob {@code @httpPayload} member.
     */
    private static final Set<ShapeId> HTTP_BINDING_PROTOCOLS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        ShapeId.from("aws.protocols#restJson1"), ShapeId.from("aws.protocols#restXml"))));

    /**
     * The protocols whose client protocol has no event stream encoder or decoders.
     */
    private static final Set<ShapeId> NO_EVENT_STREAM_PROTOCOLS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        ShapeId.from("aws.protocols#awsQuery"), ShapeId.from("aws.protocols#ec2Query"))));

    private final OperationsClassSpec operations;
    private final ClassName operationsClass;
    private final Map<ShapeId, String> operationFields;
    private final SchemaSerdeModel serde;
    private final Set<ShapeId> errorsWithoutSerde;
    private final ShapeId defaultProtocol;

    private SchemaOperationRouting(OperationsClassSpec operations, SchemaSerdeModel serde, ShapeId defaultProtocol) {
        this.operations = operations;
        this.operationsClass = operations.className();
        this.operationFields = operations.operationFields();
        this.serde = serde;
        this.defaultProtocol = defaultProtocol;
        Set<ShapeId> withSerde = new HashSet<>();
        for (SchemaSerdeModel.Entry entry : serde.entries().values()) {
            if (entry.shapeId() != null) {
                withSerde.add(entry.shapeId());
            }
        }
        Set<ShapeId> missing = new TreeSet<>(operations.registeredErrors());
        missing.removeAll(withSerde);
        this.errorsWithoutSerde = missing;
    }

    /**
     * @param model the intermediate model
     * @param schemaCodegen the model's prepared schema generator, or null if the model gets no schemas
     * @return the routing of the model's client, or empty if no operation of the client is routed (the client has no
     *     runtime protocol selection or no schemas)
     */
    public static Optional<SchemaOperationRouting> forClient(IntermediateModel model, SchemaCodegen schemaCodegen) {
        if (schemaCodegen == null) {
            return Optional.empty();
        }
        return ClientProtocolSelection.forModel(model)
                                      .map(selection -> new SchemaOperationRouting(schemaCodegen.operations(),
                                                                                   schemaCodegen.serde(),
                                                                                   selection.defaultProtocol()));
    }

    /**
     * Whether the model is a schema-based service: its client is routed and every operation of the model, including the
     * event-stream operations that only the async client has methods for, uses schema-based serialization. Such
     * a service generates no per-operation serde components: no {@code transform} marshallers, and no legacy protocol
     * factory configuration in its client builder.
     *
     * @param model the intermediate model
     * @param schemaCodegen the model's prepared schema generator, or null if the model gets no schemas
     * @return whether no operation of the model keeps a marshaller and response handlers
     */
    public static boolean routesEveryOperation(IntermediateModel model, SchemaCodegen schemaCodegen) {
        return forClient(model, schemaCodegen).map(r -> !r.hasLegacyOperations(model.getOperations().values()))
                                              .orElse(false);
    }

    /**
     * @param operation an operation of the client
     * @return whether its client methods use schema-based serialization
     */
    public boolean routes(OperationModel operation) {
        return legacyReason(operation) == null;
    }

    /**
     * @param operations the operations the client class generates methods for
     * @return whether any of them keeps the marshaller and response handlers
     */
    public boolean hasLegacyOperations(Collection<OperationModel> operations) {
        return operations.stream().anyMatch(o -> !routes(o));
    }

    /**
     * Why an operation stays on the legacy path, or null if it is routed.
     *
     * <ul>
     *     <li>Event-stream input or output when the default protocol has no event streams (awsQuery, ec2Query), or when
     *     an event or error member of the event stream has no class with schema serde members
     *     ({@link SchemaSerdeModel}), which the client protocol's event encoder and decoders build and read.</li>
     *     <li>A streaming blob input or output when the default protocol has no HTTP bindings (awsJson1_0, awsJson1_1,
     *     rpcv2Cbor, awsQuery, ec2Query): Smithy binds a streaming blob only through {@code @httpPayload}, so those client
     *     protocols reject it; no AWS service models one. The restJson1 and restXml protocols bind it.</li>
     *     <li>The input or output class has no schema serde members ({@link SchemaSerdeModel}), so the protocol cannot
     *     serialize or build it.</li>
     *     <li>An error class of the service has no schema serde members: the service-wide error registry can resolve
     *     any of its errors for any operation, and it cannot build that class.</li>
     * </ul>
     *
     * @param operation an operation of the client
     * @return the reason, or null
     */
    public String legacyReason(OperationModel operation) {
        if (operation.hasEventStreamInput() || operation.hasEventStreamOutput()) {
            String reason = eventStreamReason(operation);
            if (reason != null) {
                return reason;
            }
        }
        if (hasStreamingBlob(operation) && !HTTP_BINDING_PROTOCOLS.contains(defaultProtocol)) {
            return "streaming blob members are bound only by HTTP binding protocols, not " + defaultProtocol;
        }
        if (operation.operationId() == null || !operationFields.containsKey(operation.operationId())) {
            return "the operation has no field in " + operationsClass.simpleName();
        }
        if (serde.operation(operation.operationId()) == null) {
            return "the input or output class has no schema serde members";
        }
        if (!errorsWithoutSerde.isEmpty()) {
            return "the error classes of " + errorsWithoutSerde + " have no schema serde members";
        }
        return null;
    }

    /**
     * Why an operation with an event stream stays on the legacy path for its event streams, or null: the default
     * protocol has no event streams, or an event or error member of the input or output event stream has no class
     * with schema serde members, which the client protocol's event encoder and decoders need.
     */
    private String eventStreamReason(OperationModel operation) {
        if (NO_EVENT_STREAM_PROTOCOLS.contains(defaultProtocol)) {
            return "the " + defaultProtocol + " client protocol has no event streams";
        }
        if (operation.hasEventStreamInput()) {
            String reason = eventClassesReason(EventStreamUtils.getEventStreamInRequest(operation.getInputShape()));
            if (reason != null) {
                return reason;
            }
        }
        if (operation.hasEventStreamOutput()) {
            return eventClassesReason(EventStreamUtils.getEventStreamInResponse(operation.getOutputShape()));
        }
        return null;
    }

    private String eventClassesReason(ShapeModel eventStream) {
        Set<String> missing = new TreeSet<>();
        for (MemberModel member : eventStream.getMembers()) {
            ShapeModel memberShape = member.getShape();
            if (memberShape != null && serde.entry(memberShape.getShapeName()) == null) {
                missing.add(memberShape.getShapeName());
            }
        }
        if (missing.isEmpty()) {
            return null;
        }
        return "the event classes of " + eventStream.getShapeName() + " (" + String.join(", ", missing)
               + ") have no schema serde members";
    }

    /**
     * Whether the operation's client methods take or return a stream, or its input or output has a streaming blob
     * member, which the client protocol would see in the schema.
     */
    private static boolean hasStreamingBlob(OperationModel operation) {
        return operation.hasStreamingInput() || operation.hasStreamingOutput()
               || hasStreamingMember(operation.getInputShape()) || hasStreamingMember(operation.getOutputShape());
    }

    private static boolean hasStreamingMember(ShapeModel shape) {
        return shape != null && shape.getMembers().stream().anyMatch(m -> m.getHttp().getIsStreaming());
    }

    /**
     * @param operation a routed operation
     * @return the expression of its {@code ApiOperation}, such as {@code CloudWatchOperations.getDashboard()}; its form
     *     depends on the {@linkplain OperationsClassSpec#operationReference operation shape}
     * @throws IllegalArgumentException if the operation is not routed
     */
    public CodeBlock operationReference(OperationModel operation) {
        String reason = legacyReason(operation);
        if (reason != null) {
            throw new IllegalArgumentException("Operation " + operation.getOperationName() + " is not routed through "
                                               + operationsClass.simpleName() + ": " + reason);
        }
        return operations.operationReference(operation.operationId());
    }

    /**
     * @param operation a routed operation
     * @return whether {@code ApiOperation.name()}, which {@code ClientProtocolHandlers.executionParams} sets as the
     *     operation name, differs from the client's operation name, so the generated call must set the client's name
     *     after it
     */
    public boolean renamesOperation(OperationModel operation) {
        return operation.operationId() != null
               && !operation.operationId().getName().equals(operation.getOperationName());
    }

    /**
     * @return the {@code <Svc>Operations} class
     */
    public ClassName operationsClass() {
        return operationsClass;
    }
}
