# Follow-ups and open questions: schema decoupling branch

Tracks follow-up work and unresolved questions found on `feature/pov/schema-decoupling` after the spec was written. Design-time open decisions are in `design.md` §D.15 (OD-1 to OD-20); this file references them instead of repeating them. Per-task porting choices are in `docs/design/schema-serde/porting-deviations.md`.

Each item has an ID (`FU-n`), a status (`Open`, `Needs decision`, `Needs benchmark`, `Done`), the evidence, and a proposed next step. Add new items at the end; don't renumber.

## Size and performance

### FU-1 Generic collection serde instead of per-shape `<Svc>SharedSerde` classes
- **Status:** Closed: measured, not applied (2026-10-29). The generated per-shape `<Svc>SharedSerde$<Shape>Serde` classes stay, for every list and map shape. This confirms racecar E2.3 (one static writer and reader per collection shape).
- **Context:** Codegen emits one nested class per list or map shape (writer, reader and `read()` pre-sizing helper), ported from smithy-java's `SharedSerdeGenerator`. A single runtime helper could get the element writer from `listMember().type()` and the element builder from `memberTarget().shapeBuilder()`. The `writeList`/`readList` callbacks don't pass the list schema to the consumer, so the helper has to be cached per list or map schema (for example as a schema extension) to avoid a capturing lambda per call (design D.3, Requirement 6.7).
- **Evidence:** `size-report.md` "Size-reduction opportunities" row 1: compressed savings of −5,306 B (Account) to −162,192 B (DynamoDB), the largest single item. The recorded reason for per-shape classes is racecar E2.3 (`racecar-decisions.md`: "elements are not type-tested per call"), which has not been measured against a per-schema cached helper.
- **Measured (size levers task, `perf/size-levers-generic-serde` at `1d3e2d21dd2`, not merged):** implemented as a `ListSerde`/`MapSerde` in `sdk-core` cached per list or map schema as a schema extension, with one `ElementSerde` subclass per value kind; all gates pass and wire bytes are identical. Size on the 7 services on top of size lever 1: −490,717 B compressed (SQS −49,970 … DynamoDB −176,801), every `SharedSerde$` class removed, `sdk-core` +31,728 B once. Laptop JMH (JDK 21.0.2, 4 reps, null run for the floor) regressed three list-heavy cases beyond noise: awsQuery `PutMetricDataRequest_L` +43% and `_M` +33% (+408 B/op), awsJson1_0 `PutItemRequest_MixedItem_L` +44% (3 of 4 reps); the lever-1-only jar matched the base on them. `Nested_L` improved 15–25% (−770 B/op). With `-XX:-TieredCompilation` `PutMetricDataRequest_L` is equal on both jars (38.3 vs 39.4 µs): the shared per-kind loop (one `DoubleSerde.writeElements` for every double list) gets a worse tiered-JIT profile than one generated loop per shape. An indexed loop and inlining flags made no difference. Record: `.agents/tasks/size-levers/report.md` section 8.
- **Decision (2026-10-27):** the user chose to ship size lever 1 alone and keep this change for later ("ship lever 1 only. Keep lever 2 for later"), in reply to the size levers task's report of the regression above, with a hybrid as the next step.
- **Measured, hybrid (size levers round 2, `exp/size-levers-hybrid` at `2ad11636204`, never merged):** each collection shape is classified by its leaf (the kind reached through nested lists and maps). Collections whose leaf is a structure or union keep the generated per-shape class, byte for byte the base's apart from line numbers (172 classes checked). All others use lever 2's generic serde. All gates passed: codegen 1056/0, sdk-core 2087/0, protocol tests 923/0/16, `SerdeBenchmarkEquivalenceTest` and zero-copy tests, the 7 services, `dynamic-client`, `client-mock-plugin`, architecture tests and source-compat. Size against size lever 1 (10,484,876 B): −158,781 B on the 7 services (−1.51%, 32% of lever 2's −490,717 B), 90 of 262 `SharedSerde$` classes removed, 172 kept; EC2 −438,296 B (25,829,105 → 25,390,809 B). Variant N (`exp/size-levers-hybrid-numeric` at `ee75bb60790`, never merged) also keeps byte, short, integer, long, float, double and bigDecimal leaves per-shape: −148,446 B (−1.42%), 178 classes kept.
- **Laptop JMH, hybrid and variant N** (JDK 21.0.2, M4 Pro, `-f 2 -wi 3 -w 1s -i 3 -r 1s -prof gc`; two runs of 2 alternated reps each, each run with a null run of the base jar against itself). Pooled score ratio of each arm over the base; the last column is the null runs' base/base ratio:

  | Case | hybrid run 1 | hybrid run 2 | variant N (run 2) | null (run 1 / run 2) |
  |---|---:|---:|---:|---:|
  | awsQuery `PutMetricDataRequest_L` | 1.488 | 1.515 | 0.920 | 1.064 / 1.055 |
  | awsQuery `PutMetricDataRequest_M` | 1.117 | 1.093 | 1.057 | 0.993 / 0.989 |
  | rpcv2Cbor `PutItemRequest_MixedItem_L` | 1.275 | 1.681 | 1.824 | 1.025 / 1.738 |
  | rpcv2Cbor `PutItemRequest_Nested_L` | 1.401 | 1.402 | 1.155 | 1.071 / 1.036 |
  | awsJson1_0 `PutItemRequest_MixedItem_L` | 0.929 | 0.984 | 1.059 | 0.877 / 1.100 |
  | awsJson1_0 `PutItemRequest_MixedItem_M` | 0.783 | 0.998 | 1.078 | 1.003 / 0.927 |
  | awsJson1_0 `PutItemRequest_Nested_L` | 0.809 | 0.906 | 1.040 | 0.996 / 1.027 |

  - `PutMetricDataRequest` is lever 2's regression again: its `Values` and `Counts` are double lists, which the hybrid keeps generic. Variant N removes it.
  - rpcv2Cbor `MixedItem_L` was slower by the median in all 6 hybrid and variant N reps (p50 ratio 1.17 to 1.74) and in none of the 4 null reps (1.03 to 1.06). Its generic lists are the string sets `SS` and `NS`, so variant N does not help. One null rep's mean read 2.43, so this case was not confirmed on the laptop.
  - rpcv2Cbor `Nested_L` is noise: its payload has only `L`, `M` and `S`, which are all per-shape, so the hybrid runs the base's code there.
  - String leaves are 79 of the 90 classes the hybrid removes (about 130 KB of about 149 KB). Keeping them per-shape too would leave almost nothing of the saving.
  - Evidence: `.agents/tasks/size-levers-round2/partA/quick-check.md`, `partA/report.md`.
- **Decision (2026-10-29):** the user chose option 3, "don't ship the hybrid", over shipping it with the `PutMetricData` regression or shipping variant N. Size-report row 1 is marked *Not applied* with this reason, and its measured estimate is left out of the sums. No metal run was made.
- **Update (`perf/size-levers-round2-apply`):** the follow-up mechanism is smithy-java PR #1430's typed collection writers (SJ-f830b31d3c): single-level collections serialize through typed `ShapeSerializer` methods (`writeStringList(schema, values, memberSchema)` and so on), which every codec overrides with its own loop, while deserialization stays generated. That avoids lever 2's one shared element loop per value kind. Not prototyped; at most lever 2's saving, ≤ −490,717 B on the 7 services and ≤ −1,335,537 B on EC2 (estimate). It needs the codec overrides (several days; Query and CBOR first, the two that regressed) and the metal A/B before a decision (`.agents/tasks/size-levers-round2/partB/smithy-java-1430.md` section 6).

### FU-2 Size goal fails on every prototype service
- **Status:** Done (2026-10-31): every one of the 7 services meets Requirement 36.3 (`size-report.md` Summary, `perf/size-levers-round2-apply`).
- **Context:** Requirement 36.3 (no growth in generated service JARs) fails today. `size-report.md`: +13.0% (Secrets Manager) to +17.5% (SNS) compressed; CloudWatch +263,968 B (+15.5%). The report's 11 size-reduction opportunities together would meet the goal for all seven services. These figures predate size lever 1; the update below supersedes them: row 3 is applied, and the services are now +3.6% to +7.5%.
- **Next step:** Decide which opportunities to apply on the branch (FU-1 is row 1; rows 3 and 6 are next largest) and re-run `test/size-report`. The design doc's size goal wording should match whatever is decided.
- **Update (`perf/size-levers`):** row 3 (`InnerDeserializer` folded into `BuilderImpl`) is applied: −1,016,109 B compressed on the 7 services (−8.1% to −10.1% each; previous committed `size-report.md` vs the regenerated one); `size-report.md` is regenerated with row 3 as *Applied*. Requirement 36.3 still fails for every service (+3.6% Secrets Manager to +7.5% SQS vs Baseline_Build). Row 1 is still an opportunity (FU-1). Steady-state cost measured on the metal host, with `StructMemberConsumer` listed first in the builder's `implements` clause: `SchemaUnmarshallBenchmark` +2.0% (LARGE) and +3.5% (SMALL) geomean, per-case `serde/*Unmarshall*` +1.3% geomean (`porting-deviations.md` "Size lever 1"). The user accepted this cost as a known trade-off (2026-10-28); FU-33 tracks recovering it.
- **Update (size levers round 2):** row 1 (FU-1) is measured, not applied: the report shows it as *Not applied* and leaves it out of the sums. With the remaining open rows, "JAR change with all opportunities" is −263,253 to −254,377 B for DynamoDB down to −14,067 to −12,707 B for Account, and every service still meets Requirement 36.3 at both estimates.
- **Update (`perf/adopt-hl-d`):** the shape-local layout with lazy operation accessors (HL-D) is the default and grows every service again: +17,283 B (Account, +3.41%) to +112,452 B (Route 53, +4.98%) compressed against the previous report, +419,392 B (+4.00%) on the 7 services (`.agents/tasks/adopt-hl-d/evidence/size.md`). The user chose the cold-start gain over the size (FU-27). `size-report.md` is regenerated, and now counts `<Prefix>SchemaHolders` as Schemas and each model class's own schema with the class. With row 1 not applied (round 2 above), "JAR change with all opportunities" is now −152,817 to −143,941 B for DynamoDB down to +2,911 to +4,271 B for Account: Account fails Requirement 36.3 even with every remaining opportunity, and SQS (−891 to +1,859 B) meets it at the high estimate only.
- **Update (`perf/size-levers-round2-apply`):** rows 4, 5, 6, 7, 8 and 10 of the size-reduction opportunities and the access-tag classes are applied, with smithy-java PR #1430's `f830b31d3a` (check the member once) and `f830b31d3b` (index-named member constants) (`porting-deviations.md` "Size levers round 2"). Against the Baseline_Build: SQS −8,538 B (−1.0%), Secrets Manager −43,715 B (−5.8%), Account −10,763 B (−2.3%), Route 53 −138,103 B (−6.4%), SNS −56,078 B (−5.1%), CloudWatch −91,862 B (−5.4%), DynamoDB −160,760 B (−5.5%); the 7 services 9,987,613 → 9,477,794 B (−5.10%). EC2 on the schema path, measured on the round-2 composite: 25,287,622 → 22,572,332 B (−10.74%). The open rows 2 (FU-48), 9 (FU-47) and 11 would add −44,049 B (SQS) to −305,106 B (DynamoDB) more. SQS has the smallest margin: without row 7 it would meet the requirement by about 790 B.

### FU-3 Performance goal vs. the gate the branch measures
- **Status:** Needs decision
- **Context:** The design doc's goal says SERDE "must be better" than today. `perf-report.md` (marked PRELIMINARY) fails a case only when the µs/op ratio exceeds 1.05.
- **Next step:** Pick one bar, use it in both the doc and the perf gate, and refresh `perf-report.md` before it's cited in round 2.

### FU-4 No serializer pool for `QueryFormSerializer`
- **Status:** Done (`e708e4b55f3`, branch `fix/marshall-allocation`). Sized instead of pooled: `QueryClientProtocol` keeps a `MarshallBufferSizeTracker` of the capacity each operation's last form body needed (`QueryFormSerializer.requiredCapacity()`, which includes the worst-case reservation of each value, so the next body does not grow) and takes the body with `size()`/`finishArray()`, without the two `ByteBuffer` views of `finish()`. Pooling would still need `StripedPool` across the `codecs`→`protocols` boundary and a copy at `finish()`; it is no longer needed. Laptop JMH (JDK 25, PRELIMINARY, all marshall fixes together): `PutMetricDataRequest_Baseline` 2,344 → 1,112 B/op, `_M` 13,761 → 8,793, `_L` 184,398 → 105,708, `GetMetricDataRequest_L` 37,009 → 14,057 (no 1.5x growth chain); `GetMetricDataRequest_S` (a ~0.9 KB body, which 1 KiB already fit) 2,784 → 2,536. Report: `.agents/tasks/fix-marshall-allocation/report.md`.
- **Context:** smithy-java pools `QueryFormSerializer` and its buffer (`StripedPool`). The port allocates a new serializer and a 1 KiB buffer per request, because `StripedPool` is `@SdkInternalApi` in `codecs.commons.internal` and `InternalApiBoundaryTest` forbids using it from `protocols` (`porting-deviations.md`, task 7.5). In exchange, `finish()` doesn't copy.
- **Next step:** Measure with the awsQuery serialize benchmark. If pooling matters, move `StripedPool` to a protected API or a shared internal module.

## Protocols

### FU-5 `payloadCodec()` returns `null` for awsQuery and ec2Query
- **Status:** Needs decision
- **Context:** smithy-java's `AwsQueryClientProtocol.payloadCodec()` returns the response `XmlCodec`. The port returns `null`, per Requirement 11.4 and the `ClientProtocol` Javadoc (a payload codec is a single format used in both directions) (`porting-deviations.md`, task 7.15). smithy-java reviewers are likely to question this.
- **Next step:** Decide whether `payloadCodec()` means "the request and response format" (keep `null`) or "the codec responses and errors are read with" (return `XmlCodec`). Update the round 2 doc's Codecs and Protocols sections either way.

### FU-6 Legacy `QueryParametersToBodyStage` double conversion
- **Status:** Closed (shared pipeline, part B; `f0b1d6017d6`). The copy in `RequestMutationStages` is gone with the duplicate pipeline. On the shared pipeline the stage does nothing for a schema-serde query request unless an interceptor or request override adds query parameters; it then appends them to the existing form body, as the user decided (design.md decision record, "Shared pipeline, part B"). The double conversion for services on generated query marshallers is the legacy behavior and leaves with those marshallers; it is not tracked further.
- **Was:** Open (legacy path only)
- **Context:** On the legacy path, `QueryProtocolMarshaller` writes members as raw query parameters, then `QueryParametersToBodyStage` (`sdk-core`, unchanged on the branch) re-encodes them through `encodedQueryParametersAsFormData()` into a `String`, then `byte[]`, and moves them to the body. The new path writes the form body directly with `QueryFormSerializer`, so the stage (and its copy in `RequestMutationStages.queryParametersToBody`) is a no-op there because the body is already set.
- **Next step:** None. *(Was: remove both once no query-protocol service uses the legacy path (OD-20); until then, consider skipping the check entirely on the new path.)*
- **Update (`perf/size-levers-round2-apply`):** size-report row 11 sizes the rest of the legacy-path removal for the 7 services: DynamoDB Streams is the only operation set still on the legacy path. Moving it to the schema path is estimated at −7,000 to −23,000 B on the DynamoDB JAR and −195,647 B of runtime modules for DynamoDB users, 2–4 days, and belongs with the OD-20 removal (`.agents/tasks/size-levers-round2/partB/lever-11.md`). Not measured.

## Codegen and models

### FU-7 C2J-converted services don't target prelude shapes
- **Status:** Open
- **Context:** The C2J converter turns every C2J shape, including a plain `String`, into a service-local Smithy shape. So SQS emits `SqsSchemas.STRING` (`com.amazonaws.sqs#String`) instead of referencing `PreludeSchemas.STRING`; only native Smithy models (Account, Secrets Manager) use `PreludeSchemas`. Five of the seven prototype services are C2J-converted (OD-15). The design doc's Context section assumes there are no C2J paths.
- **Next step:** Decide whether the converter should map trait-free C2J simple shapes to prelude targets (smaller `<Svc>Schemas`, shared identity) or whether this goes away once the fleet uses native Smithy models (Smithy migration phases 1–2). Either way, the design doc should say which.

### FU-8 Required-trait validation is a codegen setting, off by default
- **Status:** Needs decision
- **Context:** `requiredTraitValidationEnabled` is a `CustomizationConfig` field, default `false`; it controls whether generated code validates `@required` members. It is not a runtime switch.
- **Next step:** Confirm the default matches today's V2 behavior for every protocol, and document it in the round 3 compatibility section.

### FU-9 `GetQueueUrlRequest` worked example is edited
- **Status:** Open (doc)
- **Context:** The design doc's SQS example shows `PreludeSchemas.STRING`; real SQS output targets the service-local `STRING` (FU-7). The `SchemasGenerator` Javadoc (lines 56–58) uses the same edited example.
- **Next step:** Resolve with FU-7, or keep the edit and say so in the doc.

## Testing

### FU-10 `Java8ApiGuardTest` is planned but not implemented
- **Status:** Open
- **Context:** `design.md` (L179–203, D.12, D.16) plans a per-module Java 8 API guard. No class with that name exists on the branch, and `core/schema/pom.xml` has no animal-sniffer configuration.
- **Next step:** Add the guard to the ported modules (`schema`, `codec-commons`, the codecs, `http-binding`, the client protocols), or drop it from the spec and rely on the Java 8 compile.

## Bugs

### FU-11 Greedy `httpLabel` members lose `GREEDY_PATH` on the legacy path
- **Status:** Done (`fix/smithy-route-wire-gaps`, commit `63c9c73c666`). `AddSmithyInputShapes` marks the member bound to the operation's greedy label `isGreedy`, and a request class with one derives its `sdkFields()` from `REQUEST_SDK_FIELDS.toBuilder().greedyLabels(...)` (`SdkFieldsFromSchema`), so the field is `GREEDY_PATH`. `GreedyLabelLegacyPathTest` (`codegen-generated-classes-test`, rest-xml and rest-json, sync and async) sends the Baseline_Build path `/2016-03-11/operationWithGreedyLabel/a%2Fb/c/d%20e` and passes on the Baseline_Build too. No prototype service has a greedy label. S3 and MediaStore Data could not be built to check, because they do not generate on the Smithy route yet (S3: "URI pattern must start with '/'" in stage 3; MediaStore Data: an `HttpPayload` validation error in stage 4).
- **Context:** `SdkFieldsFromSchema.location()` (`core/sdk-core/src/main/java/software/amazon/awssdk/core/schema/SdkFieldsFromSchema.java`, around line 263) maps every `httpLabel` member to `MarshallLocation.PATH` and never to `GREEDY_PATH`. The feature codegen's intermediate model also drops `greedy` for the same members (`http.greedy` true → false, `marshallLocation` `GREEDY_PATH` → `PATH`). A client that has no `stagedClientProtocols`, and so still runs the legacy marshallers over schema-derived `SdkField`s, sends a greedy label such as S3's `{Key+}` unexpanded. The schema path expands it correctly.
- **Evidence:** Found by the serde A/B wire dump (`.agents/tasks/serde-benchmark-comparison/`, `comparability-matrix.md` items M1 and W1): the 4 `CopyObject` marshall rows of `RestJsonMarshallBenchmark` and `RestXmlMarshallBenchmark` differ only in the `{Key+}` URI when the legacy reference runs on the feature classpath. The measured benchmark paths are not affected.
- **Next step:** Return `GREEDY_PATH` when the member's URI label ends in `+` (from the operation's `@http` URI pattern), keep `greedy` in the Smithy-built intermediate model, and add a legacy-path test with a greedy label.

