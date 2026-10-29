# End-to-end client comparison on the metal host: feature build vs stock V2 and racecar

This report compares whole DynamoDB client calls (marshall, endpoint, sign, HTTP, unmarshall) between the stock V2
build, racecar's final build and the feature build, on the m6g.metal host the serde report used. It also records the
outcome of the racecar and smithy-java optimization candidates measured on that host. The requirement checks
(Requirements 34.2–34.11, 37.9, 37.10) are in [`perf-report.md`](perf-report.md), generated from the same run. The
serde-only results are in [`serde-perf-report.md`](serde-perf-report.md).

## 1. Summary

The feature build makes a DynamoDB call **about 40% cheaper in application CPU and about 43% lighter in allocation
than stock V2**, on both clients. Racecar's final build is still ahead: the feature build uses 42% more CPU than
racecar on `v2-sync` and 19% more on `v2-async`, and allocates 1.5× (sync) and 2.0× (async) as much. The `v2-async`
CPU figure rests partly on racecar runs that were not at steady state (section 3); on mean latency the `v2-async`
gap is 17%.

Geometric means across the six scenarios of the paired ratio (lower favors the first arm):

| comparison | `v2-sync` CPU | `v2-sync` B/op | `v2-async` CPU | `v2-async` B/op |
|---|---:|---:|---:|---:|
| feature-final / baseline (stock V2) | **0.600** | **0.550** | **0.607** | **0.592** |
| feature-final / racecar | 1.422 | 1.484 | 1.188 | 2.003 |
| feature-final / feature at `c52372cac12` (before this round) | 0.938 | 0.790 | 0.933 | 0.809 |
| racecar / baseline (reference) | 0.422 | 0.370 | 0.511 | 0.296 |

- **Against stock V2**, every scenario is faster beyond its noise floor on both clients. Every B/op is lower.
  The largest gains are on the batch writes (batch-put CPU 0.435 sync, 0.457 async).
- **This round's gain** (`c52372cac12` → final) is 6–7% CPU and 19–21% B/op. Most of it is racecar F, the SigV4
  fast-path signer: signing CPU in the profiles fell from 40 to 24 µs/op (sync small-get) and its allocation from
  about 22.7 KB to 5.6 KB per call. E12 (CRT headers) is a small part of the async allocation gain. The smithy-java
  port round 2 (P1, P2, P3 and P5 kept; P4 reverted) does not show at this level, as its own metal run predicted.
- **The gap to racecar** is mostly not in serde or signing, which the profiles put close to racecar's (on small-get
  within 4.3 µs/op; section 6.1). The larger gap is the pipeline framework, endpoint rules and the HTTP client adapters (section 6), the areas of the deferred
  racecar rows (H1, H4, H5, H10, D2). On `v2-async` batch writes, most of the allocation gap is one avoidable copy of
  the request body (section 6.2).
- **Cold start** regressed: the first call takes 410 ms against stock's 260 ms (+58%). The startup profiles point at
  schema class initialization on the first call (section 5).
- The profiles show the arms do the same work, apart from the differences listed in section 6.

## 2. What was compared

All arms are harness jars built from one harness commit, `fed6d903057`, so the SDK is the only difference. Each jar's
`benchmark-provenance.properties` records the SDK commit and the harness commit (checked before deploy).

| arm | SDK commit | SDK version | pipeline probe | notes |
|---|---|---|---|---|
| `baseline` | `fc8b74e9fe21` | 2.49.7-SNAPSHOT | `stock` | Baseline_Build: stock V2, legacy marshallers |
| `racecar` | `dc26e4aee93` (`feature/poc/racecar`) | 2.54.18-SNAPSHOT | `schema` (see below) | Racecar's final build: legacy pipeline and marshallers, optimized |
| `feature-c52372cac12` | `c52372cac12` | 2.49.7-SNAPSHOT | `schema` | The feature build before the racecar candidates and the smithy-java port round 2 |
| `feature-final` | `fc417d35236` (`feature/pov/schema-decoupling`) | 2.49.7-SNAPSHOT | `schema` | The feature build with the kept candidates (E12, F) and port round 2 |

- **Racecar's probe.** `PipelineCheck` reports `schema` when a call stack contains
  `core.internal.http.SyncApiCallPipeline` or `AsyncApiCallPipeline`. Racecar has classes of the same names: its
  straight-line legacy pipeline (racecar G). So the probe cannot tell racecar's pipeline from ours. The profiles
  settle it: racecar's allocation sites are the legacy marshallers (`FastJsonGenerator`,
  `PutRequest.marshallJsonFields`, `AttributeValue.marshallJsonFields`), and the feature build's are the schema
  codec (`ByteBufferOutputStream`, `SmithyJsonSerializer`, `DynamoDbSharedSerde`). The jar contains
  `protocols/json/JsonMemberTable.class`, which exists only on racecar. The racecar SDK built with the default
  modules (`:dynamodb,:apache5-client,:aws-crt-client`) on the first try.
- **SDK versions.** Racecar is on 2.54.18, the others on 2.49.7. The "racecar / baseline" ratios therefore include
  the 2.49 → 2.54 changes. Racecar's own data has a stock 2.54 column (`perf-reference.json`, recorded on c6g.metal);
  stock 2.54 was not measured here.
- **The feature-final build** has `FastV4HeaderSigner` (F) and the CRT header array (E12). Its code is identical to
  `410e742fdce`, the feature build of the D1 experiment (`git diff` outside docs and scripts is empty), which passed
  the equivalence (142/142) and protocol (923/0/16) suites.

## 3. Settings and floors

Racecar's canonical configuration (racecar agent guide section 4.3), the one whose noise floor racecar measured,
with one change: the batch scenarios ran 3 repetitions where racecar's script runs 5.

- `--concurrency 1 --pin-server 0-15 --pin-client 32-47`; client and server JVMs both get
  `-Xms2g -Xmx2g -XX:+AlwaysPreTouch -XX:ParallelGCThreads=4 -XX:CICompilerCount=4`.
- Clients `v2-sync` (Apache5) and `v2-async` (CRT).
- Small: small-get, small-put, describe-table, `--iterations 150000 --warmup 20000 --reps 5` (run `20261027-163813`).
- Batch: batch-get, batch-put, batch-put-large, `--iterations 80000 --warmup 15000 --reps 3` (run `20261027-181054`).
  Racecar's section 4.3 changes only the iterations and warmup for batch, so it runs them with 5 repetitions. The
  plan chose 3 to keep the four-arm session near 6 hours; 3 is the minimum Requirement 34.9 allows. The null runs
  use the same counts, so the batch floors are measured with 3 repetitions too.
