# Deferred and split-out optimizations on the shared request pipeline

`feature/pov/schema-shared-pipeline` runs schema-serde clients on the same request pipeline as every other client.
The generated client passes the usual `ClientExecutionParams`, and its marshaller and response handlers are adapters
over the service's `ClientProtocol` (`ClientProtocolHandlers.executionParams`, in `http-client-protocol`). This
replaces the duplicate schema-serde request pipeline of `feature/pov/schema-decoupling` (`SyncApiCallPipeline`,
`AsyncApiCallPipeline` and their stages) and the client transport SPI (`ClientTransport`, `AsyncClientTransport`,
`SdkHttpClientTransport`, `SdkAsyncHttpClientTransport`). The decision record is in
`.kiro/specs/schema-decoupling-serde/design.md`, "Decision record: one shared request pipeline".

This file lists the optimizations of the feature branch in two groups:

- **Removed.** The optimization lived in the duplicate pipeline or the transports and was removed with them in
  `f64360369d5`. Each one can be proposed later as its own pull request against the single pipeline, where it would
  also apply to services that still use generated marshallers.
- **Kept, split-out candidates.** The optimization still runs on this branch, on the shared pipeline. None of them
  depends on schema serde, so each can be reviewed and merged as its own pull request, before or after the schema-serde
  change. They are not counted in the shared-pipeline footprint (the branch report gives them their own tier).

Measured effects are earlier measurements of the feature branch. The removed group's effects are summarized in
section 4 of the pipeline comparison report (`.agents/tasks/pipeline-minimal-changes/report.md`), which cites the
underlying measurements; the figures below are paraphrased from it unless another source is named. Nothing in this
file was re-measured on the shared pipeline.

## Removed

| Item | Feature-branch commits | Measured effect on the feature branch | Why it does not apply to the shared pipeline as is |
|---|---|---|---|
| G1, G2: straight-line sync and async pipelines (`SyncApiCallPipeline`, `AsyncApiCallPipeline`) | `053ef6dacd7`, `4e784af455b` | Together with the rows below, pipeline-framework CPU fell from 66.3 to 46.3 µs/op (sync small-get), 88.6 to 43.1 (async small-get), 78.0 to 46.9 (sync batch-put) and 97.1 to 53.4 (async batch-put), and B/op from 12,808 to 6,366 (sync small-get) and 19,069 to 11,639 (async small-get) (`e2e-metal-report.md` section 6, async-profiler on m6g.metal, baseline against feature-final). The rows were not measured one at a time | They are a second pipeline. On the shared pipeline the same idea means replacing the `RequestPipelineBuilder` stage chain for every client |
| Shared stages of the duplicate: B2.b (retry-info header stamped in mutation), C (inline signing when the identity is resolved), H4 (placeholder auth scheme once per client), H7 (auth resolution cached per client), H9 (cached User-Agent, fewer future links), H10 (execution attributes from a per-client template) (`RequestMutationStages`, `RequestSigning`, `RetryDecisions`, `EndpointResolution`, `AuthSchemeResolutionCache`, `UserAgentHeaderCache`, `ExecutionAttributesTemplate`) | `52a20292027` | Part of the group figure above. Racecar measured C at −6.6% on async small-get and B2.b at −649 B/op. H4's `AuthSchemeResolutionCache` placeholder was never called on the feature branch, and H10's template saved nothing per call because the aws-core context factory still writes the values it seeds (`racecar-decisions.md` H4 and H10 notes) | Each replaced a legacy stage only for the duplicate's calls. On the shared pipeline the legacy stages (`ApplyUserAgentStage`, `ApplyTransactionIdStage`, `SigningStage`, `RetryableStage`, the auth-scheme interceptor) run for every call, so each change becomes a change to one of them, or to `AwsExecutionContextBuilder` for H4 and H10 |
| H8: skip measurement when no metric publisher is configured (`MetricUtils.collectsMetrics`) | `52a20292027` | Part of the group figure above | Only the duplicate's metric steps called it. The legacy stages measure unconditionally; applying it means changing each of them |
| H11: stage graph built once per client configuration (`PipelineCache`), plus the handler routing to the duplicate (`ClientExecutionParams.withOperation`, the `getOperation()` check in both client handlers) | `1d5acb3f31e` (routing also `032bd23952d`) | Part of the group figure above | `PipelineCache` cached the duplicate's graph. The legacy `AmazonSyncHttpClient` and `AmazonAsyncHttpClient` build their `RequestPipelineBuilder` chain per call; caching it is a change to those classes |
| E10: single-copy async response aggregation (`ResponseBodyAggregator` in `SdkAsyncHttpClientTransport`) | `31caec68c43`, `4acbd0b03ae` | Not measured on the feature branch on its own. Racecar measured −128 KB/op on batch-get | It lived in the async client transport, which was removed. On the shared pipeline the async response body goes through the legacy `AsyncResponseHandler` aggregation, so keeping E10 means a new change to that code. Because the adapter then reads the aggregated stream with an exact `Content-Length` read, there is at least one more body copy than on the feature branch (not measured) |
| E11: parse the owned async buffer directly (`OwnedResponseBody`, the owned-buffer branch of `ResponseBodies.asByteBuffer`) | `5bdf6fce9da` (and `4acbd0b03ae`) | Not measured. It removed the body copy for async responses | It needs E10's owned buffer. It can be proposed together with E10 |
| E4: no `toBuilder()` copy of the output to attach the HTTP response | `faf997afd5c` (`ProtocolResponseHandling`) | Not measured. It removed one shallow output copy per call | It existed only in the duplicate's response step. The shared pipeline's `BaseClientHandler.attachHttpResponseToResult` copies the output for every client, as it does for generated unmarshallers; skipping the copy is a change to that method |

