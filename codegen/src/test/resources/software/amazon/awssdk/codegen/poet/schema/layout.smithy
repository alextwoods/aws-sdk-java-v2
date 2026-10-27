$version: "2.0"

// The schema layout test model (EC2 schema cold-start fix, SchemaLayoutTest, SchemaOwnersTest): a recursive pair plus a
// list of one of them, a class-less structure (an input of two operations, whose partition field names no single
// class), a map with a scalar value and an enum key, a list of enums, a list of lists of structures, a list of a
// recursive structure, scalar-only containers, and a union with a Unit member.
namespace layout.test

use aws.api#service
use smithy.protocols#rpcv2Cbor

@service(sdkId: "Layout")
@rpcv2Cbor
service LayoutService {
    version: "2024-01-01"
    operations: [GetTree, Enable, Disable]
    errors: [Failure]
}

operation GetTree {
    input: GetTreeInput
    output: GetTreeOutput
}

operation Enable {
    input: ToggleInput
}

operation Disable {
    input: ToggleInput
}

structure GetTreeInput {
    @required
    Name: String
    Root: TreeA
    Counts: ColorCounts
    Colors: ColorList
    Pick: Choice
    Grid: LeafGrid
}

structure GetTreeOutput {
    Tree: TreeB
    Trees: TreeBList
    Shade: Shade
    Size: Long
    Names: NameList
    Tags: TagMap
}

/// Shared by Enable and Disable, so its partition field has no model class.
structure ToggleInput {
    Id: String
    Shade: Shade
}

structure TreeA {
    Label: String
    B: TreeB
}

structure TreeB {
    A: TreeA
    As: TreeAList
}

list TreeAList {
    member: TreeA
}

/// Not recursive itself: anchored on TreeB, of a recursive component.
list TreeBList {
    member: TreeB
}

list NameList {
    member: String
}

map TagMap {
    key: String
    value: Integer
}

map ColorCounts {
    key: Color
    value: Integer
}

list ColorList {
    member: Color
}

list LeafGrid {
    member: LeafList
}

list LeafList {
    member: Leaf
}

structure Leaf {
    Weight: Integer
}

union Choice {
    Text: String
    Nothing: Unit
}

enum Color {
    RED
    GREEN
}

enum Shade {
    LIGHT
    DARK
}

@error("client")
structure Failure {
    message: String
    Reason: Shade
}