- Runs are interleaved: every arm runs a scenario back to back within a repetition, and the arm order reverses on
  even repetitions. Ratios are the mean of the per-repetition paired ratios.
- Host: m6g.metal (Graviton2 Neoverse-N1, 64 cores), Amazon Linux 2023, JDK 25.0.4.1. Session
  `final-e2e-20261027-162106`, 16:21–21:57 UTC on 2026-10-27; 312 benchmark runs, none failed.
- Data: `.agents/tasks/racecar-opt-e2e/e2e-data/final-20261027/` (not committed): every run's results rows and logs,
  the merged `main-merged.json` and `null-merged.json`, the cold-start CSVs and the profiles.

**Floors.** A null experiment ran `feature-final` against itself with the same settings (runs `20261027-194648` and
`20261027-203109`). The floor of a case is max(|ratio − 1|, paired spread) of that run. The floor is measured on the
feature build only and is applied to every comparison. CPU floors are 0.3–5.1% (the widest: `v2-sync` describe-table
5.1%, `v2-async` describe-table 4.2%, `v2-sync` small-get 3.5%). B/op floors are 0.0–1.1%. A verdict says "within
floor" when the difference is inside the floor. A difference beyond the floor that not every repetition shows gets
"(k of n reps)". The one such cell is `v2-sync` batch-get against `feature-c52372cac12` (−4.9%, 2 of 3 reps): the
per-repetition CPU is 408, 434 and 439 µs/op for `c52372cac12` against 410, 404 and 403 for the final build, so the
pair's own spread is 4.7%, almost the size of the difference. Treat that cell as unresolved. Because the floor
comes from the feature build alone, it does not cover an arm that is noisier than the feature build.

**Steady state.** The harness reports `steady_state=false` when JIT compilation inside the measured window exceeds
max(50 ms, 2% of wall time). Racecar's guide (section 3, rule 3) treats the per-op CPU of such runs as unusable and
says to quote mean latency next to it. 27 of the 192 main runs are not at steady state, with 0.5–1.3 s of JIT in a
21–39 s window. All 27 are `v2-async` runs of `racecar` or `baseline`:

| scenario | `racecar` reps | `baseline` reps |
|---|---|---|
| small-get | 1–5 | 1, 2, 3 |
| small-put | 1–5 | 1, 4, 5 |
| describe-table | 1–5 | 3, 5 |
| batch-get | 2 | - |
| batch-put | 1, 2, 3 | - |

No `feature-final` or `feature-c52372cac12` run is affected, and neither is any null or `--metrics` run. † in the
section 4 tables marks a CPU mean that includes such runs. Two checks:

- **Against the baseline**, the steady repetitions alone give the same ratio within the floor: small-get 0.677
  (reps 4, 5) against 0.688 for all reps, small-put 0.701 (reps 2, 3) against 0.693, describe-table 0.671 (reps 1, 2,
  4) against 0.683.
- **Against racecar** there is no steady repetition in four scenarios, so the CPU ratio cannot be checked directly.
  The paired mean-latency ratios are 1.094, 1.130, 1.097, 1.238 and 1.244 (small-get, small-put, describe-table,
  batch-get, batch-put), against CPU ratios of 1.102, 1.162, 1.103, 1.253 and 1.280. Latency also contains the mock
  server and the loopback, which are the same in both arms, so its ratio sits closer to 1 even in steady runs: on
  `v2-sync`, where every run is steady, the latency geomean against racecar is 1.293 against 1.422 for CPU. On
  `v2-async` the two differ by 2 points (1.168 and 1.188). So the `v2-async` CPU gap to racecar is about 17–19%; the
  data cannot place it more precisely. A longer window for those cells (section 8) would.

## 4. Results per client and scenario

Application CPU is `app_cpu_us_per_op`: the CPU time of the threads that run the calls, which leaves out the JIT, GC
and VM threads. B/op is all client-JVM allocation in the measured window divided by the operations (the mock server
runs in its own JVM). Means are over all repetitions. The ratios here are the mean of the per-repetition paired
ratios; `perf-report.md` divides the arm means instead, so two cells differ in the third decimal (`v2-sync`
batch-put-large 0.514 here and 0.513 there, `v2-async` describe-table 0.683 and 0.682). † marks a CPU mean that
includes runs not at steady state (section 3).

### `v2-sync`: application CPU µs/op

| scenario | `baseline` | `racecar` | `feature-c52372cac12` | `feature-final` | floor | `feature-final` / `baseline` | verdict | `feature-final` / `racecar` | verdict | `feature-final` / `feature-c52372cac12` | verdict |
|---|---:|---:|---:|---:|---:|---:|---|---:|---|---:|---|
| small-get | 151.9 | 68.6 | 115.7 | 102.2 | 3.5% | 0.673 | -32.7% | 1.493 | +49.3% | 0.884 | -11.6% |
| small-put | 142.1 | 63.8 | 108.3 | 98.4 | 2.8% | 0.693 | -30.7% | 1.543 | +54.3% | 0.910 | -9.0% |
| describe-table | 184.9 | 89.6 | 137.1 | 127.4 | 5.1% | 0.689 | -31.1% | 1.424 | +42.4% | 0.929 | -7.1% |
| batch-get | 623.5 | 293.9 | 427.1 | 405.6 | 2.5% | 0.651 | -34.9% | 1.380 | +38.0% | 0.951 | -4.9% (2 of 3 reps) |
| batch-put | 803.3 | 253.3 | 360.2 | 349.1 | 0.6% | 0.435 | -56.5% | 1.378 | +37.8% | 0.969 | -3.1% |
| batch-put-large | 1,271.8 | 493.1 | 660.0 | 652.5 | 0.3% | 0.514 | -48.6% | 1.323 | +32.3% | 0.989 | -1.1% |
| **geomean** |  |  |  |  |  | **0.600** |  | **1.422** |  | **0.938** |  |

### `v2-sync`: allocated B/op

