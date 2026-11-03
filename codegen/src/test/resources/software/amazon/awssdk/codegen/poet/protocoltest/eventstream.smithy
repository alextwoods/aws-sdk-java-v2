$version: "2.0"

namespace demo.eventstream

use aws.api#service
use aws.protocols#restJson1
use smithy.test#InitialHttpRequest
use smithy.test#InitialHttpResponse
use smithy.test#eventStreamTests

/// No auth trait: the generated tests use anonymous credentials, so the event stream bodies are not signed.
@service(sdkId: "EventDemo")
@restJson1
service EventDemo {
    version: "2024-01-01"
    operations: [PublishThings, WatchThings]
}

@http(method: "POST", uri: "/publish")
@eventStreamTests([
    {
        id: "PublishThingsChanged"
        documentation: "Publishes one event with typed headers and a structure payload."
        protocol: restJson1
        initialRequestParams: { channel: "c1" }
        initialRequest: {
            method: "POST"
            uri: "/publish"
            headers: { "X-Channel": "c1" }
        }
        initialRequestShape: InitialHttpRequest
        events: [
            {
                type: "request"
                params: {
                    changed: { label: "l", count: 2, details: { note: "n" } }
                }
                headers: {
                    ":message-type": { string: "event" }
                    ":event-type": { string: "changed" }
                    label: { string: "l" }
                    count: { integer: 2 }
                }
                forbidHeaders: ["unknown"]
                body: """
                    {"note":"n"}"""
                bodyMediaType: "application/json"
            }
        ]
    }
    {
        id: "PublishThingsServerOnly"
        documentation: "A server case; it is not selected."
        protocol: restJson1
        events: [
            {
                type: "request"
                params: {
                    changed: { label: "l" }
                }
            }
        ]
        appliesTo: "server"
    }
])
operation PublishThings {
    input := {
        @httpHeader("X-Channel")
        channel: String

        @httpPayload
        stream: ThingEvents
    }
}

@http(method: "POST", uri: "/watch")
@eventStreamTests([
    {
        id: "WatchThingsChanged"
        protocol: restJson1
        initialResponseParams: { cursor: "x" }
        initialResponse: {
            code: 200
            headers: { "X-Cursor": "x" }
        }
        initialResponseShape: InitialHttpResponse
        events: [
            {
                type: "response"
                params: {
                    changed: { label: "l", count: 2, details: { note: "n" } }
                }
                headers: {
                    ":message-type": { string: "event" }
                    ":event-type": { string: "changed" }
                    ":content-type": { string: "application/json" }
                    label: { string: "l" }
                    count: { integer: 2 }
                }
                body: """
                    {"note":"n"}"""
                bodyMediaType: "application/json"
                bytes: "AAAAfgAAAGKAfIGzDTptZXNzYWdlLXR5cGUHAAVldmVudAs6ZXZlbnQtdHlwZQcAB2NoYW5nZWQNOmNvbnRlbnQtdHlwZQcAEGFwcGxpY2F0aW9uL2pzb24FbGFiZWwHAAFsBWNvdW50BAAAAAJ7Im5vdGUiOiJuIn3rCPCW"
            }
        ]
    }
    {
        id: "WatchThingsFault"
        protocol: restJson1
        events: [
            {
                type: "response"
                headers: {
                    ":message-type": { string: "exception" }
                    ":exception-type": { string: "fault" }
                    ":content-type": { string: "application/json" }
                }
                body: """
                    {"message":"boom"}"""
                bodyMediaType: "application/json"
                bytes: "AAAAdQAAAFOmcrCYDTptZXNzYWdlLXR5cGUHAAlleGNlcHRpb24POmV4Y2VwdGlvbi10eXBlBwAFZmF1bHQNOmNvbnRlbnQtdHlwZQcAEGFwcGxpY2F0aW9uL2pzb257Im1lc3NhZ2UiOiJib29tIn3t/xiB"
            }
        ]
        expectation: {
            failure: { errorId: ThingFault }
        }
    }
])
operation WatchThings {
    output := {
        @httpHeader("X-Cursor")
        cursor: String

        @httpPayload
        stream: ThingEvents
    }
}

@streaming
union ThingEvents {
    changed: ThingChanged
    fault: ThingFault
}

structure ThingChanged {
    @eventHeader
    label: String

    @eventHeader
    count: Integer

    @eventPayload
    details: ThingDetails
}

structure ThingDetails {
    note: String
}

@error("client")
structure ThingFault {
    message: String
}