`racecar-decisions.md` records each of these rows as "Deferred (later individual optimization)" with a removal note.
FU-50 in `.kiro/specs/schema-decoupling-serde/followups.md` tracks proposing E10, E11 and E4.

## Kept, split-out candidates

### Pipeline-independent code (HTTP clients, signer, `http-client-spi`, `utils`)

These files are unchanged from `feature/pov/schema-decoupling`.

| Item | Commits | Measured effect on the feature branch | On the shared pipeline |
|---|---|---|---|
| F: SigV4 fast-path header signer (`FastV4HeaderSigner`, `V4SigningResources`, `V4SigningKeyCache`) | `cf667887f5c` | Application CPU −13.6% sync small-get (−15.6 µs/op) and −10.9% async (−17.5 µs/op); −15.5 to −16.2 KB/op in every scenario; signer JMH −41.5% (session credentials) and −36.9% (basic) (`optimizations/F.md`, `e2e-metal-report.md` section 1) | Signing is the same `SigningStage` call for every client, so legacy services get it too |
| E12: CRT request headers built directly into an array | `7cd6a5db432` | −4.3% B/op async small-get and −4.7% async small-put (CRT async only) (`optimizations/E12.md`) | HTTP client code; every client that uses `AwsCrtAsyncHttpClient` |
| F5: `SdkHttpUtils.appendUri` returns an input when the join adds nothing; F6: `standardizePath` keeps a path that starts with `/` | `6dc479211ee`, `07d46c74a27` | 160–400 B per call for the URI join and 69–232 B per call for `standardizePath` (`.agents/tasks/fix-marshall-allocation/report.md`) | Both run for every client |
| URL connection client writes a buffer-backed body in one write | `a952ca31dc2` | Part of the request-body figures in the next section | Applies to any body whose provider exposes its buffer |
| CRT sync client sends a buffer-backed body without a stream copy | `494fe1b47fd` | Part of the request-body figures in the next section | Same |

### Request-body zero copy on the shared pipeline (racecar A)