### FU-12 Base64 encoding copies read-only blob members
- **Status:** Done (`cf3dff2dff5`, `cca1bca22d1`, `976f12c8e66`). Generated models write blob members, list elements and map values with `writeBlob(Schema, byte[])` from `asByteArrayUnsafe()`; `InterceptingSerializer`, `ListSerializer` and the JSON, XML, http-binding and awsQuery serializers read the array, and the `ShapeSerializer` default passes a read-only view to serializers that don't override it. Wire bytes unchanged (`SerdeBenchmarkEquivalenceTest` 142/142, protocol tests 923/0/16 before and after). Laptop JMH, JDK 25, preliminary: JsonRpc10 marshall `BinaryData_S` 3,152 → 2,736 B/op, `_M` 32,620 → 14,376, `_L` 274,676 → 112,034; RpcV2Cbor `BinaryData_*` unchanged (CBOR copied no extra bytes before); non-blob cases unchanged within fork-to-fork variation. Remaining: read-only, sliced and direct `ByteBuffer`s that don't come from generated code (dynamic client, `Document` blobs, user buffers) still take the JDK's copying path, and awsQuery still builds the encoded bytes before percent-encoding them. Report: `.agents/tasks/fix-blob-member-base64/report.md`.
- **Context:** Generated models hand blob members over as `SdkBytes.asByteBuffer()`, a read-only view. In the JSON and XML codecs, `ByteBufferUtils.base64EncodeInto` takes its non-exact branch for those buffers, and Java 8's `Base64.Encoder.encode(ByteBuffer)` copies a source that has no accessible array. So every blob member is copied once before it is encoded. This is the same root cause as the `@httpPayload` copy fixed in `1f5f257a7f2`, but that fix (sharing the buffer) doesn't apply to encoded members.
- **Evidence:** `.agents/tasks/fix-blob-payload-copy/report.md` ("Other call sites"). It is the likely source of the JsonRpc10 marshall `format` allocation (about 13 KB/op) and of the feature's higher B/op on the `BinaryData` cases (1.07–1.23x the baseline in the laptop smoke).
- **Next step:** Encode in chunks from the read-only buffer into the output, or have codegen pass the `SdkBytes` array without a copy. Measure with `JsonRpc10MarshallBenchmark` and `RpcV2CborMarshallBenchmark` `BinaryData_*`.