| scenario | `baseline` | `racecar` | `feature-c52372cac12` | `feature-final` | floor | `feature-final` / `baseline` | verdict | `feature-final` / `racecar` | verdict | `feature-final` / `feature-c52372cac12` | verdict |
|---|---:|---:|---:|---:|---:|---:|---|---:|---|---:|---|
| small-get | 62,892 | 21,631 | 53,346 | 37,482 | 0.5% | 0.596 | -40.4% | 1.733 | +73.3% | 0.703 | -29.7% |
| small-put | 55,412 | 18,032 | 47,767 | 31,365 | 1.1% | 0.566 | -43.4% | 1.739 | +73.9% | 0.657 | -34.3% |
| describe-table | 66,593 | 30,220 | 58,735 | 42,548 | 0.8% | 0.639 | -36.1% | 1.408 | +40.8% | 0.724 | -27.6% |
| batch-get | 536,085 | 278,458 | 452,567 | 436,788 | 0.2% | 0.815 | -18.5% | 1.569 | +56.9% | 0.965 | -3.5% |
| batch-put | 211,995 | 57,801 | 91,948 | 76,308 | 0.1% | 0.360 | -64.0% | 1.320 | +32.0% | 0.830 | -17.0% |
| batch-put-large | 346,603 | 124,300 | 166,602 | 151,114 | 0.1% | 0.436 | -56.4% | 1.216 | +21.6% | 0.907 | -9.3% |
| **geomean** |  |  |  |  |  | **0.550** |  | **1.484** |  | **0.790** |  |

### `v2-async`: application CPU µs/op

| scenario | `baseline` | `racecar` | `feature-c52372cac12` | `feature-final` | floor | `feature-final` / `baseline` | verdict | `feature-final` / `racecar` | verdict | `feature-final` / `feature-c52372cac12` | verdict |
|---|---:|---:|---:|---:|---:|---:|---|---:|---|---:|---|
| small-get | 197.9 † | 123.5 † | 151.1 | 136.1 | 2.7% | 0.688 | -31.2% | 1.102 | +10.2% | 0.901 | -9.9% |
| small-put | 196.3 † | 117.1 † | 150.2 | 136.0 | 2.7% | 0.693 | -30.7% | 1.162 | +16.2% | 0.906 | -9.4% |
| describe-table | 232.4 † | 143.8 † | 172.7 | 158.6 | 4.2% | 0.683 | -31.7% | 1.103 | +10.3% | 0.919 | -8.1% |
| batch-get | 736.4 | 359.0 † | 484.1 | 449.7 | 0.9% | 0.611 | -38.9% | 1.253 | +25.3% | 0.929 | -7.1% |
| batch-put | 855.7 | 305.4 † | 405.0 | 390.7 | 1.1% | 0.457 | -54.3% | 1.280 | +28.0% | 0.965 | -3.5% |
| batch-put-large | 1,240.7 | 548.7 | 694.1 | 681.5 | 0.9% | 0.549 | -45.1% | 1.242 | +24.2% | 0.982 | -1.8% |
| **geomean** |  |  |  |  |  | **0.607** |  | **1.188** |  | **0.933** |  |

### `v2-async`: allocated B/op

| scenario | `baseline` | `racecar` | `feature-c52372cac12` | `feature-final` | floor | `feature-final` / `baseline` | verdict | `feature-final` / `racecar` | verdict | `feature-final` / `feature-c52372cac12` | verdict |
|---|---:|---:|---:|---:|---:|---:|---|---:|---|---:|---|
| small-get | 71,671 | 26,245 | 56,730 | 38,772 | 0.2% | 0.541 | -45.9% | 1.477 | +47.7% | 0.683 | -31.7% |
| small-put | 63,607 | 22,119 | 51,552 | 33,528 | 0.4% | 0.527 | -47.3% | 1.516 | +51.6% | 0.650 | -35.0% |
| describe-table | 91,151 | 38,600 | 65,792 | 47,898 | 0.3% | 0.525 | -47.5% | 1.241 | +24.1% | 0.728 | -27.2% |
| batch-get | 753,012 | 320,682 | 494,814 | 476,847 | 0.0% | 0.633 | -36.7% | 1.487 | +48.7% | 0.964 | -3.6% |
| batch-put | 383,731 | 62,075 | 260,318 | 242,407 | 0.0% | 0.632 | -36.8% | 3.905 | +290.5% | 0.931 | -6.9% |
| batch-put-large | 715,813 | 128,384 | 532,505 | 514,505 | 0.0% | 0.719 | -28.1% | 4.008 | +300.8% | 0.966 | -3.4% |
| **geomean** |  |  |  |  |  | **0.592** |  | **2.003** |  | **0.809** |  |

**Notes on the tables.**
- Against the baseline, the smallest CPU gain is small-put (−30.7% on both clients) and the largest `v2-sync`
  batch-put (−56.5%).
- `v2-async` batch-put and batch-put-large allocate 3.9–4.0× racecar's B/op. Most of that is the request-body copy in
  section 6.2 (about 162 KB/op on batch-put), which the baseline also makes and racecar does not.
- batch-get allocates about 158 KB/op (sync) and 156 KB/op (async) more than racecar. batch-get was not profiled, so
  the split of that gap is not known.

## 5. Marshalling vs signing, and cold start

**Marshalling vs signing** for the ≥ 100 KB request body (batch-put-large, 104,740 bytes; Requirement 34.2), from a
separate `--metrics` run (`20261027-211405`, Batch settings), because the metric publisher changes the timing.
`MarshallingDuration` is request marshalling only; `SigningDuration` contains SigV4's SHA-256 of the payload.

| client | arm | body bytes | marshalling µs | signing µs | application CPU µs/op |
|---|---|---:|---:|---:|---:|
| v2-sync | `baseline` | 104,740 | 917.6 | 95.6 | 1,261.7 |
| v2-sync | `racecar` | 104,740 | 309.2 | 79.1 | 512.6 |
| v2-sync | `feature-c52372cac12` | 104,740 | 375.7 | 94.5 | 693.5 |
| v2-sync | `feature-final` | 104,740 | 375.9 | 83.9 | 680.1 |
| v2-async | `baseline` | 104,740 | 883.4 | 99.0 | 1,258.4 |
| v2-async | `racecar` | 104,740 | 309.7 | 83.0 | 578.4 |
| v2-async | `feature-c52372cac12` | 104,740 | 377.9 | 97.0 | 723.7 |
| v2-async | `feature-final` | 104,740 | 375.6 | 86.3 | 704.3 |

- The feature build marshals the 105 KB body in 376 µs, 2.4× faster than stock (918 µs sync) and 22% slower than
  racecar (309 µs). F cut signing from 95 µs (before this round) to 84–86 µs; racecar is at 79–83 µs.

