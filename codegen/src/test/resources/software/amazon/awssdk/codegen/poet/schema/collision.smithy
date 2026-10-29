$version: "2.0"

// The hosted-name collision test model of the shape-local schema layout (SchemaLayoutTest, SchemaOwnersTest): lists
// hosted in a model class whose natural field names are fields the class already declares.
namespace collision.test

use aws.api#service
use aws.protocols#restJson1

@service(sdkId: "Collision")
@restJson1
service CollisionService {
    version: "2024-01-01"
    operations: [PutBox, GetObject, PutRequests]
}

@http(method: "POST", uri: "/box")
operation PutBox {
    input: PutBoxInput
}

@readonly
@http(method: "GET", uri: "/objects/{Key+}")
operation GetObject {
    input: GetObjectInput
}

@http(method: "POST", uri: "/requests")
operation PutRequests {
    input: PutRequestsInput
}

structure PutBoxInput {
    Items: MItems
    Copies: MItemsSchema
    All: Schema
}

/// M_ITEMS, the member schema constant of Box's member Items.
list MItems {
    member: Box
}

/// M_ITEMS_SCHEMA, the first rename candidate of M_ITEMS, which therefore becomes M_ITEMS_SCHEMA_2.
list MItemsSchema {
    member: Box
}

/// SCHEMA, Box's own schema field.
list Schema {
    member: Box
}

structure Box {
    Items: String
}

/// Its greedy label makes GetObjectRequest declare GREEDY_SDK_FIELDS.
structure GetObjectInput {
    @httpLabel
    @required
    Key: String
}

structure PutRequestsInput {
    Requests: GreedySdkFields
}

/// GREEDY_SDK_FIELDS, hosted by the model class of GetObjectInput. A member that targets an operation input gives the
/// input a model class of its own, and the request class becomes a copy that hosts nothing, so this keeps its name.
list GreedySdkFields {
    member: GetObjectInput
}