### FU-13 `PayloadSerializer.writeString` copies the encoded string twice
- **Status:** Open
- **Context:** A string `@httpPayload` is encoded to bytes and then copied once more into the body. The encoding is required; the second copy is not.
- **Evidence:** `.agents/tasks/fix-blob-payload-copy/report.md` ("Other call sites"). No benchmark case covers it.
- **Next step:** Write the encoded bytes into the body buffer directly. Add a benchmark case if this shape matters for a prototype service.

### FU-14 Response body reads allocate the declared `Content-Length` up front
- **Status:** Open
- **Context:** Since `4acbd0b03ae`, `Crc32ResponseValidation` (every DynamoDB response) reads through `ResponseBodyReader` into `new byte[Content-Length]`, capped only near `Integer.MAX_VALUE`. A broken endpoint that declares a huge `Content-Length` and sends a short body now fails with `OutOfMemoryError`, where the old `IoUtils.toByteArray` read failed with `UncheckedIOException`. The `ResponseBodies` known-length path and smithy-java's `readAllBytes` already behave this way. Separately, the per-operation size hint for chunked bodies can leave the next small body of the same operation in an untrimmed array of up to 1 MiB; nothing retains it today.
- **Evidence:** `.agents/tasks/fix-response-body-copy/review.md` (findings 1 and 2).
- **Next step:** Cap the up-front exact allocation (a few MiB) and read past the cap through the growth path. Any future zero-copy change for response blobs must wrap only exact arrays, or trim them.

### FU-15 Remaining response-path copies and parses
- **Status:** Open
- **Context:** Left by `4acbd0b03ae`: (a) the async `ResponseBodyAggregator` still grows from a fixed size for bodies of unknown length, because the transport has no operation to key the size hint on; (b) awsQuery parses the response body a second time to extract the request id, 36.5–37.2% of the feature's `QueryUnmarshallBenchmark` CPU in the metal profile `20261023-095831` (about 36% in the laptop profile); the serde report's comparable view counts this pass against the feature, because the legacy unmarshaller also extracts the request id in its timed method (`parseMetadata`); (c) the `MarshallBufferSizeTracker.record` Javadoc still describes only serialized request bodies, though it now also records response sizes.
- **Evidence:** `.agents/tasks/fix-response-body-copy/report.md` ("Remaining copies and why"); `.agents/tasks/serde-benchmark-comparison/comparability-matrix.md` item A2; `docs/design/schema-serde/serde-perf-report.md` §2.4 and §4.1.
- **Next step:** (b) is the largest: extract the request id during the main parse. Pass the operation's size hint into the async aggregator for (a). Fix the Javadoc for (c).

### FU-16 RpcV2Cbor `BinaryData_S` marshall is slower with the FU-12 change on metal
- **Status:** Open
- **Context:** The FU-12 change (`cf3dff2dff5`, `cca1bca22d1`) moves generated blob member writes from `writeBlob(Schema, ByteBuffer)` to `writeBlob(Schema, byte[])`. CBOR copied no extra bytes before, and the fix report expected no CBOR change.
- **Evidence:** m6g.metal run `20261023-111214` (`docs/design/schema-serde/serde-perf-report.md` §3.1): `rpcv2Cbor_PutItemRequest_BinaryData_S` feature-fu12 / feature is 1.086 ns/op (per repetition 1.075, 1.052, 1.112, 1.103; floor 3.8%*), 1,022–1,074 vs 951–979 ns/op. `_M` and `_L` are 0.987 and 0.974, and B/op is unchanged within floor on all three. The serde report's set 2 keeps the pre-FU-12 CBOR rows.
- **Next step:** Profile `rpcv2Cbor_PutItemRequest_BinaryData_S` on both jars (CPU, `-XX:+DebugNonSafepoints`) and compare the `CborSerializer` / `CborStructSerializer` `byte[]` blob path with the `ByteBuffer` path it replaced.
## Marshall allocation (from `fix/marshall-allocation`)

### FU-17 Codecs write straight into `ByteBufferOutputStream`
- **Status:** Done (`2bcbde49aa0`, branch `fix/marshall-allocation`). `ByteBufferOutputStream.reserve(int)`/`advance(int)` (new `@SdkPublicApi` methods) let the JSON and CBOR serializers write a `ByteBufferOutputStream` sink in place: no scratch buffer and no drain copy, at any body size. Other sinks keep a 1 KiB buffer lent by `SinkBufferPool` (`fbcbaa44120`). Laptop JMH (PRELIMINARY): about −1.0 KB/op on every awsJson and rpcv2Cbor case (for example `PutItemRequest_Baseline` 2,456 → 1,040 and 2,816 → 1,208 B/op with the other fixes), and −5 to −6 KB/op on `BinaryData_L`, where the scratch buffer used to grow. A caller that writes or resets the stream between serializer flushes gets the bytes a buffering sink gives (`14eb252b531`, `186e00cea66`); one whose write lands on bytes the serializer has not added gets `IllegalStateException` (`porting-deviations.md`, `SmithyJsonSerializer` and `CborSerializer` rows). The `committed` field this needs costs nothing on JSON (`229e4b7d7e1` keeps `SmithyJsonSerializer` at 64 bytes) and 8 B/op on CBOR (`CborSerializer` 56 → 64 bytes).
- **Remaining:** the event stream encoder (`AwsEventShapeEncoder`) serializes payloads into a `ByteArrayOutputStream`, so it takes the pooled-buffer path and copies once; switching it to `ByteBufferOutputStream` would remove that copy (the smithy-java `8e892b96c` port, round 2 P5 in `porting-deviations.md`, kept this body path). `SmithyXmlSerializer` still has its own buffer (restXml request bodies; no benchmark case has one).

### FU-18 `LowCopyListMap` creates its empty maps eagerly
- **Status:** Open
- **Context:** `SdkHttpFullRequest.builder()` creates an empty `TreeMap` for headers and a `LinkedHashMap` for query parameters (about 110 B/request) even when no query parameter is ever set, and `build()` adds two `ForBuildable` wrappers and a `Lazy` (about 175 B). The legacy path pays the same. It is an `http-client-spi` framework change shared with the legacy path.
- **Next step:** Create the maps on first write, with racecar B1 (task 9.23).

### FU-19 Small awsQuery requests stay above the comparable baseline
- **Status:** Open (boundary item)
- **Context:** `awsQuery_PutMetricDataRequest_Baseline` is 1,112 B/op on the fix (laptop) against a comparable baseline of 902 (raw 952, serde-only 285; metal profile split). The remainder is the form body (about 115 B) and the `QueryFormSerializer` objects (serializer 63 B, prefix buffer 144, prefix stack 48, four inner serializers 115). The legacy client builds the form body after the timed method, in `QueryParametersToBodyStage` (FU-6, about three times the body). Every other awsQuery case is 0.45–0.70x comparable.
- **Next step:** If the remaining 200 B matters: create the map and list inner serializers and the prefix stack on first use (−60 to −120 B on requests without maps), and size the prefix buffer from the operation's last request. Measuring end to end (including `QueryParametersToBodyStage`) would show the legacy client's later cost.

### FU-20 Per-operation request constants in the RPC protocols
- **Status:** Open
- **Context:** Every awsJson request builds `targetPrefix + operation.name()` for `X-Amz-Target`, every rpcv2Cbor request builds `targetPathPrefix + operation.name()` for its path, and each static header value is wrapped in a new `singletonList`. The legacy marshallers use static constants. About 70–185 B/op.
- **Evidence:** `.agents/tasks/fix-marshall-allocation/plan.md` (inventory, F8); metal profile run `serde-benchmark-metal/runs/20261023-095831`.
- **Next step:** Cache them per operation in each protocol, as `QueryClientProtocol.responseCodecs` caches response codecs (bounded map keyed by operation name).

### FU-21 Check `awsQuery_GetMetricDataRequest_S`, `rpcv2Cbor_PutItemRequest_BinaryData_S` and awsJson `MixedItem` marshall time on metal
- **Status:** Needs benchmark
- **Context:** On the laptop, both single-fork rounds had `awsQuery_GetMetricDataRequest_S` 1.45–1.53x slower on `fix/marshall-allocation` (p50 542 → 875 and 834 ns), while the 5-fork run had equal p50s on both jars (541–625 ns) and one 2,200 ns fork on the fix. No change in F2 explains a slowdown (the form array is about 1,080 B instead of 1,024). FU-16 (rpcv2Cbor `BinaryData_S` slower after FU-12) is on the CBOR write path that F1(b) rewrote.
- **Evidence:** `.agents/tasks/fix-marshall-allocation/verification.md` (laptop timing flags); `/tmp/fma-jmh/{base,fix}-gmd-f5.log`.
- **Also:** `awsJson1_0_PutItemRequest_MixedItem_S`/`_M` are bimodal per fork on the laptop (for example 458–708 ns for one jar), and single-fork rounds put the interleaving fix up to 1.3x slower or faster than the previous branch tip; an interleaved 4-fork run had equal medians (583 vs 584, 2,332 vs 2,372 ns) and the CPU profiles show no samples in the new code.
- **Next step:** Report these cases, before and after this branch, in the metal run. If the awsQuery slowdown reproduces there, profile it (CPU, `-XX:+DebugNonSafepoints`) on both jars.

## smithy-java 1.8.0 port (round 2)

Triage of smithy-java `142eecf4d..95df4c14f`; the ported optimizations are in `docs/design/schema-serde/porting-deviations.md` ("smithy-java 1.8.0 serde ports (round 2)").

### FU-22 Output buffer pooling with leased request bodies (smithy-java `0e88c8e76`, `304e02511`)
- **Status:** Needs decision
- **Context:** smithy-java 1.8.0 serializes request bodies into pooled power-of-two arrays (4 KiB–1 MiB, `OutputBuffers`), hands them to the request as a leased `DataStream`, and releases them after the call completes, including retries; reads after release throw, and transports abandon a body they may still be sending. Our `fix/marshall-allocation` series (F1/FU-17, FU-4) already removed the copy upstream also removed, so the remaining gain is the body array itself (about one body size per request). In V2 the body reaches HTTP clients and interceptors as a `ContentStreamProvider` whose `contentAsByteBufferOrNull()` is a raw view, so a reused array could expose one request's bytes to a later request, and async clients may write after a timeout.
- **Next step:** Decide whether V2 wants request-body leases (sync and async release points, interceptor and HTTP client contracts, a `retainRequest`-style copy for callers that keep the request); if so, measure `BinaryData_L` and `_M` marshall B/op first.