| Item | Commits | Measured effect on the feature branch |
|---|---|---|
| Racecar A: `ContentStreamProvider.contentAsByteBufferOrNull()`, wrapper propagation (`StreamManagingStage`, `BufferingContentStreamProvider`), `SimpleHttpContentPublisher` publishes the buffer, Apache5 sends it as a `ByteArrayEntity` | `43f29f6fe1e` | With the three rows below and the URL connection and CRT rows above (`.agents/tasks/fix-async-body-copy/report.md`, metal run `20261028-054716`): v2-async batch-put 242,383 → 72,743 B/op (−70%), batch-put-large 514,463 → 147,249 B/op (−71%), v2-sync −4.1 to −4.4 KB/op, throughput +3.4% to +6.1% in 5 of 6 cells |
| `LengthAwareContentStreamProvider`: keeps the buffer visible through the interceptor `RequestBody` when the request has a `Content-Length` | `91b36bc8925` (feature branch, used by the duplicate's `ProtocolMarshalling`); moved to `core.internal.handler` in `f64360369d5` | Included in the figures above |
| `BaseClientHandler.getBody` uses `LengthAwareContentStreamProvider` instead of the `LengthAwareInputStream` lambda | `7572459d907` | Not measured on the shared pipeline. Without it, both client handlers put a provider that hides the buffer back on the request, so racecar A has no effect on the shared pipeline |
| `MakeHttpRequestStage` forwards the buffer to the sync HTTP client: its body wrapper returns the delegate's buffer only when it holds exactly `Content-Length` bytes (or there is no `Content-Length`), and `newStream()` is unchanged | `7572459d907` (port of the rule in the removed `SdkHttpClientTransport`) | Not measured on the shared pipeline. Without it, the sync half of racecar A never reaches Apache5, URL connection or CRT sync |

These changes are in `sdk-core` and apply to every client, including services on generated marshallers: their
`ContentStreamProvider.fromByteArrayUnsafe` bodies also expose their array. Wire bytes do not change (the legacy
`test/protocol-tests`, the HTTP client suites and `DynamoDbRequestBodyZeroCopyTest` pass), but Apache5, URL
connection, CRT and Netty take the buffer path instead of the stream path for those bodies.

**`WRITE_THROUGHPUT` (FU-30).** When a sync HTTP client sends a body from its buffer, nothing reads the counting
stream. After the call, if the buffer was handed out and no bytes were counted, `MakeHttpRequestStage` records the
first and last byte written at the time the response headers were read and adds the buffer size to the bytes written,
as the removed `SdkHttpClientTransport` did. The write therefore has no duration, and the TRACE-level
`WRITE_THROUGHPUT` metric is not reported for that body. This is the behavior FU-30 accepted on the feature branch
and the behavior of the async path for a single-buffer body. On the shared pipeline it also applies to legacy services
that use Apache5, URL connection or CRT sync; the Apache 4 client ignores the buffer and keeps reporting the metric.
If reviewers object, the fallback is to leave `MakeHttpRequestStage` unchanged and accept that the sync half of
racecar A is dormant.

### In-module optimizations (new schema-serde modules)

These live in modules that only schema-serde clients use (`schema`, the codecs, `http-binding`, the client protocol
modules), so they are not pipeline changes and are in no footprint tier. They ship with schema serde. They are listed
because each is a separate commit that can be reviewed, or split into its own pull request, apart from the serde port.

| Item | Commits | Measured effect |
|---|---|---|
| `MarshallBufferSizeTracker`: request body buffer sized from the operation's last request (racecar E1), with a zero-size marker for HTTP binding operations that write no codec body | `0dc985d7191`, `d4a19a09029` | Racecar measured −42% batch-put allocation (`racecar-decisions.md` E1). `d4a19a09029` removed the unused buffer and content provider (63–98 B) for REST operations without a codec body (`.agents/tasks/fix-marshall-allocation/report.md`) |
| `ResponseBodyReader`: exact-size read for a valid `Content-Length`, otherwise a read hinted by the operation's last response size (E3.3 gate, C1), now `http-client-protocol` internal | `4acbd0b03ae` (moved in `ab9bf999165` and `f64360369d5`) | −8.5% to −38.4% B/op on the chunked unmarshall cases (laptop, `.agents/tasks/fix-response-body-copy/report.md`). The C3 exact read inside the removed `Crc32ResponseValidation` likely does not come back: the legacy `Crc32Validation` wraps the stream without buffering it (pipeline comparison report section 4) |
| awsQuery and ec2Query form body sized from the operation's last request (F2) | `a1f1f74b6a7` | Laptop: −0.9 to −1.2 KB on small bodies that the fixed 1 KiB buffer overshot, −5 to −79 KB on medium and large bodies (`.agents/tasks/fix-marshall-allocation/report.md`) |
| Codec and HTTP binding micro-optimizations: sink drain instead of buffer growth (`400f3fe99f2`, `24cd2b3ed74`, `1ea51d0276c`, `a2a15cc5486`), lent 1 KiB sink buffer F1(a) (`2d27360411a`), in-place writes to a `ByteBufferOutputStream` sink F1(b) (`0ec04cd8914`, `bb6a15660f0`), `useJsonName` from the settings (`3f460f18acb`), headers and query written straight into the request builder F3 (`808b8656f4a`), `SdkHttpMethod` once per binding F4 (`e9cf178433b`), blob members without copies (`1f5f257a7f2`, `cf3dff2dff5`, `cca1bca22d1`), Latin-1 decoding of ASCII strings (`5a6f0a6c451`), schema inlining and member-target caching (`dee335ca13b`, `508cab24208`) | listed | Marshall B/op per-class geomean 0.50–0.62× of the pre-fix level for F1–F4 and F7–F9 (`fix-marshall-allocation`); PutObject_L marshall 343 KB → 2.2 KB/op for the blob payload no-copy (`fix-blob-payload-copy`). Serde as a whole: 3.1× faster and 62% less allocation than the legacy marshallers when the protocol is called directly (`serde-perf-report.md` set 3) |