**Cold start** (Requirement 34.7): `ClientColdStartBenchmark`, 10 fresh JVMs per arm and client, pinned, same JVM
options. `build()` is the client builder's `build()`; first call is the first GetItem. Each cell is mean ± the 99.9%
half-width of the mean (Student t, 9 degrees of freedom, as in `perf-report.md`), with the sample count; for
example the baseline `v2-sync` `build()` has a standard deviation of 5.7 ms, which gives ± 8.6. Only DynamoDB was
measured, not the other Prototype_Service_Set services, so `perf-report.md` names this part of Requirement 34.7 in
its PRELIMINARY banner.

| client | arm | build() ms | first call ms | samples |
|---|---|---:|---:|---:|
| v2-sync | `baseline` | 505.9 ± 8.6 (10) | 259.7 ± 22.1 (10) | 10 |
| v2-sync | `racecar` | 393.8 ± 4.8 (10) | 169.6 ± 24.3 (10) | 10 |
| v2-sync | `feature-c52372cac12` | 473.1 ± 6.0 (10) | 423.4 ± 30.8 (10) | 10 |
| v2-sync | `feature-final` | 473.0 ± 4.2 (10) | 409.6 ± 24.4 (10) | 10 |
| v2-async | `baseline` | 442.9 ± 7.8 (10) | 257.3 ± 32.3 (10) | 10 |
| v2-async | `racecar` | 328.6 ± 8.3 (10) | 170.4 ± 29.8 (10) | 10 |
| v2-async | `feature-c52372cac12` | 415.1 ± 4.6 (10) | 424.9 ± 28.3 (10) | 10 |
| v2-async | `feature-final` | 422.3 ± 7.5 (10) | 418.4 ± 32.6 (10) | 10 |

- `build()` is 7% (sync) and 5% (async) faster than stock.
- **The first call is 58% (sync) and 63% (async) slower than stock**, and 2.4× racecar's. The feature build at
  `c52372cac12` is the same (423 ms), so this round did not cause it. The startup stacks in the smoke profiles point
  at schema initialization on the first call: `DynamoDbSchemas.<clinit>` and `DynamoDbOperations.<clinit>` allocate
  about 13 MB and 4.7 MB once per JVM. `perf-report.md` has no threshold for Requirement 34.7, so it does
  not flag this; it is listed in section 8.

## 6. Profiles: where the time goes, and whether the arms do the same work

async-profiler 4.4 `cpu` and `alloc` (JFR, converted with `jfrconv`; `alloc --total`) per arm, client and scenario
(small-get, batch-put), `--iterations 30000 --warmup 5000 --warmup-mode fixed`, with the canonical pinning and JVM
options (racecar agent guide section 4.4). Stacks are grouped by racecar's categories (`profile_agg.py`, checked from
the deepest frame), with stacks that run once per JVM (class initialization, client build, the pipeline probe) in a
separate bucket, and JIT and GC threads apart (`scripts/schema-serde/e2e_profile_categories.py`). serde is marshall,
unmarshall and JSON; signing includes the HMAC and SHA-256 work; http is the HTTP client and socket calls. The numbers
include the 5,000 warmup operations, when the code is partly interpreted, so compare them across arms, not with the
tables in section 4. "Client work" is the sum of the per-operation groups shown, including thread-sync and other
(stacks outside startup, JIT and GC that match no category); it leaves out startup, the harness, JIT and GC.

**CPU µs/op** (async-profiler, client JVM, warmup included)

| client | scenario | group | `baseline` | `racecar` | `feature-c52372cac12` | `feature-final` |
|---|---|---|---:|---:|---:|---:|
| v2-sync | small-get | serde | 52.6 | 30.0 | 35.7 | 34.3 |
| v2-sync | small-get | signing | 45.7 | 25.4 | 40.0 | 24.3 |
| v2-sync | small-get | http | 124.3 | 106.9 | 116.9 | 109.4 |
| v2-sync | small-get | pipeline-framework | 66.3 | 26.6 | 41.7 | 46.3 |
| v2-sync | small-get | endpoint-rules | 12.9 | 2.6 | 10.3 | 7.7 |
| v2-sync | small-get | retry | 8.3 | 8.3 | 4.9 | 5.4 |
| v2-sync | small-get | thread-sync | 0.3 | 0.6 | 0.0 | 0.9 |
| v2-sync | small-get | other | 7.4 | 7.1 | 10.0 | 6.0 |
| v2-sync | small-get | **client work** | 317.7 | 207.4 | 259.4 | 234.3 |
| v2-sync | batch-put | serde | 636.9 | 154.9 | 204.9 | 194.9 |
| v2-sync | batch-put | signing | 66.9 | 46.9 | 64.3 | 50.6 |
| v2-sync | batch-put | http | 146.6 | 118.9 | 142.6 | 144.9 |
| v2-sync | batch-put | pipeline-framework | 78.0 | 28.3 | 40.0 | 46.9 |
| v2-sync | batch-put | endpoint-rules | 23.7 | 9.4 | 17.1 | 20.0 |
| v2-sync | batch-put | retry | 7.4 | 3.7 | 4.0 | 5.4 |
| v2-sync | batch-put | thread-sync | 1.1 | 0.9 | 0.6 | 0.0 |
| v2-sync | batch-put | other | 7.1 | 6.0 | 7.7 | 4.9 |
| v2-sync | batch-put | **client work** | 967.7 | 368.9 | 481.1 | 467.4 |
| v2-async | small-get | serde | 53.1 | 32.0 | 38.9 | 34.6 |
| v2-async | small-get | signing | 50.3 | 27.7 | 42.3 | 20.9 |
| v2-async | small-get | http | 78.3 | 73.7 | 73.4 | 71.1 |
| v2-async | small-get | pipeline-framework | 88.6 | 25.1 | 46.3 | 43.1 |
| v2-async | small-get | endpoint-rules | 15.7 | 6.0 | 8.0 | 10.9 |
| v2-async | small-get | retry | 10.6 | 8.6 | 5.7 | 6.3 |
| v2-async | small-get | thread-sync | 18.3 | 13.4 | 15.4 | 15.4 |
| v2-async | small-get | other | 33.1 | 32.3 | 34.6 | 30.3 |
| v2-async | small-get | **client work** | 348.0 | 218.9 | 264.6 | 232.6 |
| v2-async | batch-put | serde | 671.1 | 159.7 | 206.3 | 195.4 |
| v2-async | batch-put | signing | 82.0 | 55.7 | 62.0 | 58.3 |
| v2-async | batch-put | http | 90.9 | 73.7 | 83.7 | 93.1 |
| v2-async | batch-put | pipeline-framework | 97.1 | 35.1 | 70.3 | 53.4 |
| v2-async | batch-put | endpoint-rules | 13.1 | 10.6 | 16.3 | 17.1 |
| v2-async | batch-put | retry | 10.0 | 6.9 | 6.3 | 4.9 |
| v2-async | batch-put | thread-sync | 19.4 | 16.0 | 15.7 | 19.4 |
| v2-async | batch-put | other | 32.6 | 36.6 | 34.6 | 34.0 |
| v2-async | batch-put | **client work** | 1,016.3 | 394.3 | 495.1 | 475.7 |

