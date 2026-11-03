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

import static java.util.Arrays.asList;
import static java.util.Collections.emptyList;
import static java.util.Collections.singletonMap;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * The four protocols of the module's models, with the operations and the non-stream members each model has. The
 * legacy and schema copies of a model have the same operations and members.
 */
enum WireProtocol {
    REST_JSON("RestJson", true, PayloadFormat.JSON,
              asList("InputStream", "DuplexStream", "StreamOnly"),
              asList("OutputStream", "DuplexStream", "StreamOnly")),
    // The legacy restXml generator has no event-stream input, so the restXml models have output streams only.
    REST_XML("RestXml", true, PayloadFormat.XML,
             emptyList(),
             asList("OutputStream", "StreamOnlyOutput")),
    AWS_JSON("Json", false, PayloadFormat.JSON,
             asList("InputStream", "DuplexStream", "StreamOnly"),
             asList("OutputStream", "DuplexStream", "StreamOnly")),
    RPC_V2_CBOR("RpcV2Cbor", false, PayloadFormat.CBOR,
                asList("InputStream", "DuplexStream", "StreamOnly"),
                asList("OutputStream", "DuplexStream", "StreamOnly"));

    private final String serviceIdSuffix;
    private final boolean rest;
    private final PayloadFormat payloadFormat;
    private final List<String> inputStreamOperations;
    private final List<String> outputStreamOperations;

    WireProtocol(String serviceIdSuffix, boolean rest, PayloadFormat payloadFormat, List<String> inputStreamOperations,
                 List<String> outputStreamOperations) {
        this.serviceIdSuffix = serviceIdSuffix;
        this.rest = rest;
        this.payloadFormat = payloadFormat;
        this.inputStreamOperations = inputStreamOperations;
        this.outputStreamOperations = outputStreamOperations;
    }

    String legacyServiceId() {
        return "LegacyEventStream" + serviceIdSuffix;
    }

    String schemaServiceId() {
        return "SchemaEventStream" + serviceIdSuffix;
    }

    /**
     * Whether the protocol binds the non-stream members to HTTP (restJson1, restXml), rather than sending them in the
     * {@code initial-request} and {@code initial-response} messages (awsJson1_1, rpcv2Cbor).
     */
    boolean isRest() {
        return rest;
    }

    PayloadFormat payloadFormat() {
        return payloadFormat;
    }

    List<String> inputStreamOperations() {
        return inputStreamOperations;
    }

    List<String> outputStreamOperations() {
        return outputStreamOperations;
    }

    boolean hasInputStream(String operation) {
        return inputStreamOperations.contains(operation);
    }

    boolean hasOutputStream(String operation) {
        return outputStreamOperations.contains(operation);
    }

    /**
     * The non-stream input members of the operation, with a value: an HTTP header for REST, a member of the
     * {@code initial-request} message or of the JSON or CBOR body for RPC.
     */
    Map<String, Object> inputMembers(String operation) {
        switch (operation) {
            case "InputStream":
            case "DuplexStream":
                return singletonMap(rest ? "InitialHeader" : "InitialMember", "initial");
            case "OutputStream":
                return singletonMap(rest ? "RequestHeader" : "RequestMember", "request");
            default:
                return Collections.emptyMap();
        }
    }

    /**
     * The non-stream output member of the operation, if it has one: the {@code X-Response-Header} HTTP header for REST,
     * a member of the {@code initial-response} message for RPC.
     */
    String outputMember(String operation) {
        switch (operation) {
            case "OutputStream":
            case "DuplexStream":
                return rest ? "ResponseHeader" : "InitialMember";
            default:
                return null;
        }
    }

    @Override
    public String toString() {
        return serviceIdSuffix;
    }
}