### FU-23 smithy-java String-internals fast paths are not reachable from Java 8 code (`8c5cf2907`, `b11fd4417`, `be145fcab`)
- **Status:** Needs decision
- **Context:** Upstream reads `String.value`/`coder` and calls `StringCoding.countPositives` through a trusted lookup taken from `sun.misc.Unsafe` (`CompactStringAccess`). The CBOR text-string writer (claimed −11% to −25% on CBOR serialize of `ShallowMap_M`/`MixedItem_M`, PR #1393), the XML Latin-1 escape writer, and the endpoint SWAR validators depend on it. Our design never ports `CompactStringAccess`, and Java 8 public API cannot copy a String's bytes while also telling whether it had characters above U+00FF. The CBOR text-string reader of `8c5cf2907` also depends on it: round 2 P4 tried a scalar ASCII scan instead of the intrinsic and reverted it (laptop G 1.017; see `### P4` in the round 2 section of `docs/design/schema-serde/porting-deviations.md`).
- **Next step:** Decide whether a JDK 9+ code path (multi-release JAR or a runtime-selected implementation) is acceptable for the codecs; until then these upstream gains stay unavailable.

### FU-24 `LazyXmlSerializer` writes after `close()` (`0e88c8e76`)
- **Status:** Open
- **Context:** smithy-java now marks the serializer closed and throws `IllegalStateException` on a write after `close()`. Ours already forgets its delegate before closing it, but a later write acquires a new pooled delegate and writes to the sink, and that delegate is never returned.
- **Next step:** Throw on write after close, as upstream and our JSON and CBOR serializers do ("The serializer is closed"); confirm no caller writes after close.

### FU-25 smithy-java 1.8.0 pipeline optimizations applicable to V2 core
- **Status:** Open
- **Context:** Not on the SERDE benchmarks' path. Each, with where it would go:
  - `ebe122c96` skip interceptor hooks that are not overridden (`core/sdk-core/.../interceptor/ExecutionInterceptorChain.java`): Deferred (later individual optimization), not measured: no JMH that this branch builds runs the chain, and skipping about 50 empty default calls per op is far below the e2e CPU floor; V2 builds the chain per call, so a port needs a per-class `ClassValue` override mask rather than per-hook arrays, and a decision on spies made by Mockito's inline mock maker, which would stop seeing non-overridden hooks. Record `docs/design/schema-serde/optimizations/SJ-ebe122c96.md`;
  - `298b5d799` guard retry debug logging before the token bucket lookup and lambda capture (`core/retries/.../internal/BaseRetryStrategy.java`: `logAcquireInitialToken`, `logRefreshTokenSuccess`, `logRecordSuccess`): Deferred (later individual optimization), not measured end to end: no JMH that this branch builds runs the retry strategy, and a scratch probe measured a saving of 16 B and 5–8 ns per successful call, far below the e2e floors; with DEBUG off the guard also skips an LRU touch of the scope's token bucket, which matters only to direct callers with more than 128 scopes. Record `docs/design/schema-serde/optimizations/SJ-298b5d799.md`;
  - `1f68318ce` skip the auth scheme property merge when there are no overrides (`core/sdk-core/.../internal/http/AuthSchemeResolutionCache.java` `mergePreExistingAuthSchemeProperties`; racecar E13 covers `applyInterceptorModifiedProperties`): not combined with racecar E13: the V2 merge must add the placeholder's null ChecksumAlgorithm on every harness call; E13 Rejected, record `docs/design/schema-serde/optimizations/E13.md`;
  - `c62499ffd` SigV4 byte-array canonicalization and caches (racecar F, `opt/F`): applied with racecar F (Applied, phase 5): the HMAC pad state per signing key and the two-digit hex table were added to F; the memoized header order is not needed, and the SWAR and Latin-1 paths need JDK 9+. Record `docs/design/schema-serde/optimizations/F.md`;
  - `0f0bedf59` app ID resolved once per client (legacy `ApplyUserAgentStage`; the schema pipeline already has `UserAgentHeaderCache`): DEFERRED-NOT-APPLICABLE, V2 already resolves the app ID once per client; record `docs/design/schema-serde/optimizations/SJ-0f0bedf59.md`.
- **Next step:** Measure with the e2e harness when the pipeline round starts.

## Final e2e comparison on metal (`docs/design/schema-serde/e2e-metal-report.md`)

Found in session `final-e2e-20261027-162106` on the m6g.metal host (feature build `fc417d35236`).

### FU-26 The request body is copied again after marshalling (Requirement 13.6, racecar A)
- **Status:** Fixed by `fix/async-body-copy`, merged into `feature/pov/schema-decoupling` (`LengthAwareContentStreamProvider` keeps the buffer visible; see "Request body buffer through the interceptor `RequestBody`" in `docs/design/schema-serde/porting-deviations.md`). The next step below is done except the metal re-measure. The reads and copies the fix did not remove are FU-29; the `WRITE_THROUGHPUT` gap it introduced is FU-30, and the interceptor-visible buffer is a row in that porting-deviations section.
- **Update (2026-10-30, shared-pipeline decision record in `design.md`):** the context below describes the removed duplicate pipeline (`ProtocolMarshalling`, `RequestMutationStages`). On the shared pipeline the same fix is `LengthAwareContentStreamProvider` in `BaseClientHandler.getBody`, plus `MakeHttpRequestStage` handing a buffer of exactly `Content-Length` bytes to the sync HTTP client (`7572459d907`); `DynamoDbRequestBodyZeroCopyTest` passes. It now applies to services on generated marshallers too. The metal re-measure is still open, now on the shared pipeline.
- **Context:** `ProtocolMarshalling.requestBody` gives interceptors a `RequestBody` whose provider, when the request has a `Content-Length` header, is `() -> new LengthAwareInputStream(content.newStream(), contentLength)`. That lambda does not forward `contentAsByteBufferOrNull`, and `RequestMutationStages` puts the provider back on the request, so the HTTP clients never see the codec buffer. On `v2-async`, `SimpleHttpContentPublisher` copies the body through `IoUtils.toByteArray`; on `v2-sync`, Apache5 streams it through `InputStreamEntity` instead of sending a `ByteArrayEntity`. Tasks 3.4 and 3.17 are checked off and `racecar-decisions.md` row A reads "Applied"; the row now has a note.
- **Evidence:** `e2e-metal-report.md` section 6.2: in the `v2-async` batch-put alloc profile, 162,469 B/op under `IoUtils.toByteArray` in `SimpleHttpContentPublisher` (stock 161,855, racecar 315); `v2-sync` shows `InputStreamEntity` at 4.8 KB/op. It is most of the `v2-async` batch-put and batch-put-large B/op gap to racecar (+180 KB and +386 KB/op).
- **Next step:** Keep `contentAsByteBufferOrNull` visible through the interceptor provider when the length check cannot fail (the buffer's remaining bytes equal `Content-Length`), with a test that the HTTP clients receive the buffer. Re-measure `v2-async` batch-put and batch-put-large B/op on metal.

### FU-27 The first call is 58–63% slower than stock
- **Status:** Open
- **Context:** `ClientColdStartBenchmark` (10 JVMs per arm): first GetItem 409.6 ms (`v2-sync`) and 418.4 ms (`v2-async`) against stock's 259.7 and 257.3 ms (+58%, +63%), and racecar's 170 ms. `build()` is 5–7% faster than stock. The feature build at `c52372cac12` is the same (423 ms), so the racecar and port rounds did not cause it. The smoke startup profiles show `DynamoDbSchemas.<clinit>` and `DynamoDbOperations.<clinit>` allocating about 13 MB and 4.7 MB once per JVM. Requirement 34.7 has no threshold, so `perf-report.md` does not flag it.
- **Evidence:** `e2e-metal-report.md` section 5; `perf-report.md` "Client construction and first call".
- **Next step:** Profile the first call (CPU and allocation, startup bucket) and see how much of the schema initialization can be made lazy per operation or shared; this is related to OD-8 (eager vs lazy operation schemas).
- **Update (`perf/adopt-hl-d`):** Addressed by `perf/adopt-hl-d` (HL-D): each class builds only its own schema closure and each operation is built on first use. Laptop class counts in `.agents/tasks/adopt-hl-d/evidence/classload.md` (first DynamoDB request 1,655 → 807 classes, first CloudWatch request 1,295 → 781); metal re-measure pending. The EC2 investigation measured `first_response` 1,834.0 → 816.7 ms thread CPU on JDK 21 (`.agents/tasks/ec2-cold-start/report.md` section 1). Remaining first-request work: FU-34 to FU-37.

### FU-28 batch-get allocates about 157 KB/op more than racecar
- **Status:** Open (not profiled)
- **Update (2026-10-30, shared-pipeline decision record in `design.md`):** E10 (single-copy async aggregation) and E11 (owned response body) are removed with the async transport, so the async batch-get gap is expected to grow by at least one body copy. Re-measure on the shared pipeline before profiling; FU-50 tracks proposing E10 and E11 against the legacy async aggregation.
- **Context:** batch-get B/op: feature 436,788 (`v2-sync`) and 476,847 (`v2-async`) against racecar 278,458 and 320,682 (+158 KB and +156 KB/op). It is the largest absolute B/op gap to racecar after the FU-26 copy, and Requirement 37.9 fails on it. batch-get was not in the profile set (small-get, batch-put), so the split is unknown.
- **Evidence:** `e2e-metal-report.md` section 4 and section 8; `perf-report.md` 37.9 column.
- **Next step:** Take an alloc profile of batch-get on both clients for the feature build and racecar (`benchmark.sh --profile alloc`, racecar agent guide section 4.4) and compare the response-path categories.

## Request body copies (from `fix/async-body-copy`)

`fix/async-body-copy` fixed the interceptor `RequestBody` wrapper that hid the codec buffer from the HTTP clients (FU-26; see "Request body buffer through the interceptor `RequestBody`" in `docs/design/schema-serde/porting-deviations.md`).

### FU-29 Request-body stream reads and copies left after fix-async-body-copy
- **Status:** Open
- **Context:** The schema path now hands buffer-backed bodies to Apache5, URL connection, CRT sync, Netty and CRT async without a copy. These reads and copies remain:
  1. SigV4 payload hashing (`FastV4HeaderSigner.hashPayload`, the legacy `Checksummer`) and the header checksum and MD5 in `HttpChecksumStage` read the body through `newStream()` into a pooled buffer: CPU only, no allocation. Racecar A part 2 hashed the buffer directly;
  2. `CompressRequestStage.isRequestSizeWithinThreshold` copies the whole body to measure its size, for operations with `@requestCompression` (CloudWatch `PutMetricData`); `Content-Length` or the buffer's `remaining()` would do;
  3. blob-payload bodies (`HttpBindingSerializer.setBlobPayload`) expose a read-only view of the `SdkBytes` array, which has no accessible array, so Apache5 and URL connection stream them;
  4. `SimpleHttpContentPublisher.readContent` reads a body without a buffer (a stream-only body an interceptor supplies) through `IoUtils.toByteArray`'s growing copy; racecar sized that read from `Content-Length` *(the duplicate's `AsyncApiCallPipeline.withContentLength` is removed)*;
  5. the Apache 4 client still ignores the buffer. *(Updated 2026-10-30: `BaseClientHandler.getBody` and `MakeHttpRequestStage` keep it visible since the shared-pipeline decision record in `design.md`; they are now the schema path.)*
- **Evidence:** the "Left unchanged" table of the fix-async-body-copy section in `docs/design/schema-serde/porting-deviations.md`, and `e2e-metal-report.md` section 6.2.
- **Next step:** Measure item 1 on metal batch-put signing CPU and item 2 with a CloudWatch `PutMetricData` JMH case; the rest only if a workload needs them.

### FU-30 `WRITE_THROUGHPUT` is not reported for sync non-streaming bodies over 4 KiB
- **Status:** Open. The user accepted the gap until the zero-copy write is timed (2026-10-28).
- **Context:** Since fix-async-body-copy, every non-streaming sync request with a buffer-backed codec body (and `RequestBody.fromBytes`/`fromString` streaming bodies) is sent from its buffer, so the task 3.17 zero-copy metric branch applies: the transport records `bytesWritten = remaining()` with first byte = last byte, and `WRITE_THROUGHPUT` (TRACE level) is not published because the duration is zero. Before the fix this only happened for bodies under 4 KiB and single-buffer async bodies, so larger sync bodies lost the metric with this change.
- **Evidence:** `docs/design/schema-serde/porting-deviations.md`, the task 3.17 "Legacy request-bytes metrics" row and the fix-async-body-copy section.
- **Update (2026-10-30, shared-pipeline decision record in `design.md`):** the transport is removed; `MakeHttpRequestStage` applies the same rule (bytes written recorded at the headers-read time when the HTTP client sent the buffer). Because that stage serves every client, legacy services on Apache5, URL connection or CRT sync with a buffer-backed body (`ContentStreamProvider.fromByteArrayUnsafe`) also stop reporting `WRITE_THROUGHPUT` for it; the Apache 4 client is unaffected. Recorded in `docs/design/schema-serde/deferred-optimizations.md`.
- **Next step:** Time the zero-copy write (for example, first byte before handing the buffer to the client and last byte when the client returns from the write or the entity's `writeTo`) so the TRACE metric comes back for buffer-backed bodies, with a test on a body over 4 KiB.

## Found while verifying fix-async-body-copy

### FU-31 Six rest-xml checksum tests fail in `codegen-generated-classes-test`
- **Status:** Closed, won't fix: not a real-service regression (user decision; `fix/smithy-route-wire-gaps`). The six tests still fail by design and are tracked in FU-32. Root cause: the C2J route writes no rest-xml request root element when the operation's input reference has no `locationName` (members at the top level, and no body when no member is set); Smithy restXml always writes the input structure as the root, so the Smithy route sends `<ChecksumStructure><stringMember>Hello world</stringMember></ChecksumStructure>` and `<ChecksumStructure></ChecksumStructure>` for an empty input. No Smithy trait carries "no root element", and Requirement 17.9 forbids the IntermediateModel to read a C2J marker. The form exists only in the `xml` and `xmlinternalplugins` test models (8 operations each): a scan of all 426 C2J models of the 424 service modules finds none, and Route 53 (the prototype rest-xml service) sends byte-identical requests to the Baseline_Build (`fc8b74e9fe21`), including for operations whose body members are all unset and for an empty input. The converter now reports the form (`operation.input.locationName(absent)` in the gap report). The six tests stay failing and are tracked with the other C2J-only forms in FU-32.
- **Context:** These tests fail with the request-checksum header computed over a different rest-xml body than the test expects; the JSON cases pass:
  - `HttpChecksumInHeaderTest` `sync_xml_nonStreaming_unsignedPayload_with_Sha1_in_header` (line 122), `aync_xml_nonStreaming_unsignedPayload_with_Sha1_in_header` (line 140): expected `FB/utBbwFLbIIt5ul3Ojuy5dKgU=`, got `0/Va+Gm0ARbj9hdwQx/60mhFATM=`;
  - `HttpChecksumInHeaderTest` `sync_xml_nonStreaming_unsignedEmptyPayload_with_Sha1_in_header` (line 131), `aync_xml_nonStreaming_unsignedEmptyPayload_with_Sha1_in_header` (line 149): expected `2jmj7l5rSw0yVb/vlWAYkK/YBwk=` (the SHA-1 of an empty body), got `H4UsfxLZ5infZuokBIEpS2VP6aw=`, so a body is written where the test expects none;
  - `HttpChecksumRequiredTest` `syncXmlSupportsChecksumRequiredTrait` (line 131), `asyncXmlSupportsChecksumRequiredTrait` (line 145): expected MD5 `YP74zg==`, got `caVLcw==`.
- **Origin:** They predate this branch: the same six fail with the fix's `src/main` changes reverted (fix-async-body-copy verification row 21), and they are listed among the 40 Smithy-route gaps recorded at checkpoint 6 (`49d3f562e2f`, 2026-10-16) in the "Smithy-route behavior gaps in `test/codegen-generated-classes-test`" table of `porting-deviations.md` ("rest-xml body checksums differ"). They were not run at the fork point `fc8b74e9fe21`, because that needs a separate full codegen and core build of a tree 283 commits older; since the table attributes them to the Smithy route of the C2J test models, they most likely came from the schema-decoupling work, not from upstream.
- **Evidence:** `/tmp/fabc-v6-cgct.log` and `/tmp/fabc-base-cgct.log` (fix-async-body-copy verification rows 20 and 21).
- **Next step:** Diff the rest-xml request body the Smithy route writes against the C2J route for these operations (root element, namespace, and whether an empty input writes a body), then fix the converter or serializer and re-run the two classes. Done: see Status.

## Left after fix-smithy-route-wire-gaps

`fix/smithy-route-wire-gaps` classified the 40 Smithy-route gaps of `codegen-generated-classes-test` and fixed the 8 that a converter or IntermediateModel change can fix within Requirement 17.9 (see "Smithy-route behavior gaps in `test/codegen-generated-classes-test`" in `docs/design/schema-serde/porting-deviations.md`).

### FU-32 32 `codegen-generated-classes-test` tests fail on C2J forms that Smithy cannot carry
- **Status:** Open (accepted as test-model-only deviations; user decision). Rechecked on `feature/pov/schema-shared-pipeline` after `codegen-generated-classes-test` moved to schema serde (every test model sets `schemaSerde`): the full module run fails exactly these 32 IDs and nothing else (1,682 run, 28 failures, 4 errors; `/private/tmp/shared-pipeline-logs/f7-cgct-after.txt`). The 42 other schema-serde parity cases that run found were matched to legacy or accepted by user decisions (Phase 5 behavior policy rows 4, 7 and 8 in `porting-deviations.md`, FU-52).
- **Context:** Four C2J forms have no Smithy trait, and Requirement 17.9 (`MarkerTraitIndependenceTest`) forbids the IntermediateModel to read the C2J markers that would carry them:
  1. C1 (FU-31): a rest-xml input reference without `locationName` (no request root element): `HttpChecksumInHeaderTest` (4), `HttpChecksumRequiredTest` (2);
  2. C2: an RPC `requestUri` other than `/`: `EndpointDiscoveryAndEndpointOverrideTest` (16);
  3. C3: an awsQuery `targetPrefix` in `Action`: `MoveQueryParamsToBodyTest` (2);
  4. C4: a non-streaming awsQuery `payload` member (the blob output is the raw body): `BlobUnmarshallingTest` (8, the awsQuery client rows).
  The Baseline_Build passes all 32. No service model uses any of the four forms: `scan_fleet_c2j_only.py` read all 426 C2J models of the 424 service modules (0 parse failures) and found 0 of each. The converter reports each form in the gap report (`operation.input.locationName(absent)`, `operation.http`, `metadata`, `structure.payload(query|ec2)`), so a service model that starts using one shows up there. Rejected: amending Requirement 17.9 (IntermediateModel code that only test models need) and rewriting the test models (drops their coverage of the C2J route).
- **Not checked by that task:** C2J-only forms that no failing test covers (for example members that the C2J route marks synthetic for other reasons, such as the event shapes `EventStreamSharedEventProcessor` duplicates); how the awsJson, restJson and restXml schema paths treat a malformed body of an output without members (rpcv2Cbor was fixed, awsJson and awsQuery already skip it); greedy labels on a real service, because S3 and MediaStore Data do not generate on the Smithy route yet.
- **Evidence:** `.agents/tasks/smithy-route-wire-gaps/` (`gaps.md`, `scan-fleet-c2j-only.txt`, `fu31/`, `prototype/dumps.diff`, `report.md`).
- **Next step:** Revisit if a service model uses one of the forms (the gap report shows it) or when the C2J route is retired; then either add a Smithy-side representation or retire the four test cases with the C2J route.

## Size lever 1 (from `perf/size-levers`)

### FU-33 Recover the itable dispatch cost of size lever 1 with a superclass for plain-structure builders
- **Status:** Open
- **Context:** Size lever 1 makes every schema serde `BuilderImpl` its own `StructMemberConsumer`. Codecs call `accept` once per member at a call site that sees every structure type, so each call goes through HotSpot's itable stub, which scans the receiver's interfaces. `InnerDeserializer` implemented one interface. A builder lists the superinterfaces of `Builder` (`SdkPojo`, `CopyableBuilder`, `SdkBuilder`, and `AwsRequest.Builder`/`AwsResponse.Builder` and theirs for requests and responses) ahead of its own interfaces, even with `StructMemberConsumer` first in the `implements` clause (`b6901400842`). The shipped cost, accepted as a trade-off: metal `SchemaUnmarshallBenchmark` +2.0% (LARGE) and +3.5% (SMALL) geomean, at most +5.7% (JSON 1.0 SMALL), per-case `serde/*Unmarshall*` +1.3% (`porting-deviations.md` "Size lever 1").
- **Evidence:** async-profiler cpu on the metal host, `SchemaUnmarshallBenchmark` LARGE, one fork per arm, each sample share scaled by the run's score. `itable stub` time at the `readStruct` `accept` site, base / lever 1 with the interface last / with it first: CBOR 34.6 / 55.3 / 50.6 µs, JSON 1.1 43.2 / 55.8 / 52.6 µs. The reorder removed about a fifth of the extra stub time. The rest of the cost is less inlining in the moved `accept` methods (JSON 1.1 builder `accept` self time 22.5 → 31.9 µs). Record: `.agents/tasks/size-levers/report.md` section 3.4, raw profiles under `metal/schema3-20261028-180023/profile/`.
- **Next step:** let builders of plain structures (not requests, responses or exceptions, which already have a superclass) extend an internal `@SdkProtectedApi` base class in `schema` that implements `StructMemberConsumer`, so the interface comes before `Builder`'s superinterfaces. A scratch build exists (`exp/size-levers-l1-super`, `ada547c689f`, never merged; laptop-only measurement, inconclusive). Gate it on japicmp, the equivalence and protocol tests, then a metal A/B of `SchemaUnmarshallBenchmark` and the `serde/*Unmarshall*` classes with a profile, and keep it only if the stub time at the `accept` site falls toward the base. Request and response builders keep the cost; measure how much of `SchemaUnmarshallBenchmark` they account for before going further.
- **Update (`perf/size-levers-round2-apply`):** smithy-java PR #1430's method-reference struct member consumers (SJ-344639eb1, prototype `4fb5e7b8388`, never merged) are a candidate arm for the same metal unmarshall A/B: the codecs would call a per-member consumer instead of the builder's `accept`. They cost +146,211 B on the 7 services and +298,530 B on EC2, so they are not a size lever; the laptop unmarshall geomean was 0.976, not confirmed (`.agents/tasks/size-levers-round2/partB/smithy-java-1430.md` 5.4).

## Cold-start fix (from `perf/adopt-hl-d`)
The default is HL-D: shape-local schemas with lazily resolved enum classes and lazy operation accessors (`.agents/tasks/ec2-cold-start/report.md` sections 1, 8 and 10; `porting-deviations.md` "Shape-local schemas and lazy operation accessors"). These are the investigation's follow-ups. FU-34 was the next free number on `perf/adopt-hl-d`; the merge with `size-levers-round2` may need to renumber them.
### FU-34 Lazy member targets (C3)
- **Status:** Open (trigger fired)
- **Context:** Under HL, initializing a request class builds its whole schema closure. The investigation's trigger for lazy member targets was a request class whose closure costs more than 3% of HL-D's `first_response` (24.5 ms on EC2); EC2's `RunInstancesRequest` costs 35.6 ms under HL (pre-rebase host probe). C3 would make each member's target a deferred supplier, resolved and cached on the first `memberTarget()`. Its cost is in the design: `MemberSchemaBuilder` needs the target's type and traits when the member is built, so codegen would copy the target's traits into each of about 15,000 members (duplicate trait objects, no member/target trait identity), and `memberTarget()`, which `assertMemberTargetIs` calls for every nested member read, gains a third receiver class and a branch.
- **Evidence:** `.agents/tasks/ec2-cold-start/report.md` sections 1 and 5 (C3 trigger), `measurements/fix/summary/probe-ec2.md`; `.agents/tasks/ec2-cold-start/design.md` row C3.
- **Next step:** prototype C3 on top of HL-D for EC2 only, measure `RunInstancesRequest` init and `first_response` on the metal host, and the steady-state cost of the extra `memberTarget()` receiver in the serde JMH; keep it only if the closure cost falls clearly and steady state stays within noise.
### FU-35 Smaller leaf partitions (A9)
- **Status:** Open
- **Context:** Under HL the leaf partition `Ec2Schemas` is still built whole on first use: 53.7 ms on JDK 21 with `--preinit`, a figure that includes the schema runtime's first use (84 to 92 classes). At 20 fields per leaf partition, EC2's first request would build 200 leaf fields instead of the 876 that HL-A's first leaf partition builds (`holder_sim.py --hl`). HL-D's `op1_request` is still 18.8 ms above BASE on JDK 21.
- **Evidence:** `.agents/tasks/ec2-cold-start/report.md` sections 1 and 5 (A9), `measurements/fix/summary/probe-leaf.md`, `measurements/fix/summary/partition-sim.md`.
- **Next step:** add a leaf-partition field cap to `SchemaFieldOrder` (as a budget in fields, next to the bytecode budget), regenerate EC2 at 20 and 50 fields, and measure `op1_request`, `first_response` and the JAR on the metal host.
### FU-36 Profile enum initialization (A5)
- **Status:** Open
- **Context:** Under the H layout (enum classes owning their schemas, not kept), the first EC2 response initialized 29 enum classes, and at the investigation's laptop unit costs they explain only about 6 ms of H's 61 ms `op1_call` gap, so one enum initialization costs about 2 ms on the laptop, more than the units suggest. HL resolves an enum class on the first `shapeClass()` call, so the same cost can still land on a first request that reads enum values.
- **Evidence:** `.agents/tasks/ec2-cold-start/report.md` section 5 (A5), `measurements/fix/classload/checks.md`.
- **Next step:** profile H-A's `op1_call`, or HL-D's first `shapeClass()` resolutions on an enum-heavy EC2 response, and decide whether enum class initialization needs its own fix.
### FU-37 JDK 8 and 11 runs (A12)
- **Status:** Needs benchmark
- **Context:** The cold-start arms were measured on JDK 21 and 25 only. Lambda linkage is slower on JDK 8 and 11, which should favor HL-D further (fewer lambda proxies on the first request), but it is not measured.
- **Evidence:** `.agents/tasks/ec2-cold-start/report.md` section 11 (A12).
- **Next step:** run the EC2 `first_response` comparison of P-A, HL-D and BASE on JDK 8 and 11 on the metal host.
## Fleet rollout

### FU-38 Multi-protocol services need every declared protocol module as a dependency
- **Status:** Open (rollout list, phase 6)
- **Context:** Each constant of the generated `<Svc>Protocol` enum is built with its protocol factory's `INSTANCE`, so loading the enum loads every declared protocol's factory class. Codegen doesn't emit service pom dependencies. A service that declares several Supported_Protocols needs a `compile` dependency on each one's client-protocol module (`aws-json-client-protocol`, `aws-query-client-protocol`, `rpcv2-cbor-client-protocol`, and so on). Without it, `serviceProtocol(...)` throws `NoClassDefFoundError` when a user's class path lacks one. CloudWatch already has them; the other six prototype services declare one protocol each.
- **Evidence:** `docs/design/schema-serde/porting-deviations.md`, "Fleet rollout: protocol module dependencies"; `.agents/tasks/protocol-enum/review.md` (finding 2).
- **Next step:** For the fleet, add the dependencies when a multi-protocol service moves to the schema path. Then add a codegen or build check that fails when a declared protocol's module isn't a compile dependency.

## Public API surface (from the public API review)

Source: `.agents/tasks/public-api-surface/report.md` (uncommitted) and the round 3 design draft, `schema_design_doc/round3_design_content_agent_draft.md` "Public API added". The branch adds 167 top-level `@SdkPublicApi` types in `src/main`, mostly because requirement 1.8 maps every smithy-java `public` type to `@SdkPublicApi`. The rule adopted: a type is `@SdkPublicApi` only if a phase 3 customer path needs it; generated code and SDK modules use `@SdkProtectedApi`, as `SdkPojo` and `SdkField` already do. Protected to Public later is non-breaking; the reverse is breaking. Protected types still stay backward compatible for generated code (`SdkProtectedApi.java` L25–32).

### FU-39 Re-annotate the new types to the phase 3 classification
- **Status:** Open (classification decided; user decision)
- **Context:** 35 types stay `@SdkPublicApi`, 107 become `@SdkProtectedApi`, 4 become `@SdkInternalApi` (`ListSerializer`, `XmlUtil`, `ErrorTypeUtils`, `InitialEventType`; each needs a move to `.internal` for `PackageContainmentTest`), and 21 don't ship (FU-40). The 35 cover three customer paths:
  - Standalone serde (in scope for phase 3): `Schema`, `ShapeId`, `ShapeIdSyntaxException`, `ShapeType`, `MemberLookup`, `SerializableShape`, `SerializableStruct`, `ShapeBuilder`, `SmithyEnum`, `ShapeSerializer`, `ShapeDeserializer`, `MapSerializer`, `SerializationException`, `Document`, `DataStream`, `TimestampFormatTrait` (for `Format`), `Codec`, `CodecSettings`, `JsonCodec`, `JsonSettings`, `Rpcv2CborCodec`, `CborSettings`, `XmlCodec`, `XmlSettings` (XML kept public: user decision).
  - `protocol(ClientProtocol)`: `ClientProtocol`, `ProtocolSettings` and the seven protocol classes (FU-41). Done for these: the shared pipeline's part B made `ClientProtocol` and `ProtocolSettings` protected (`fb1a04ba08c`), and they are `@SdkPublicApi` again (`e22c69fb5ec`, user decision 2026-11-03); the protocol classes were never narrowed. `ClientProtocolFactory`, `ClientProtocolFactories`, `MessageExchange` and `HttpMessageExchange` are already `@SdkProtectedApi` (`fb1a04ba08c`). The nested `Factory` classes of the seven protocol classes are still `@SdkPublicApi` (FU-41).
  - Event streams: `EventStreamingProtocolException`, `EventStreamingException` (FU-45).
- **Method-level `@SdkProtectedApi` on public types:** `Schema`'s trait methods (`getTrait` … `traits()`), `getExtension`, the `create*`/`*Builder` factories and `assertMemberTargetIs`; `Document.equals(Object, Object, int)`; `JsonSettings.timestampResolver()`/`fieldMapper()`/`provider()`, `JsonCodec.Builder.overrideSerdeProvider`, `CborSettings.provider()`, `Rpcv2CborCodec.Builder.overrideSerdeProvider`.
- **Also:** move `API_OPERATION`, `CLIENT_PROTOCOL` and `ERROR_REGISTRY` from the public `SdkExecutionAttribute` (L177–189) to the Protected `SdkInternalExecutionAttribute`. `sdk-core` is japicmp-checked, so this must happen before the first release.
- **Conflicts to update:** requirement 1.8 (amend the mapping instead of ~111 Porting_Map deviation entries), REQ 11.11 and 12.2 (third-party protocols), design A.10 and A.2–A.6 type listings, and the per-task annotation notes in `docs/design/schema-serde/porting-deviations.md`.
- **Next step:** re-annotate in one change per module, then update the spec and porting notes. `DiscriminatorException` is counted Protected, but `Document.getDiscriminator()`/`expectDiscriminator()` stay Public and it extends `RuntimeException`, so decide whether it should stay Public too.

### FU-40 Keep non-phase-3 modules and generated types out of the release
- **Status:** Open (user decision: none of these ship in phase 3)
- **Context:**
  - `core/dynamic-client` (13 public types): a proof of concept that the design supports a future dynamic client. It is in `core/pom.xml` L63, `bom/pom.xml` L193 and `.brazil.json` L136. A future dynamic client is an SDK module and can use Protected types, so it is never a reason to make a type Public.
  - `test-utils/client-mock-plugin` (6): test-only. In `bom/pom.xml` L198 (OD-9 had proposed publishing it).
  - `services-custom/message-payloads` (2: `MessagePayloads`, `MessagePayloadException`), `bom/pom.xml` L323, and the `SnsNotification.message(Codec, ...)` overloads (`services-custom/sns-message-manager/.../SnsNotification.java` L96, L116 and the `ShapeId` variant). `sns-message-manager` is released and japicmp-checked, so the overloads must be removed before release, not re-annotated.
  - The generated public `<Svc>TypeRegistry` (`INSTANCE = TypeRegistry.empty()`, `TypeRegistrySpec`): don't generate it until Smithy's service shape has a `shapes` property and a consumer exists. Also consider deferring the ServiceLoader registration of `<Svc>SchemaIndex`; nothing calls `SchemaIndex.getCombinedSchemaIndex()`.
- **Next step:** remove the three modules from the BOM and the published reactor (keep them buildable for tests), annotate dynamic-client types Protected, drop the `SnsNotification` overloads, and stop generating `<Svc>TypeRegistry`.

### FU-41 `protocol(ClientProtocol)` stays a customer API; the instance path is accepted as lossy
- **Status:** Open (decided; user decision). Annotations of `ClientProtocol` and `ProtocolSettings` done (`@SdkPublicApi`, `e22c69fb5ec`); `ClientProtocolFactory` is `@SdkProtectedApi` (`fb1a04ba08c`). Left: the nested `Factory` classes, and the docs and Javadoc work.
- **Context:** Customers select a protocol with `serviceProtocol(<Svc>Protocol)` (primary) or pass an instance, for example `protocol(new AwsJson1Protocol(ProtocolSettings...))`. `ClientProtocol` is public to hold and pass, not to implement. A customer-built `ProtocolSettings` has no service schema, because the generated `protocolSettings()` is private, so the instance path loses `awsQueryCompatible` and the service `xmlNamespace`. Accepted: no fix planned. The nested `Factory` classes and `ClientProtocolFactory` become Protected (no customer path calls them). The types in `ClientProtocol`'s method signatures (`ApiOperation`, `TypeRegistry`, `MessageExchange`) can be Protected, following the `SdkPojo` precedent. Today only `MessageExchange` (the return type of `messageExchange()`) is protected; `ApiOperation` and `TypeRegistry` are still `@SdkPublicApi` (FU-39). The `ClientProtocol` Javadoc still says a third party can implement the interface and register a `ClientProtocolFactory`, and links the protected `HttpMessageExchange`.
- **Next step:** mark the nested `Factory` classes `@SdkProtectedApi`; state "implemented only by the SDK" in the `ClientProtocol` Javadoc (replacing the third-party paragraph), document the lossy instance path on `protocol(...)`, and recommend `serviceProtocol(...)` in both. If third-party protocols become a goal instead, make `MessageExchange` and `HttpMessageExchange` public.

### FU-42 No third-party codecs or SPIs in phase 3
- **Status:** Open (decided; user decision)
- **Context:** `Codec`, `ShapeSerializer`, `ShapeDeserializer` and `MapSerializer` stay Public for standalone serde but are implemented only by the SDK, so the SDK can add abstract methods to them. Requirement 8.8 (`requirements.md` L232) and the `Codec` Javadoc (L38) currently invite third-party implementations. `TraitFactory`, `SchemaExtensionProvider`, `ClientProtocolFactory` (as an SPI), `JsonSerdeProvider` and `CborSerdeProvider` become Protected; none has a third-party implementation.
- **Next step:** add the "implemented only by the SDK" note to the four interfaces, and amend requirement 8.8 and the `Codec` Javadoc.

### FU-43 Public typed `ShapeBuilder` accessor on model classes
- **Status:** Open (user decision: add it)
- **Context:** Standalone serde gets a builder through `X.SCHEMA.shapeBuilder()`, which returns `ShapeBuilder<? extends SerializableShape>`, so the caller casts the result (`MetricAlarm copy = (MetricAlarm) json.deserializeShape(text, MetricAlarm.SCHEMA.shapeBuilder())`). The typed `newShapeBuilder()` is package-private (golden `poet/model/schemaserde/getthingrequest.java` L370).
- **Next step:** design the public accessor (name, static or instance, how it avoids the reserved POJO method names in `DefaultSmithyNamingStrategy`), add it in codegen, and update the goldens and the standalone-serde example.

### FU-44 `ContentStreamProvider.contentAsByteBufferOrNull()` stays Public
- **Status:** Open (decided; user decision). Docs work left.
- **Context:** Kept Public so third-party HTTP clients can send the marshalled buffer without a copy (`http-client-spi/.../ContentStreamProvider.java` L199). It is a released, japicmp-checked module, so the zero-copy contract (buffer ownership, when it returns null) is a long-term promise.
- **Next step:** make sure its Javadoc states the contract fully before release.

### FU-45 Event stream exceptions stay Public
- **Status:** Open (decided; user decision)
- **Context:** `AwsEventShapeDecoder` throws `EventStreamingProtocolException` and `EventStreamingException` (both `RuntimeException`, not `SdkException`) and they reach customer handlers unwrapped. This applies only once event-stream operations route to the schema path; `SchemaOperationRouting` keeps them on the legacy path today.
- **Update (event streams on schema serde, `380460ae305`):** generated clients do not expose them. `SchemaEventStreamMessageDecoder` maps `exception` and `error` messages to the modeled exception or the base `<Svc>Exception`, as legacy, and other decode failures reach handlers as `SdkClientException` through `EventStreamAsyncResponseTransformer`'s wrapping. `EventStreamingException` and `EventStreamingProtocolException` reach users only when they call `AwsEventDecoderFactory` decoders directly.
- **Next step:** when event streams move to the schema path, list the difference from the legacy exceptions under the design doc's intentional behavior changes. *(Done for generated clients: no difference. Open only for direct users of the decoders.)*

### FU-46 japicmp for the new modules
- **Status:** Deferred (user decision: leave out for now)
- **Context:** None of the new modules (`schema`, the codecs, `http-binding`, the client protocols) is in japicmp's `includeModules` (`pom.xml` L626–672), whatever its annotation. `sdk-core` and `sns-message-manager` are checked.
- **Next step:** revisit once the new modules have a released baseline.

## Size levers round 2 (from `perf/size-levers-round2-apply`)

### FU-47 Schema-driven copiers for collection members (size-report row 9)
- **Status:** Needs benchmark
- **Context:** Size-report row 9 replaces the generated `*Copier` classes of collection shapes with a runtime `SchemaCopier` that the builder setters and getters call with the member Schema. It is the largest open saving: −302,658 B on the 7 services and −995,058 B on EC2 (HL-D incremental), `sdk-core` +2,979 B, japicmp identical, `CopierDump` byte-identical over 454 setters (7 services) and 1,630 (EC2). It is kept on the branch `exp/size-levers-row9-copiers` at `f0b1ea1697d` ("perf(codegen): Copy schema serde collection members through SchemaCopier"), never merged; its ancestors are the round-2 measurement stack, including the EC2 bring-up commits.
- **Evidence:** laptop `ModelOpsBenchmark.toBuilderBuild` (`toBuilder().build()` copies every collection member through its setter): up to 1.6× slower for the committed form on `PutMetricData_M` (1.2–1.7× over 5 runs, flagged in 4; about +6 to +20 ns on a 30 ns operation), `PutItem` 1.02–1.16×, `GetItemOutput` no change. The generated copier is a static monomorphic method that C2 inlines into the setter; the shared copier is not (`.agents/tasks/size-levers-round2/partB/lever-9.md` section 6).
- **Next step:** on the dedicated benchmark host, run `ModelOpsBenchmark.toBuilderBuild` and the setter benchmarks on the merged feature head with and without the change. Apply it if the cost on lists of structures is acceptable; otherwise consider per-kind copiers. To port: cherry-pick `f0b1ea1697d` onto the feature head. Expect conflicts in `SchemaRuntimeType`/`SchemaRuntimeTypeTest` (keep `SCHEMA_COPIER` next to `SCHEMA_EQUALITY` and `SCHEMA_PAGE_FETCHER`) and in `test/codegen-generated-classes-test` `ListCopierTest`/`MapCopierTest` (use `AllTypesRequest.SCHEMA.member("…")` instead of the `M_*` constants, as the stack's `b9eeefbec1f` did). Then regenerate the goldens and mark row 9 applied in `ReductionOpportunity`.

### FU-48 Re-port the walk-built `SchemaIndex` (size-report row 2)
- **Status:** Open
- **Context:** Row 2 builds the `<Prefix>SchemaIndex` map at first use by walking the operation and error schemas, instead of one generated `put` per shape. The ec2-cold-start workflow measured it (arm X) under the shape-local layout: EC2 −52,853 B against HL-A, before size lever 1. HL-D merged without it and removed the index-mode option it was built on, so the prototype (`46e853ce4ee`) no longer cherry-picks. Estimate for the 7 services: −27,320 B (each service's row-2 estimate × 0.601, EC2's realized share). The index is not on a hot path, and the first DynamoDB request does not load it.
- **Evidence:** `.agents/tasks/size-levers-round2/report.md` sections 6.4 and 7; `.agents/tasks/ec2-cold-start/measurements/fix/anatomy/stage2.md`.
- **Next step:** re-port it as one runtime walk helper (no codegen option): `<Prefix>SchemaIndex` calls the helper with its service's operation and error schemas. Gate it on the schema index dump of every service, then measure the 7 services and EC2 and mark row 2 applied.

### FU-49 Measure the CloudWatch metric publisher's model hashing cost under schema-driven equality
- **Status:** Needs benchmark
- **Context:** Size-report row 7 makes generated `hashCode`/`equalsBySdkFields` walk the schema through `SchemaEquality`, 2.2 to 12 times slower than the per-member methods (geomean 4.6x, laptop JMH; 1–2-member structs are at the slow end). `CloudWatchMetricPublisher` aggregates every metric record of every SDK call into a `HashMap` keyed by `MetricAggregatorKey`, whose `hashCode`/`equals` fold the CloudWatch `List<Dimension>` (`MetricAggregatorKey.java` L46–65, `TimeBucketedMetrics.java` L138–140). It runs on the publisher's single executor thread, not the caller's. The estimate of 1–4 µs more per SDK call (10–30 records, 2 two-member `Dimension`s each) is not measured. The user accepted it with row 7 (option (c)).
- **Evidence:** `.agents/tasks/size-levers-apply/row7-audit.md` sections 4.1 and 6; `.agents/tasks/size-levers-round2/partB/lever-7.md` section 6.
- **Next step:** on the dedicated benchmark host, benchmark `TimeBucketedMetrics.addMetrics` with a realistic `MetricCollection` (default dimensions, API call and attempt records) with CloudWatch generated with and without `generatedEqualsAndHashCode`. If the publisher thread's aggregation time per call grows noticeably, or the publisher's queue starts dropping metrics under load, set the customization for CloudWatch or cache the key's hash in `MetricAggregatorKey`.

## Shared request pipeline (from `feature/pov/schema-shared-pipeline`)

### FU-50 Propose E10, E11 and E4 against the single pipeline
- **Status:** Open (deferred by the shared-pipeline decision record in `design.md`)
- **Context:** Three response-path optimizations lived only in code the shared pipeline removed. E10 aggregated an async response body into one owned buffer with a single copy (`ResponseBodyAggregator` in `SdkAsyncHttpClientTransport`, `31caec68c43`, `4acbd0b03ae`); E11 let `ResponseBodies.asByteBuffer` parse that owned buffer without another copy (`OwnedResponseBody`, `5bdf6fce9da`); E4 skipped the `toBuilder()` copy that attaches the HTTP response to the output (`ProtocolResponseHandling`, `faf997afd5c`). On the shared pipeline the async body goes through the legacy `AsyncResponseHandler` aggregation and the adapter reads it with an exact `Content-Length` read, and `BaseClientHandler.attachHttpResponseToResult` always copies the output.
- **Evidence:** `docs/design/schema-serde/deferred-optimizations.md` ("Removed"); `racecar-decisions.md` rows E4, E10 and E11. None of the three was measured on its own on the feature branch; racecar measured E10 at −128 KB/op on batch-get.
- **Next step:** Measure async batch-get on the shared pipeline (FU-28). If the response copies show up, propose E10 and E11 together as a change to the legacy async response aggregation, and E4 as a change to `attachHttpResponseToResult`, each as its own pull request that also applies to services on generated marshallers.

### FU-51 Schema-serde DynamoDB writes the `NULL` attribute value as `NUL`
- **Status:** Open. Found by the Part A integration run; not a pipeline change (the same 79 errors occur on `feature/pov/schema-decoupling` `d0f34bc91ec`).
- **Context:** The converted DynamoDB model names the `AttributeValue` member `NUL` and carries the wire name only as `jsonName("NULL")` (`DynamoDbSchemaHolders`). awsJson1_0 ignores `jsonName` (Requirement 11.10), so `AttributeValue.fromNul(true)` is sent as `{"NUL":true}` where the legacy marshaller sends `{"NULL":true}`, and DynamoDB rejects it with `Supplied AttributeValue is empty`. The JSON codec also matches response fields by member name (`JsonFieldMapper.UseMemberName`), so a `"NULL"` field in a response is not read either.
- **Evidence:** `services-custom/dynamodb-enhanced` tests: 3,189 run, 79 errors, all `Supplied AttributeValue is empty` from DynamoDB Local (`AutoGeneratedTimestampExtensionTest` 3, `UpdateBehaviorTest` 12, `document.BasicCrudTest` 32, `document.BasicAsyncCrudTest` 32); the same 79 test names fail on `d0f34bc91ec`. A `PutItem` with `fromNul(true)` captured at `beforeTransmission` has the body `{"TableName":"t","Item":{"x":{"NUL":true}}}`.
- **Next step:** Keep the C2J member name as the Smithy member name when the converter renames a member for Java, or make awsJson member names come from the C2J name, then add a `NULL` request and response case to `DynamoDbSchemaSerdeTest` and run the `dynamodb-enhanced` tests.

### FU-52 Schema serde does not retry a malformed JSON success response
- **Status:** Accepted deviation (user decision, 2026-11-02; the user approved it). Found during the `codegen-generated-classes-test` parity fixes. The match below was implemented in Part B convergence (`8e52b558d41`) and reverted (`743d75f1dde`) after the decision; reapply it if retrying a malformed body is wanted later.
- **Context:** Earlier SDK clients retry a 2xx response whose JSON body cannot be parsed. Jackson's `JsonParseException` is an `IOException`; `JsonProtocolUnmarshaller` parses through `JsonUnmarshallingParser.parse`/`JsonNodeParser.parse`, whose `FunctionalUtils.invokeSafely` rethrows it as `UncheckedIOException`. Sync, `CombinedResponseHandler` wraps it as `SdkClientException("Unable to unmarshall response (<cause>). Response Code: ...")` with the `UncheckedIOException` as cause; async, `RetryableStageHelper.setLastException` wraps it as `"Unable to execute HTTP request: <cause>"`. `SdkDefaultRetrySetting.RETRYABLE_EXCEPTIONS` holds `IOException` and `UncheckedIOException`, and the default strategies retry on the exception or its cause, so the call is attempted 4 times (standard mode). The schema JSON codec throws `SerializationException`, a plain `RuntimeException`, so the same messages appear after one attempt. `DelegatingSyncClientTest`/`DelegatingAsyncClientTest` relied on the retry: the mock served the drained stream on the second attempt, which read as an empty output. Their stub body is now `{}`.
- **Evidence:** `/private/tmp/shared-pipeline-logs/f7-legacy-probe2.log` (legacy, `(SDK Attempt Count: 4)`), `f7-classes1.log` (schema, `(SDK Attempt Count: 1)`); `UnmarshallingFailureMessageTest` pins the schema messages.
- **To match legacy:** in `ClientProtocolHandlers.responseHandler` (or in the awsJson, restJson1 and rpcv2Cbor protocols' `deserializeOutput`), rethrow a `SerializationException` raised while parsing the body as `new UncheckedIOException(new IOException(e.getMessage(), e))`. The request pipeline then wraps and retries it as before. Legacy restXml, awsQuery and ec2Query do not retry (`XmlDomParser` throws `SdkClientException("Could not parse XML response.")`), so the XML protocols must keep the current behavior. Whether legacy CBOR (Jackson CBOR) retries was not checked.
### FU-53 `codegen-generated-classes-test` no longer covers the legacy codegen route
- **Status:** Open (coverage note; the user asked for the module to move to schema serde).
- **Context:** All 30 test models set `schemaSerde` (`1745eccadf9`), so the module checks the schema route. Only the event-stream fallback operations and the restXml operations that fall back to `AwsXmlProtocolFactory` still run legacy marshallers there. Assertions that described legacy behavior were rewritten to the schema behavior: the `{"MyDocument": ...}` document payload wrapper (`DocumentTypeTest`, policy row 7) and empty `SdkBytes` for a missing restJson1/restXml blob payload (`BlobUnmarshallingTest`, policy row 4). `protocol-tests` (726) still runs the legacy protocol modules, but these generated-client behaviors have no legacy-route test while most services stay legacy during the rollout.
- **Update (event streams on schema serde, `39b012708f1`):** the event-stream operations route too, so the module runs `EventDispatchTest` (9), `EventMarshallingTest` (1) and `AsyncEventStreamingCoreMetricsTest` (7) on schema serde, and the event-stream models generate no `transform` package. Legacy-versus-schema coverage of event streams is in `test/schema-serde-event-stream-tests`.
- **Next step:** Until the rollout ends, either run the module a second time on the legacy route (a build profile that skips the `schemaSerde` customization, with the legacy expectations kept in the classes whose assertions differ), or accept the gap. The user's call.

### FU-56 Validate the missing per-event `Content-Length` header against each service with event-stream input
- **Status:** Open. Accepted deviation D1 (user decision 2026-11-03, aligns with Smithy and other AWS SDKs; `docs/design/schema-serde/porting-deviations.md`, "Event stream encoders and decoders", wire parity). FU-54 and FU-55 hold the typed event headers and the Kinesis JSON wire format. The same integration test also covers D2 (no `Accept`/`smithy-protocol` headers in rpcv2Cbor events) and D3 (`:content-type` on RPC events without payload members) for services on those protocols; D4 is FU-59.
- **Context:** The legacy SDK sends a string header `Content-Length: <payload length>` in every input event message that has a payload, because it copies the marshalled event's HTTP request headers into the message. Schema serde event streams do not send it, and neither do smithy-java or the Smithy event stream specification. `EventStreamRequestParityTest` (`test/schema-serde-event-stream-tests`, `c7271e0c5d8`) asserts the difference. A service that reads that header would see it missing. This can't be checked offline.
- **Next step:** Before each service with event-stream input moves to schema serde in a release, run a real-endpoint integration test that sends input events through the schema client and checks the service accepts them: Transcribe Streaming (`AudioEvent`), Bedrock Runtime (bidirectional input), and the other services with input streams (lexruntimev2, polly, qbusiness, connecthealth, sagemakerruntimehttp2). The check is step 6 of the "Moving a service to schema serde" checklist in `services/README-schema-serde.md`. Bedrock Runtime and Transcribe Streaming moved on this branch with mock-HTTP functional tests only; their real-endpoint check is still open.

### FU-54 Typed event headers differ from the legacy SDK
- **Status:** Open (Smithy-required deviation; recorded, not a parity choice).
- **Context:** Schema-serde clients send `@eventHeader` members as typed headers (`fromInteger`, `fromTimestamp`, …)
  and decode typed inbound headers through the aws-core message-decoder hook (user decision 1). The legacy SDK sends
  every header member as a string and fails a call that receives a typed header (`HeaderValue.getString()`). For string
  members both are equal. The Smithy restJson1 `@eventStreamTests` header cases require typed headers; they pass.
  `porting-deviations.md`, "Event stream encoders and decoders", and Phase 5 policy row 6.
- **Next step:** Before a service with non-string `@eventHeader` members moves to schema serde, check that the service
  accepts typed headers. Of the C2J models under `services/`, only `sagemakerruntimehttp2` models `eventHeader` members;
  check it against the service before it opts in. The four services on schema serde on this branch have no
  `eventheader` members.

### FU-55 Kinesis sends awsJson1_1 on schema serde
- **Status:** Open (accepted; user decision 2).
- **Context:** Schema-serde Kinesis sends JSON (`application/x-amz-json-1.1`) for the 38 operations without an event
  stream, where the legacy client sends CBOR; `SubscribeToShard` is JSON on both. The opt-in (`cb7ec6c34ea`) removes
  `customServiceMetadata.protocol: cbor`, which gave the converter no protocol trait. `SdkSystemSetting.CBOR_ENABLED`
  no longer affects Kinesis. `porting-deviations.md`, "Kinesis on awsJson1_1".
- **Next step:** When Kinesis models `smithy.protocols#rpcv2Cbor`, regenerate: `KinesisProtocol` gains `RPC_V2_CBOR`
  as the default and the client sends CBOR again (different from the legacy `x-amz-cbor-1.1` form). Until then, call
  the change out in release notes for any release that ships schema-serde Kinesis.

### FU-57 Schema serde does not enforce `@required` members for `requiredTraitValidationEnabled`
- **Status:** Open.
- **Context:** With `requiredTraitValidationEnabled` in `customization.config`, legacy marshallers reject a request
  whose `@required` member is unset. The schema path does not check it. Found when
  `codegen-generated-classes-test`'s `protocolrestjson` copy of `ServiceRequestRequiredValidationMarshallingTest` stopped
  compiling (the service became fully schema-based once its event-stream operations routed); the copy was dropped and
  the `protocolrestxml` copy (legacy route) still covers the legacy check (`81f4b381420`, user decision).
- **Next step:** Before S3, or any other service with this customization, moves to schema serde, add the check to
  the schema path (for example in `ClientProtocolHandlers.marshaller` from the input schema's `@required` members) with
  the legacy message, and restore the restJson1 test against it.

### FU-58 `error` event messages give the base exception on schema serde
- **Status:** Open (recorded difference; Smithy-aligned).
- **Context:** For an event-stream `error` message (`:message-type: error`) whose `:error-code` equals the name of an
  error member, the legacy JSON clients build that modeled exception (`eventstreamExceptionMetadataMapper`). The schema
  decoder builds the base `<Svc>Exception` with that error code and the message, because Smithy defines `error`
  messages as unmodeled errors and modeled errors arrive as `exception` messages. `exception` messages are mapped the
  same on both. The wire-parity tests send `error` messages with codes that name no error member.
- **Next step:** If a service is found to send modeled errors as `error` messages, match legacy by resolving
  `:error-code` against the bindings' error members in `SchemaEventStreamMessageDecoder`. Otherwise keep the Smithy
  behavior.

### FU-59 Validate restXml event-stream errors (deviation D4) against S3 `SelectObjectContent`
- **Status:** Open. Accepted deviation D4 (user decision 2026-11-03).
- **Context:** The legacy restXml client turns every event-stream `exception` or `error` message into the base
  exception with null error code and message and status code 0. The schema client maps them like the JSON protocols
  (modeled exception, error code and message from the headers, status 500 or the `@httpError` code).
  `EventStreamResponseParityTest` asserts the difference. S3 `SelectObjectContent` is the only restXml event stream
  under `services/`.
- **Next step:** Before S3 moves to schema serde, run `SelectObjectContent` against the service with a failing query
  and check the mapped exception, and record the change in its release notes.

## Still open from the spec (`design.md` §D.15)

Not re-checked against the branch; listed so they aren't lost.

- **OD-6** Runtime bytecode codegen (`RuntimeCodegenMode`): deferred until phase 5 benchmarks.
- **OD-8** Eager vs. lazy operation schemas in `<Svc>Operations`: **Closed (`perf/adopt-hl-d`).** Operations are built on first use by lazy accessors (design D) with eager input and output schemas, because the request class is already initialized when the accessor runs (`.agents/tasks/ec2-operation-shape/report.md` section 9). The lazy suppliers remain only in the `constants` rollback (`-Daws.codegen.operationsShape=constants`).
- **OD-17** `AsyncClientTransport` shape: **Closed (2026-10-30):** the transport SPI is removed (shared-pipeline decision record in `design.md`).
- **OD-18** Primary type registry contents (usually empty for AWS models).
- **OD-19** Gap-report items with no standard trait (`wrapper`, `deprecatedName`, ...): resolve fleet-wide later.
- **OD-20** Whether the new pipeline replaces the legacy pipeline for all clients: **Superseded (2026-10-30):** there is one shared pipeline (shared-pipeline decision record in `design.md`).