**B/op** (async-profiler, client JVM, warmup included)

| client | scenario | group | `baseline` | `racecar` | `feature-c52372cac12` | `feature-final` |
|---|---|---|---:|---:|---:|---:|
| v2-sync | small-get | serde | 12,493 | 7,475 | 9,302 | 9,257 |
| v2-sync | small-get | signing | 21,780 | 2,517 | 22,709 | 5,587 |
| v2-sync | small-get | http | 14,051 | 7,999 | 13,721 | 13,751 |
| v2-sync | small-get | pipeline-framework | 12,808 | 3,550 | 6,846 | 6,366 |
| v2-sync | small-get | endpoint-rules | 1,004 | 374 | 1,273 | 1,333 |
| v2-sync | small-get | retry | 1,887 | 539 | 824 | 569 |
| v2-sync | small-get | thread-sync | 0 | 0 | 0 | 0 |
| v2-sync | small-get | other | 45 | 90 | 45 | 75 |
| v2-sync | small-get | **client work** | 64,068 | 22,544 | 54,721 | 36,940 |
| v2-sync | batch-put | serde | 157,286 | 41,524 | 46,137 | 45,868 |
| v2-sync | batch-put | signing | 22,005 | 2,666 | 21,915 | 5,812 |
| v2-sync | batch-put | http | 13,497 | 8,913 | 14,231 | 13,467 |
| v2-sync | batch-put | pipeline-framework | 12,238 | 3,550 | 7,520 | 7,565 |
| v2-sync | batch-put | endpoint-rules | 1,828 | 1,064 | 2,457 | 2,576 |
| v2-sync | batch-put | retry | 1,783 | 914 | 779 | 809 |
| v2-sync | batch-put | thread-sync | 0 | 0 | 0 | 0 |
| v2-sync | batch-put | other | 15 | 105 | 60 | 60 |
| v2-sync | batch-put | **client work** | 208,651 | 58,735 | 93,098 | 76,156 |
| v2-async | small-get | serde | 17,212 | 10,441 | 11,789 | 11,444 |
| v2-async | small-get | signing | 24,462 | 3,610 | 22,559 | 5,438 |
| v2-async | small-get | http | 8,538 | 6,306 | 9,797 | 7,085 |
| v2-async | small-get | pipeline-framework | 19,069 | 4,554 | 11,654 | 11,639 |
| v2-async | small-get | endpoint-rules | 1,213 | 225 | 1,318 | 1,243 |
| v2-async | small-get | retry | 1,902 | 1,258 | 854 | 644 |
| v2-async | small-get | thread-sync | 0 | 0 | 0 | 0 |
| v2-async | small-get | other | 509 | 404 | 824 | 734 |
| v2-async | small-get | **client work** | 72,906 | 26,799 | 58,795 | 38,228 |
| v2-async | batch-put | serde | 158,260 | 44,280 | 47,920 | 47,590 |
| v2-async | batch-put | signing | 23,728 | 3,325 | 21,885 | 5,617 |
| v2-async | batch-put | http | 9,153 | 6,426 | 9,317 | 6,696 |
| v2-async | batch-put | pipeline-framework | 175,322 | 4,194 | 169,300 | 170,184 |
| v2-async | batch-put | endpoint-rules | 1,828 | 1,228 | 2,442 | 2,277 |
| v2-async | batch-put | retry | 1,648 | 1,094 | 824 | 734 |
| v2-async | batch-put | thread-sync | 0 | 0 | 0 | 0 |
| v2-async | batch-put | other | 240 | 360 | 659 | 659 |
| v2-async | batch-put | **client work** | 370,177 | 60,907 | 252,347 | 233,757 |

### 6.1 What the profiles show

- **Serde.** The feature build's serde is close to racecar's: CPU 34 vs 30 µs/op (small-get) and 195 vs 155–160
  µs/op (batch-put); B/op 9.3 vs 7.5 KB (sync small-get) and 46 vs 42 KB (sync batch-put). The batch-put allocation
  in both is the request buffer: one 42 KB `ByteBufferOutputStream` array (feature) and one 37 KB
  `FastJsonGenerator` array (racecar). Stock spends 637 µs/op and 157 KB/op here.
- **Signing.** After F, the feature build's signing is at racecar's level: 24 vs 25 µs/op (sync small-get) and
  21 vs 28 (async). Allocation is 5.6 KB against racecar's 2.5 KB; the difference is the per-call auth option copy
  (`DefaultAuthSchemeOption.toBuilder`, `CollectionUtils.deepCopyMap`), the area of E13, which was rejected as too
  small.
- **Pipeline framework and endpoint rules.** The largest remaining CPU gap: 46 vs 27 µs/op (sync small-get) and
  43 vs 25 (async), plus endpoint rules 8–20 vs 3–11 µs/op. These are the deferred racecar rows: H4 (placeholder auth
  scheme), H5 (interceptor chain built once), H10 (execution attributes from a template), D2 (dense
  `ExecutionAttributes`) and H6 (BDD endpoints).
- **HTTP.** Close on CPU. The feature build allocates 13.8 KB/op on Apache5 against racecar's 8.0 KB: the
  `Apache5HttpRequestFactory` header streams (D1's target); requests with a body add the 4 KB
  `InputStreamEntity` copy buffer of section 6.2.
- **Thread-sync and other.** On `v2-async` these are 13–19 µs/op of thread synchronization and 30–37 µs/op of
  uncategorized stacks, at the same level in every arm, so they explain none of the gaps. On `v2-sync` both are
  under 11 µs/op.

### 6.2 Work one arm does that another skips

The check asks, per category, whether one arm does work another arm skips. Two differences:

1. **The request body is copied on `v2-async` (feature and stock, not racecar).** `SimpleHttpContentPublisher` reads
   the body through `IoUtils.toByteArray`, growing a `ByteArrayOutputStream`: 162 KB/op on batch-put for a body of
   about 42 KB (the pipeline-framework allocation in the table above). The feature design avoids this copy when the
   body provider exposes its buffer (`contentAsByteBufferOrNull`, racecar A). Here it does not, because
   `ProtocolMarshalling.requestBody` gives interceptors a `RequestBody` whose provider wraps the stream in a
   `LengthAwareInputStream` lambda, and `RequestMutationStages` puts that provider back on the request, which hides
   the codec buffer. On `v2-sync` the same wrapper makes Apache5 stream the body through `InputStreamEntity` (4 KB
   buffer) instead of sending the buffer as a `ByteArrayEntity`. Stock copies the same way, so this is not extra
   work against the baseline; it is work racecar removed and the feature build was meant to remove. It explains
   most of the `v2-async` batch-put and batch-put-large allocation gap to racecar (+180 KB and +386 KB/op).
2. **First-call schema initialization** (section 5): the feature build initializes the generated schema classes,
   which neither stock nor racecar has. This is one-time work and is in the startup bucket, not in the per-operation
   numbers.

Nothing else stands out: no category where the feature build does per-operation work that both other arms skip, and
no category the feature build skips that the others do.

## 7. Optimization decisions

Each candidate was measured on this host with `optimization_experiment.sh` (a fresh or reused null, then the A/B)
unless its record says otherwise. Decisions follow the procedure in [`optimizations/README.md`](optimizations/README.md).

| id | what | decision | result | record |
|---|---|---|---|---|
| SJ-0f0bedf59 (+H9) | smithy-java user agent app ID once per client | Not applicable | V2 already resolves it once per client; no measurement | [SJ-0f0bedf59.md](optimizations/SJ-0f0bedf59.md) |
| B1 | header copy-on-write after `toBuilder()` | Rejected | Targets saved 309–622 B/op beyond floor; `v2-sync` small-put 146 B/op inside its 0.4% floor | [B1.md](optimizations/B1.md) |
| E12 | CRT request headers straight into the array | **Kept** | `v2-async` small-get −4.3% B/op, small-put −4.7% (floors 0.2–0.3%) | [E12.md](optimizations/E12.md) |
| E13 (+`1f68318ce`) | auth option copied only when something changed | Rejected | `v2-async` −261/−188 B/op; `v2-sync` inside its floors | [E13.md](optimizations/E13.md) |
| F (+`c62499ffd`) | SigV4 fast-path header signer | **Kept** | App CPU −9.9% to −13.6% on the four targets; JMH signer −37% to −42%; 15.5–16.2 KB/op less everywhere | [F.md](optimizations/F.md) |
| D1 | Apache5 header filter loop | Rejected | Alloc −727/−841 B/op beyond floor, CPU no gain | [D1.md](optimizations/D1.md) |
| E6 | JSON string escape, 4 characters per iteration | Deferred, not measured | Scope cut; laptop smoke JMH +7.1% | [E6.md](optimizations/E6.md) |
| E7 | JSON whitespace skip out of line | Deferred, not measured | Scope cut; laptop smoke JMH +4.8% | [E7.md](optimizations/E7.md) |
| SJ-ebe122c96 | invoke only overridden interceptor hooks | Deferred, not measured | Expected 0.05–0.16 µs/op, below the CPU floors | [SJ-ebe122c96.md](optimizations/SJ-ebe122c96.md) |
| SJ-298b5d799 | skip retry debug-log work below DEBUG | Deferred, not measured | Probe −16 B/op and 5–8 ns/op | [SJ-298b5d799.md](optimizations/SJ-298b5d799.md) |

- **D1 would be kept with allocation-only targets.** D1's targets were CPU and allocation; it saved allocation
  beyond the floor and no CPU. With allocation as the only target, the same data gives KEEP. It can be re-decided
  from its record without a new run.
- **Overlaps with smithy-java.** E13 was measured without the `1f68318ce` half: a probe showed the merge would add the
  placeholder's null `ChecksumAlgorithm` on every harness call, so it saves nothing here. F includes `c62499ffd`'s
  per-key HMAC pad state and two-digit hex table; its SWAR and Latin-1 parts need JDK 9+ and are excluded (FU-23).
- **Racecar A is not fully in effect.** Row A of the decision table (the zero-copy request body, Requirement 13.6)
  reads "Applied", but this run shows the codec buffer does not reach the HTTP clients (section 6.2). The row now
  carries that note, and FU-26 tracks the fix.
- The decision table is [`racecar-decisions.md`](racecar-decisions.md); FU-25 in
  `.kiro/specs/schema-decoupling-serde/followups.md` tracks the smithy-java pipeline items, and FU-26 to FU-28 the
  findings of this run.

## 8. What is left

- **The request-body copy (section 6.2; FU-26).** Keep the codec buffer visible through the interceptor
  `RequestBody` (for example, a provider that returns the delegate's `contentAsByteBufferOrNull` when the length
  check cannot fail). Expected: about −162 KB/op on `v2-async` batch-put and the matching gain on batch-put-large;
  less on sync.
- **First-call cost** (section 5; FU-27): +150 ms against stock, from schema class initialization.
- **batch-get allocation** (FU-28): about 157 KB/op above racecar on both clients, not profiled in this run.
- **`v2-async` CPU against racecar** (section 3): the racecar means of four scenarios contain no steady run. If the
  gap needs to be known better than "17–19%", rerun those cells with a longer window (for example
  `--iterations 300000`) in a paired session with `feature-final`.
- **Pipeline framework**: the deferred racecar rows H4, H5, H10, D2 and H6 hold the remaining CPU gap to racecar.
  H1, H5 and D2 change public behavior and need an API review first.
- **Requirement 37.9** (feature B/op ≤ racecar B/op) fails on every case; `perf-report.md` lists them.
- **Unmeasured requirement rows**, so `perf-report.md` keeps its PRELIMINARY banner and names them: Requirement 34.8
  (runtime codegen, deferred by OD-6); Requirement 34.7 for the Prototype_Service_Set services other than DynamoDB;
  and Requirement 34.5's smithy-java arm on the same host and JDK (see the smithy-java bullet below).
  Requirement 34.6 (the hot-path check) is checked by `scripts/schema-serde/hot_path_check.sh`, outside both
  reports. `v2-sync` describe-table CPU is inconclusive under Requirement 34.11 (floor 5.1% > 5%).
- **Retry strategy allocation.** The SJ-298b5d799 probe found the retry strategy allocates 360–376 B per successful
  call (about 1% of small-get B/op), a larger target than the logging guard it was measuring.
- **Deferred candidates**: E6 and E7 (re-measure against the ported writer and reader, after FU-23), SJ-ebe122c96 and
  SJ-298b5d799 (below the e2e floors). No candidate hit the scheduling cutoff.
- **A smithy-java arm** was not added. Racecar measured a smithy-java 1.5.1 DynamoDB client in its own harness (a
  Gradle-generated client, `test/benchmark-smithy-java`, and smithy-java runtime dependencies in the harness pom).
  Our harness was ported without that client. Adding it changes the harness commit, so all four arms would have to
  be rebuilt and the whole session (about 5.6 h) rerun. Measuring a current smithy-java (1.8.0) also needs the
  DynamoDB client regenerated with 1.8.0 codegen (Gradle, online) and a matching runtime; racecar hit a runtime
  version check (1.5.1 vs 1.6.1). smithy-java's own cross-SDK harness (`8f038fd5a`) runs other models with a stub or
  fixture transport and its own CPU runner, so its numbers are not comparable to these. The recorded smithy-java
  column in `perf-reference.json` stays the reference.

## 9. Reproduction

From a checkout of `perf/racecar-e2e` (scripts at the commit of this report), JDK 21 for the builds:

```
# 1. Build each arm's harness jar from the one harness commit (one SDK worktree per commit)
export PAIRED_AB_WORKTREE_ROOT=/private/tmp/rce-ab
for arm in baseline=fc8b74e9fe21 racecar=dc26e4aee93 feature-c52372cac12=c52372cac12 feature-final=fc417d35236; do
    scripts/schema-serde/paired-ab.sh --null "$arm" --build-only --out /private/tmp/rce-exp/final
done
# 2. Deploy to the host and start the session (it queues on ~/bench.lock)
scripts/schema-serde/e2e-remote.sh setup --if-needed
scripts/schema-serde/e2e-remote.sh deploy --jar /private/tmp/rce-exp/final/jars/baseline.jar ...   # all four
scripts/schema-serde/e2e-remote.sh start final-e2e.sh
#    final-e2e.sh runs, on the host:
#    bash ./repo/scripts/schema-serde/e2e-final-session.sh --out ~/e2e-racecar/out/final-<date> \
#        --jar baseline=<jar> --jar racecar=<jar> --jar feature-c52372cac12=<jar> --jar feature-final=<jar> \
#        --null-arm feature-final
scripts/schema-serde/e2e-remote.sh wait 1700 <session>     # repeat until it exits 0
scripts/schema-serde/e2e-remote.sh fetch --dest <dir> final-<date>
# 3. Merge the two settings groups, then the tables, the profile groups and the perf report
S=scripts/schema-serde/paired_ab_summary.py
python3 $S merge main.json <dir>/S/<run>/paired-ab.json <dir>/B/<run>/paired-ab.json
python3 $S merge null.json <dir>/nullS/<run>/paired-ab.json <dir>/nullB/<run>/paired-ab.json
python3 scripts/schema-serde/e2e_metal_tables.py main.json null.json --feature feature-final \
    --compare baseline,racecar,feature-c52372cac12 --metrics-run <dir>/metrics/<run>/paired-ab.json --cold <dir>/cold
python3 scripts/schema-serde/e2e_profile_categories.py <dir>/profiles \
    --arms baseline,racecar,feature-c52372cac12,feature-final
python3 $S report main.json --null null.json --reference docs/design/schema-serde/perf-reference.json \
    --notes docs/design/schema-serde/perf-notes.json --roles baseline=baseline,racecar=racecar,feature=feature-final \
    --cold-start baseline=<dir>/cold/baseline-v2-sync.csv --cold-start baseline=<dir>/cold/baseline-v2-async.csv \
    --cold-start racecar=<dir>/cold/racecar-v2-sync.csv --cold-start racecar=<dir>/cold/racecar-v2-async.csv \
    --cold-start feature-final=<dir>/cold/feature-final-v2-sync.csv \
    --cold-start feature-final=<dir>/cold/feature-final-v2-async.csv \
    --metrics-run <dir>/metrics/<run>/paired-ab.json \
    --unmeasured "Requirement 34.8 (RuntimeCodegenMode, deferred by OD-6; see the last section); Requirement 34.7 \
for the Prototype_Service_Set services other than DynamoDB (cold start was measured for DynamoDB only); and \
Requirement 34.5's smithy-java arm on this host and JDK (smithy-java appears only as numbers racecar recorded on \
c6g.metal with JDK 25.0.4, for \`v2-sync\` and some scenarios; e2e-metal-report.md section 8 says what adding the arm \
takes)" \
    --out docs/design/schema-serde/perf-report.md
```

## Addendum: the request-body copy fix (section 6.2, FU-26)

The request-body copy described in section 6.2 item 1 is fixed on `fix/async-body-copy`, merged into
`feature/pov/schema-decoupling` (`91b36bc8925` to `89c7cdf5071`). `ProtocolMarshalling.requestBody` now wraps the
codec body in a package-private `LengthAwareContentStreamProvider` in place of the `LengthAwareInputStream` lambda.
It returns the same length-limited stream, and it returns the codec buffer from `contentAsByteBufferOrNull()` only
when the buffer's length equals `Content-Length`. CRT async therefore publishes the buffer without
`IoUtils.toByteArray`, and Apache5 sends a `ByteArrayEntity`. The query-to-body move now uses an array-backed
provider, URL connection writes the buffer in one write, and CRT sync copies it straight into CRT's buffer. The copies
and reads that remain are FU-29; FU-30 tracks `WRITE_THROUGHPUT`, which is no longer reported for sync
non-streaming bodies over 4 KiB. The new behavior is recorded in [`porting-deviations.md`](porting-deviations.md).

Metal A/B on the same host type and JDK as this report (Neoverse-N1, JDK 25.0.4.1), run `20261028-054716` in
session `fabc-metal-20261028-050109`. `base` is SDK `29df8192776` and `fix` is SDK `9f1905e7d89` (built before the
rebase as `fb496dbbd7a`; the Java sources are identical). Both jars come from harness commit `fed6d903057`. Settings
are the batch settings of section 3 (`--iterations 80000 --warmup 15000 --reps 3`, canonical pinning and JVM options,
interleaved arms) for all three scenarios, so small-put ran with fewer iterations and repetitions than in section 4.
36 of 36 runs passed. This session had no null run, so a change counts only when all 3 paired repetitions move the
same way. Δ is fix against base, on the means of the 3 repetitions.

| client | scenario | base ops/s | fix ops/s | Δ ops/s | base B/op | fix B/op | Δ B/op |
|---|---|---:|---:|---:|---:|---:|---:|
| v2-sync | small-put | 7,167 | 7,525 | +5.0% | 31,511 | 27,116 | −4,395 (−13.9%) |
| v2-sync | batch-put | 2,480 | 2,564 | +3.4% | 76,407 | 72,047 | −4,360 (−5.7%) |
| v2-sync | batch-put-large | 1,390 | 1,475 | +6.1% | 151,062 | 146,954 | −4,107 (−2.7%) |
| v2-async | small-put | 5,826 | 5,775 | −0.9% (no change) | 33,694 | 28,267 | −5,427 (−16.1%) |
| v2-async | batch-put | 2,231 | 2,340 | +4.9% | 242,383 | 72,743 | −169,640 (−70.0%) |
| v2-async | batch-put-large | 1,308 | 1,388 | +6.1% | 514,463 | 147,249 | −367,213 (−71.4%) |

- B/op fell in every cell and every repetition. The `v2-async` drops (−170 KB and −367 KB/op) remove most of the
  +180 KB and +386 KB/op batch allocation gap to racecar from section 6.2. After the fix, `v2-async` and `v2-sync`
  allocate about the same on batch-put and batch-put-large.
- Throughput rose 3.4–6.1% and application CPU fell 5–9% in five of the six cells, with all 3 repetitions moving the
  same way. `v2-async` small-put throughput did not change measurably: its per-repetition range is −7.9% to +4.1%,
  because one base repetition ran fast.
- No cell regressed.
- Data: `.agents/tasks/fix-async-body-copy/e2e-metal/fabc-metal-20261028/` (not committed).

## Addendum: shape-local schemas and lazy operation accessors (HL-D, section 5 cold start)

HL-D became the default schema-path codegen on `perf/adopt-hl-d`, merged into `feature/pov/schema-decoupling`
(`a6588306ab1` to `fdfc12cfaca`). Each model class now builds its own `SCHEMA`, recursive and class-less shapes live
in `<Svc>SchemaHolders`, enum classes are resolved on first use, and `<Svc>Operations` creates each operation in a
static accessor on its first call. P-A, the previous output, is the codegen-time rollback
(`-Daws.codegen.schemaLayout=partitions -Daws.codegen.operationsShape=constants`; see
[`porting-deviations.md`](porting-deviations.md)).

Metal check on the same host type and JDK as this report (Neoverse-N1, JDK 25.0.4.1), session
`hld-metal-20261029-203848`. `before` is SDK `a6588306ab1` (P-A). `after` is SDK `7c037b3ef5a`, the reviewed HL-D
tree before review round 1 and the rebase. The jars built at the merged head `fdfc12cfaca` match the `after` jars:
the E2E harness jar differs only in its provenance file. The serde JMH jar differs only in its Maven
`pom.properties`, the key order of 5 intermediate model JSON files (equal as JSON), and the bundled
`OperationsClassSpec` classes. That codegen class changes no generated output for these models. Both E2E jars come
from harness commit `fed6d903057`.

**Cold start** (DynamoDB `ClientColdStartBenchmark`, 10 fresh JVMs per arm and client, the settings of section 5).
Each cell is mean ± the 99.9% half-width of the mean (Student t, 9 degrees of freedom), with the sample count. Cold
start has no null run; the change column gives Welch's 99.9% interval of the difference of the means.

| client | arm | build() ms | first call ms | samples |
|---|---|---:|---:|---:|
| v2-sync | `before` (P-A) | 477.7 ± 13.2 | 413.0 ± 34.2 | 10 |
| v2-sync | `after` (HL-D) | 480.0 ± 7.3 | 215.9 ± 23.7 | 10 |
| v2-async | `before` (P-A) | 415.8 ± 9.8 | 412.0 ± 34.3 | 10 |
| v2-async | `after` (HL-D) | 419.4 ± 9.1 | 216.7 ± 30.5 | 10 |

| client | metric | after − before | change |
|---|---|---:|---:|
| v2-sync | build() | +2.3 ± 13.1 ms | +0.5% (no change) |
| v2-sync | first call | −197.2 ± 34.9 ms | −47.7% |
| v2-async | build() | +3.6 ± 11.0 ms | +0.9% (no change) |
| v2-async | first call | −195.3 ± 37.7 ms | −47.4% |

- The first DynamoDB call is 197 ms (sync) and 195 ms (async) faster, and `build()` does not change. The `before`
  first call (412–413 ms) matches section 5's `feature-final` (410–418 ms), so this session reproduces the gap that
  section 5 reports. In section 5's session, stock V2 took 257–260 ms and racecar 170 ms. Those numbers come from a
  different session, so the comparison is approximate: HL-D's first call (216–217 ms) is now below stock and about
  46 ms above racecar.
- On the laptop (JDK 21), the first DynamoDB request loads 807 classes instead of 1,655, and the first CloudWatch
  request loads 781 instead of 1,295.

**Serde unmarshalling** (the 5 `serde/*UnmarshallBenchmark` classes, all 28 cases, `serde-ab.sh --reps 3 --order
alternate --pin 32-47`, `-f 2 -wi 5 -w 2s -i 5 -r 2s`, the JVM options of section 3; run `20261029-204126`). Floors
come from the null run `20261023-011610`. That null run covers only the smallest and largest case per class, so 18
of the 28 rows take the largest floor of their class.

| class | ns/op geomean after/before | B/op geomean | rows outside the floor |
|---|---:|---:|---|
| JsonRpc10 | 0.995 | 1.000 | ns/op: `GetItemOutput_Baseline` 1.078 slower; `GetItemOutput_S` 0.955 and `GetItemOutputBinary_L` 0.976 faster |
| Query | 1.000 | 0.999 | none |
| RestJson | 0.987 | 1.052 | B/op: `GetObject_S`, `GetObject_M`, `GetObject_L`, `CopyObjectOutput_M`, each +416 B/op |
| RestXml | 0.992 | 0.996 | none |
| RpcV2Cbor | 0.998 | 1.001 | ns/op: `GetItemOutput_Baseline` 1.049 slower |
| **all 28** | 0.994 | 1.009 | |

- Steady-state unmarshalling time does not change: the overall geomean is 0.994. The 4 ns/op rows outside the floor
  go both ways, from 4.5% faster to 7.8% slower, and 3 of them are under 2.1 µs/op.
- RestJson `GetObject` and `CopyObjectOutput_M` allocate 416 B/op more under HL-D (3,408 to 3,824 B/op on
  `GetObject_S`), in every fork of every repetition. The same operations over RestXml do not change. The cause is
  not known yet. The generated response class now builds its `SCHEMA` itself instead of reading it from the
  partition, and finding the cause needs an allocation profile of both arms.
- Data: `.agents/tasks/adopt-hl-d/evidence/metal/` (not committed).
