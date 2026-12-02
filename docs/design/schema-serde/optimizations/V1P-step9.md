# Step 9 record: per-client constants bundle (H10 + H7 + H9), against step 8
This record covers a paired A/B of the step 8 jar (`bd7dfdef09b`, the last kept state per `steps/step8/record.md`)
against the step 9 jar (carrying branch `feature/pov/v1-parity` head `f33b439cd97`). That head is step 8, plus the step 8
docs commit `6f091748459` and the six step 9 commits:
- `f6cfd8cf6df` `perf(core): seed client attributes from a template` (9a, H10, racecar `efe1dbeea61`);
- `0e5c4dc2bd7` `perf(sdk-core): cache auth scheme resolution per client` (9b, H7, racecar `d1268ef2e7b`);
- `eaeac9cbd24` `perf(codegen): hold resolver callbacks in fields` (9c, H7, racecar `0dd827e80c5`);
- `852b491a79d` `perf(sdk-core): cache the User-Agent header per client` (9d, H9, racecar `0d2a25e4686`; replaces step 4b's
  User-Agent path);
- `355916da9ee` `perf(core): resolve constant business metrics once` (9e, H9, racecar `d16a26246f5`);
- `f33b439cd97` `perf(utils): skip forwarding on completed futures` (9f, H9, racecar `0528ec3c615`).

The code difference between the arms is therefore the step 9 bundle alone (`git diff 6f091748459 f33b439cd97` touches
`utils`, `sdk-core`, `aws-core` and `codegen` main code, their tests, the codegen fixtures and six changelog entries).
The code review (`review.md`) approved the range with no findings. V1 ran in both jars as the control. The roadmap
numbers come from the ladder session; the numbers here are per-step evidence.

**Layout: 6 concurrent pinned lanes, 2 reps per lane, 12 reps per arm** (plan 5.2a and the AMENDMENT of 2026-11-30, the
layout of steps 3-8). Lane L pins its mock server to cores `8L..8L+3` and its client JVM to `8L+4..8L+7`, port
`19080+L`; cores 48-63 stay idle. The floors are the **6-lane floors** from `runs/null/null-merged.json`
(`steps/null/raw/null-lanes6`), not the serial floors in `steps/null/record.md`, because floors are valid only for the
layout they were measured in.

**Verdict: KEEP.** Step 9 is decided on B/op (plan 5.4 and the AMENDMENT of 2026-12-01: v2-sync `alloc_bytes_per_op`
on small-get and small-put). `optimization_experiment.py verdict V1P-9` (`verdict.md`) found both targets beyond their
floors:
- v2-sync small-get B/op fell −7.11% against a 0.81% floor (12/12 wins).
- v2-sync small-put B/op fell −8.61% against a 0.36% floor (12/12 wins).

The guards passed. Application CPU, reported as the user asked although it does not decide step 9, fell on every V2
cell beyond its floor: v2-sync −8.95% and −7.12%, v2-async −7.86% and −9.52%. The V1 control stayed inside its floors,
and no lane was an outlier. Nothing was reverted. **The step 9 jar (`jars/step9/jars/step9.jar`, `f33b439cd97`) is the
last kept state.**

## Result (application-thread CPU per op, mean of 12 reps per arm)
| scenario | client | step 8 µs/op | step 9 µs/op | Δ µs | Δ | floor (6 lanes) | beyond floor by | wins (step 9 lower)/N | spread |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| small-get | V1 | 116.15 | 116.68 | +0.53 | +0.46% | 1.96% | (inside) | 4/12 | ±1.56% |
| small-get | **v2-sync** | 89.09 | 81.07 | −8.02 | **−8.95%** | 1.79% | 7.16 pp | **12/12** | ±5.00% |
| small-get | v2-async | 153.12 | 140.92 | −12.20 | **−7.86%** | 3.22% | 4.64 pp | 12/12 | ±3.90% |
| small-put | V1 | 98.37 | 98.48 | +0.11 | +0.12% | 3.03% | (inside) | 6/12 | ±2.58% |
| small-put | **v2-sync** | 82.30 | 76.37 | −5.93 | **−7.12%** | 3.00% | 4.12 pp | **11/12** | ±4.37% |
| small-put | v2-async | 152.26 | 137.72 | −14.54 | **−9.52%** | 3.84% | 5.68 pp | 12/12 | ±2.41% |

Δ is the mean of the per-rep paired ratios minus 1. The floor is `max(|ratio − 1|, spread)` from the 6-lane null.
- **v2-sync (the parity gate):** −9.0% and −7.1% at 12/12 and 11/12. Impact on the small-get + small-put sum:
  **−8.10%** (paired per rep, ±3.78%, 12/12), 171.39 → 157.43 µs, which is −13.96 µs. Every lane fell: lane ratios are
  0.885-0.943 on small-get and 0.898-0.961 on small-put (`raw/step9/merged-S/lanes.md`).
- **Per rep pair:** on small-get every pair fell, by 2.1-16.2%, and all 12 by more than the 1.79% floor. On small-put
  11 pairs fell by 3.0-16.0%; r1 rose +0.2% (80.8 against 80.6 µs). 10 of the 11 falling pairs cleared the 3.00% floor.
- **v2-async (guard):** −7.9% and −9.5%, both 12/12. Impact on the sum: **−8.73%** (±2.22%, 12/12), 305.38 → 278.64 µs,
  which is −26.74 µs. Every rep pair fell (small-get 1.0-14.4%, small-put 4.5-11.9%).
- **V1 control:** +0.5% and +0.1%, inside its floors, 4/12 and 6/12 wins. V1 impact on the sum is +0.30% (±1.51%, 7/12).
  V1 did not move beyond its floor, so plan 5.4's rerun condition does not apply.
- **A/B spreads against the floor:** both v2-sync app-CPU cells are wider than their null floors: small-get ±5.00%
  against 1.79%, and small-put ±4.37% against 3.00%. As in steps 7 and 8, the wider spread comes mostly from the
  candidate arm. Its per-rep values range 75.8-88.0 µs on small-get and 72.4-80.8 on small-put, against 85.5-93.2 and
  78.0-87.3 for step 8. v2-async small-get is slightly wider (±3.90% against 3.22%). The other three cells are inside.
  Every cell's mean change is larger than its spread, and the pooled means decide.

### Ops per application-CPU-second (1e6 / µs)
| client | small-get step 8 → step 9 | small-put step 8 → step 9 |
|---|---|---|
| V1 | 8,610 → 8,570 | 10,166 → 10,154 |
| v2-sync | 11,224 → **12,336** | 12,151 → **13,095** |
| v2-async | 6,531 → **7,096** | 6,568 → **7,261** |

### Remaining gap (V1 = mean of all 24 V1 runs per scenario: 116.42 + 98.42 = 214.84 µs)
| arm | client | small-get | small-put | sum | remaining gap | gap vs same-jar V1 |
|---|---|---:|---:|---:|---:|---:|
| step 8 (previous kept state) | v2-sync | 89.09 | 82.30 | 171.39 | −43.45 µs | −43.12 |
| **step 9 (kept)** | v2-sync | 81.07 | 76.37 | 157.43 | **−57.41 µs** | −57.73 |
| step 8 (previous kept state) | v2-async | 153.12 | 152.26 | 305.38 | +90.53 µs | +90.86 |
| **step 9 (kept)** | v2-async | 140.92 | 137.72 | 278.64 | **+63.80 µs** | +63.47 |
- **After step 9 the remaining gap is v2-sync −57.4 µs and v2-async +63.8 µs.**
- v2-sync is 26.7% below V1 on the sum. Small-get is 35.4 µs below V1 (81.07 against 116.42), and small-put is
  22.1 µs below (76.37 against 98.42).
- v2-async is still 29.7% above V1 on the sum: small-get +24.5 µs, small-put +39.3 µs.
- This session's step 8 arm is 0.96 µs below the step 8 session's step 8 arm on v2-sync (171.39 against 172.35). It is
  3.27 µs above on v2-async (305.38 against 302.11), and V1 measured 214.84 against 216.26. These differences are inside
  the session-to-session variation the 6-lane null allows, and the paired comparison does not depend on them.

## Allocation and other metrics (paired, step 9 vs step 8; floors from the 6-lane null)
| scenario | client | B/op (Δ, floor, wins, spread) | whole-process CPU µs/op (Δ, floor) | mean latency µs (Δ, floor) |
|---|---|---|---|---|
| small-get | V1 | 40,437 → 40,527 (+0.22%, 0.54%, 3/12, ±0.47%) | 117.73 → 118.24 (+0.43%, 1.96%) | 158.42 → 159.30 (+0.56%, 1.44%) |
| small-get | **v2-sync** | 30,771 → 28,583 (**−7.11%**, 0.81%, **12/12**, ±0.61%) | 89.94 → 81.92 (**−8.85%**, 1.83%) | 132.63 → 124.71 (**−5.94%**, 1.31%) |
| small-get | v2-async | 39,372 → 36,895 (**−6.29%**, 0.21%, 12/12, ±0.34%) | 157.63 → 145.93 (**−7.32%**, 3.89%) | 175.31 → 165.04 (**−5.79%**, 2.61%) |
| small-put | V1 | 37,033 → 37,001 (−0.09%, 0.76%, 6/12, ±0.56%) | 99.96 → 99.86 (−0.10%, 3.06%) | 140.49 → 140.67 (+0.14%, 2.55%) |
| small-put | **v2-sync** | 25,118 → 22,955 (**−8.61%**, 0.36%, **12/12**, ±0.29%) | 83.08 → 76.99 (**−7.23%**, 2.98%) | 126.55 → 120.24 (**−4.95%**, 2.42%) |
| small-put | v2-async | 31,742 → 29,275 (**−7.77%**, 0.21%, 12/12, ±0.29%) | 156.97 → 142.19 (**−9.39%**, 3.64%) | 175.07 → 161.52 (**−7.73%**, 2.98%) |
- **Allocation (the deciding metric):** −2,188 and −2,163 B/op on v2-sync, −2,477 and −2,467 B/op on v2-async. Every
  V2 rep pair fell by 5.8-9.1%, so the smallest single pair is 7× the largest V2 B/op floor. The v2-sync B/op spreads
  (±0.61%, ±0.29%) are inside their floors. The v2-async B/op spreads (±0.34%, ±0.29%) are a little wider than their
  0.21% floors, and the changes are 30-37× those floors.
- **Whole-process CPU** (JIT, GC and VM threads included) tracks application CPU within 0.6 points on every cell.
- **Latency:** v2-sync −7.9 and −6.3 µs (12/12 and 11/12), v2-async −10.3 and −13.6 µs; all beyond their floors. V1 is
  flat. At concurrency 1 the v2-sync latency change matches the CPU change on small-put (−6.3 against −5.9 µs) and on
  small-get (−7.9 against −8.0 µs). p99 fell by 8.1 and 6.1 µs on v2-sync and by 5.5 and 14.0 µs on v2-async
  (`profiles-diff/run-stats.md`).
- **JIT and GC per run** (`profiles-diff/run-stats.md`): v2-sync JIT 38 → 36 ms (small-get) and 46 → 41 ms (small-put).
  GC 40.8 → 41.6 ms at 4.9 collections (small-get) and 33.9 → 26.0 ms at 4.0 → 3.1 collections (small-put). v2-async
  JIT went 738 → 846 ms (small-get) and 801 → 785 ms (small-put), and GC went 49.0 → 49.4 ms and 41.2 → 31.9 ms (one
  collection fewer on small-put). V1 was flat on GC (64.7 → 66.6 and 55.9 → 55.5 ms). GC time is at most
  0.04 µs/op either way, so it does not explain the application-CPU change.

## steady_state and latency
| scenario | client | runs | steady_state=false |
|---|---|---:|---|
| small-get, small-put | V1, v2-sync | 24 each | none |
| small-get | v2-async | 24 | step 8 reps 2, 4, 11, 12; step 9 reps 1, 2, 3, 5, 6, 7, 8, 10, 11 |
| small-put | v2-async | 24 | step 8 reps 1, 3, 4, 6, 7, 8, 9, 11, 12; step 9 reps 1-11 |
- V1 and v2-sync were at steady state in every run, so the gate cells are not affected.
- v2-async was often not steady, and less often in the step 9 arm. On small-get 8 step 8 runs and 3 step 9 runs were
  steady. On small-put 3 step 8 runs and 1 step 9 run were. Steady runs only (app CPU / latency µs):
  - small-get: step 8 (8 runs) 153.82 / 176.16 against step 9 (3 runs) 138.33 / 163.37, which is −10.1% / −7.3%;
  - small-put: step 8 (3 runs) 153.10 / 175.73 against step 9 (1 run) 134.90 / 159.90, which is −11.9% / −9.0%.
- These agree in direction with the all-run means (app CPU −7.9% and −9.5%, latency −5.8% and −7.7%). The steady
  samples are too small to give their own floor, and v2-async does not decide the verdict.

## Mechanism (equal-op profiles)
**Method.** As in steps 6-8: each (client, scenario) case ran in its own lane (lanes 0-3, with the S-phase pins, ports
and TUNE). Both arms of a case ran back to back in that lane, with the arm order alternated by lane and mode and
`--warmup-mode fixed`: alloc 35,000 + 5,000 ops; cpu 300,000 + 30,000 ops, 10 ms interval. Values are per op over
warmup + measured ops, from the whole client JVM with JIT/GC/VM threads excluded. One cpu sample is 0.03 µs/op. One
alloc sample is about 13 B/op: async-profiler records allocation in 512 KiB-1 MiB TLAB-sized events, so an alloc site
below about 50 B/op is a sample or two. A single profile per arm has no floor. It shows where the cost moved, and the
S phase measures how much. Data: `raw/step9/P/results.csv`. Scripts: `profiles-diff/frame_us.sh`, which runs
`tools/frame_us.py` (inclusive frame groups per step 9 site) and `profiles-diff/sdk_self.py` (step 8's
deepest-SDK-frame attribution, with step 9's sites).

**What step 9 should remove, per call:**
- **9a (H10):** the client-constant execution attributes `AwsExecutionContextBuilder` resolved and put one by one
  (auth-scheme provider, endpoint provider, identity providers and their resolver, signer, signing name and region,
  checksum settings, and the client options behind them). They are now replayed from a per-client template.
- **9b (H7):** auth-scheme selection in `AuthSchemeResolutionStage`: `AuthSchemeResolver.selectAuthScheme` /
  `trySelectAuthScheme`, the merge of the pre-existing option's properties (`mergePreExistingAuthSchemeProperties`,
  `DefaultAuthSchemeOption.forEachIdentityProperty`), and the signer and identity-provider lookups. On a cache hit these
  are skipped; the identity is still resolved per call.
- **9c (H7):** the two `this::resolveAuthSchemeOptions` / `this::resolveEndpoint` lambdas each generated operation
  method allocated.
- **9d (H9):** `ApplyUserAgentStage` building the User-Agent string (its lambdas, `finalizeUserAgent`, the business
  metrics string). A per-client cache now returns the header.
- **9e (H9):** the retry-mode business metric resolved per call, and the checksum feature-ID `HashSet`.
- **9f (H9):** the `forwardExceptionTo` stage on a future that already completed, and one of two `async(...)` stages in
  `AmazonAsyncHttpClient.execute`. This applies to async only.

### CPU (`profiles-diff/frame-us.md`, `*-cpu-frame_diff.txt`)
| µs/op (cpu profile, one run per arm, inclusive) | sync get | sync put | async get | async put |
|---|---|---|---|---|
| all non-JIT/GC threads | 106.6 → 99.6 (−6.9) | 101.6 → 92.2 (−9.4) | 174.6 → 158.4 (−16.2) | 167.2 → 151.6 (−15.6) |
| **9a+9e** execution-context build (`invokeInterceptorsAndCreateExecutionContext`) | 4.7 → 3.3 (−1.4) | 5.0 → 3.1 (−1.9) | 7.8 → 3.5 (−4.4) | 7.2 → 3.2 (−4.0) |
| of which per-call constant resolution (providers, signer, signing name/region, metrics) | 0.8 → 0.5 | 1.3 → 0.4 | 2.4 → 0.5 | 2.1 → 0.5 |
| of which `ExecutionAttributes` puts directly under the builder | 1.4 → 0.9 | 1.4 → 1.0 | 2.1 → 1.0 | 1.9 → 1.1 |
| of which template replay (new: `ExecutionAttributesTemplate`, `AwsInternalClientOption`) | 0 → 0.2 | 0 → 0.2 | 0 → 0.1 | 0 → 0.0 |
| **9b** auth-scheme stage (`AuthSchemeResolutionStage.execute`) | 2.8 → 1.2 (−1.7) | 2.9 → 1.2 (−1.7) | 3.0 → 1.8 (−1.2) | 2.9 → 1.2 (−1.8) |
| `AuthSchemeResolver` selection/merge/apply and the cache, anywhere | 2.3 → 0.8 | 2.3 → 0.8 | 2.3 → 1.4 | 2.3 → 0.8 |
| identity resolution (kept per call) | 0.0 → 0.2 | 0.4 → 0.3 | 0.4 → 0.5 | 0.2 → 0.2 |
| **9c** client resolver callbacks (`resolveAuthSchemeOptions`/`resolveEndpoint`) | 1.2 → 1.4 (+0.2) | 0.9 → 1.4 (+0.5) | 1.7 → 1.5 (−0.2) | 2.0 → 1.5 (−0.5) |
| **9d** User-Agent stage (`ApplyUserAgentStage`) | 1.7 → 0.6 (−1.1) | 1.6 → 0.6 (−1.0) | 2.0 → 1.3 (−0.7) | 2.2 → 0.8 (−1.4) |
| of which the header cache (new: `UserAgentHeaderCache`) | 0 → 0.1 | 0 → 0.1 | 0 → 0.5 | 0 → 0.2 |
| **9e** `BusinessMetricsUtils` | 0.3 → 0.3 | 0.2 → 0.2 | 0.3 → 0.2 | 0.3 → 0.3 |
| **9f** `CompletableFutureUtils.forwardExceptionTo` | 0 → 0 | 0 → 0 | 0.5 → 0.4 | 0.4 → 0.4 |
| **direct saving** (9a + 9b + 9c + 9d + 9e + 9f rows) | **−4.0** | **−4.0** | **−6.6** | **−7.7** |
| S phase app CPU Δ (12 reps) | −8.02 | −5.93 | −12.20 | −14.54 |
- **The per-call work step 9 targets is gone or reduced where expected.**
  - Per-call constant resolution in the context builder falls from 0.8-2.4 to 0.4-0.5 µs/op.
    Inclusive `SdkClientConfiguration.option` (client option reads, through `AttributeMap.get`) falls from 2.1-3.1 to
    0.9-1.2 µs/op in the three cases checked (sync get, sync put, async get). Most of that is the builder's own reads (0.7-1.0 µs/op under `invokeInterceptorsAndCreateExecutionContext` in step 8, at most
    0.18 µs/op under any single builder method in step 9). The template lookup and replay cost 0.0-0.2 µs/op.
  - Auth-scheme selection falls from 2.3 to 0.8 µs/op (1.4 on async get). `DefaultAuthSchemeOption.forEachIdentityProperty`
    (0.82 µs/op on sync get, under `mergePreExistingAuthSchemeProperties` and `trySelectAuthScheme`) and
    `DefaultAuthSchemeOption.<init>` (0.33 µs/op on sync put) fall to 0. Identity resolution, which 9b keeps per call, is unchanged within a
    sample or two.
  - The User-Agent stage falls from 1.6-2.2 to 0.6-1.3 µs/op. Its lambdas (`ApplyUserAgentStage$$Lambda`, 0.30-0.39
    µs/op self) and `finalizeUserAgent` fall to 0-0.09. The new cache costs 0.1-0.5 µs/op.
- **9c, 9e and 9f do not show in CPU.** The resolver callbacks are a lambda allocation (about 16-32 B), below a CPU
  sample; their rows move by ±0.5 µs/op in both directions, which is one-run variation. `BusinessMetricsUtils` is
  0.2-0.3 µs/op in both arms. `forwardExceptionTo` stays at 0.4-0.5 µs/op on async, so the completed-future shortcut
  rarely applies on this path. The likely reason is that the CRT response future is still pending when it is
  forwarded; these profiles do not show the future's state.
- **v2-sync: the direct saving is 4.0 µs/op on both scenarios, 50% and 68% of the S change** (−8.0 and −5.9 µs). The
  one-run totals (−6.9 and −9.4) bracket the S changes. Outside the step 9 sites, the largest one-run movers are
  `Apache5SdkHttpClient.executeOpen` (−2.6 and +0.9 µs/op), `ToCopyableBuilder$$Lambda` (+0.7 and +0.9) and
  `HttpClientProtocol.lambda$responseMetadata$0` (−0.6 and −0.4). These change sign between cases or sit in code
  step 9 does not touch, so no single frame carries the remainder. JIT time did not change (see above). The remainder
  is consistent with the 2.2 KB/op less allocation (about 7-9% of the call's allocation): fewer TLAB refills, less
  zeroing and a smaller cache footprint on the application thread. These one-run profiles cannot separate that from
  noise. The S phase is the measured amount.
- **v2-async: the direct saving is 6.6 and 7.7 µs/op**, against S changes of −12.2 and −14.5 µs. The context-builder
  saving is larger on async (−4.4 and −4.0 against −1.4 and −1.9 µs/op on sync), because the builder's per-call
  resolution costs more there in step 8 (7.2-7.8 against 4.7-5.0 µs/op inclusive). The rest of the async change comes
  with fewer steady runs and different JIT time in the step 9 arm (see steady_state), so a one-run async profile
  mostly reflects JIT state, as in step 8.

### Allocation (`profiles-diff/mechanism-alloc.md`, `*-alloc_diff.txt`, `profile-categories.md`)
| B/op (alloc profile, one run per arm, inclusive) | sync get | sync put | async get | async put |
|---:|---:|---:|---:|---:|
| S phase B/op Δ (12 reps) | **−2,188** | **−2,163** | **−2,477** | **−2,467** |
| profile total Δ | −1,953 | −3,251 | −4,981 | −3,447 |
| 9a+9e execution-context build | 629 → 393 (−236) | 760 → 275 (−485) | 813 → 302 (−511) | 931 → 315 (−616) |
| 9b auth-scheme stage | 1,036 → 210 (−826) | 983 → 197 (−786) | 1,022 → 184 (−839) | 904 → 236 (−669) |
| 9c client lambda objects (`DefaultDynamoDb*Client$$Lambda` types) | 26 → 0 | 26 → 0 | 105 → 13 | 184 → 66 |
| 9d User-Agent stage | 1,429 → 629 (−800) | 1,337 → 655 (−682) | 1,324 → 511 (−813) | 1,547 → 629 (−918) |
| 9e `BusinessMetricsUtils` | 105 → 39 | 39 → 39 | 92 → 66 | 118 → 66 |
| **sum of 9a-9e rows** | **−1,927** | **−1,941** | **−2,280** | **−2,373** |
| 9f `forwardExceptionTo`, inclusive (its downstream completions included) | 0 → 0 | 0 → 0 | 1,206 → 983 (−223) | 1,114 → 721 (−393) |
- **The allocation sites match the S B/op change.** On v2-sync the 9a-9e sites account for −1,927 and −1,941 B/op,
  88% and 90% of the S change (−2,188 and −2,163). On v2-async they account for −2,280 and −2,373 B/op, 92% and 96%.
- The three largest pieces are the auth-scheme stage (−670 to −840 B/op: the selection and the merged option it builds), the User-Agent stage (−680 to −920 B/op: the header string and its builders and
  lambdas), and the context builder (−240 to −620 B/op).
- `forwardExceptionTo`'s inclusive count also contains the completion callbacks that run inside it, so its −223 and
  −393 B/op on async is an upper bound for 9f. With the 9a-9e sum it would exceed the S change, so 9f's own share is
  smaller than its row.
- The profile totals swing by more than the S change from run to run (sync put −3,251 against −2,163 in S). The S B/op
  is the measured amount; the per-site rows show where it comes from.

## Comparison with the pre-run estimates (brief)
| | estimate | measured | miss |
|---|---|---|---|
| V1 sum | 211.1 | 214.84 | +3.7 |
| step 9 v2-sync small-get / small-put | ~83 / ~78 | 81.07 / 76.37 | −1.9 / −1.6 |
| step 9 alone, v2-sync sum | ≈ −5 µs (gap −47 → −52; plan: ≈ −2/−3 µs per op) | **−13.96 µs** (−8.10%) | −9.0 (larger) |
| step 9 v2-sync gap | −52 | **−57.41** | **−5.4** |
| step 9 alone, v2-async sum | ≈ −8 µs (+79 → +71) | −26.74 µs (−8.73%) | −18.7 (larger) |
| step 9 v2-async gap | +71 | **+63.80** | **−7.2** |
- **v2-sync gap, −5.4 µs miss.** The estimate's v2-sync sum is 211.1 − 52 = 159.1 µs; measured is 157.43 µs.
  - +7.3 µs is inherited. This session's step 8 arm measures 171.39 µs against the brief's step 8 level of
    211.1 − 47 = 164.1 µs. The step 8 record explains that level (+12.3 µs inherited from steps 5-7, partly offset by
    step 8's larger gain). This session's step 8 arm is also 0.96 µs below the step 8 session's.
  - −9.0 µs because step 9 removed 14.0 µs where the brief expected about 5.
  - −3.7 µs because V1 is 3.7 µs higher than the brief assumed, which makes the gap more negative.
  - 7.3 − 9.0 − 3.7 = −5.4 µs.
- **Why step 9 alone is about 2.8× the estimate.** The plan's ≈ −2/−3 µs per op, and its note that "H10 and H7 CPU
  effects are below the floor alone", came from racecar's commits. Racecar measured them on top of its own pipeline
  changes, and there part of the per-call work was already gone (for example the dense attribute array, D2, which is out
  of scope here). On this branch the step 8 profiles show more per-call work at these sites:
  - the context builder at 4.7-5.0 µs/op on sync;
  - auth-scheme selection at 2.3 µs/op;
  - the User-Agent stage at 1.6-1.7 µs/op.

  The bundle removes 4.0 µs/op of it directly on sync, and 2.2 KB/op of allocation. The rest of the S change
  (2-4 µs/op) is consistent with that allocation cut, but these profiles cannot attribute it (see Mechanism).
- **The brief expected B/op to carry the step** ("H9 is allocation-shaped"). It did: −7.1% and −8.6% on v2-sync,
  9-24× the floors. The CPU change is beyond the floors as well.
- **v2-async gap, −7.2 µs miss:**
  - +15.3 µs is inherited. This session's step 8 arm is 305.38 µs against the brief's step 8 level of
    211.1 + 79 = 290.1 µs. The step 8 session measured the same arm at 302.11 µs, and the step 8 record explains that
    level.
  - −18.7 µs because step 9 removed 26.7 µs where about 8 was expected. On async the context builder's saving is twice
    the sync one (see Mechanism), and the step 9 arm's runs were less often steady.
  - −3.7 µs from V1.
  - 15.3 − 18.7 − 3.7 = −7.1 µs (−7.2 before rounding).

## Verdict
**Keep rule (branch README, `optimization_experiment.py verdict V1P-9`, targets `targets.json` V1P-9 = v2-sync B/op
on small-get and small-put): KEEP, suggested decision Applied (re-implemented here).** Both targets gain beyond their
floors:
- v2-sync small-get B/op: −7.1% against the 0.8% floor (12/12).
- v2-sync small-put B/op: −8.6% against the 0.4% floor (12/12).

The other conditions pass:
- no guard regresses: V1 app CPU +0.5% and +0.1% (inside 2.0% and 3.0%) and V1 B/op +0.2% and −0.1% (inside 0.5% and
  0.8%). v2-sync app CPU −8.9% and −7.1%, v2-async app CPU −7.9% and −9.5%, and v2-async B/op −6.3% and −7.8% all
  improve;
- every case has a floor. All 144 S runs are ok, and every run reports the one harness commit `2f2c5aa5fd2` (72 runs
  with `sdk_commit` `bd7dfdef09b`, 72 with `f33b439cd97`);
- the V1 control stayed inside its floors, so no rerun is called for. No lane is an outlier (`merge_lanes.py`:
  "outliers: none").

**Decision: KEEP.** No revert. The six step 9 commits `f6cfd8cf6df` … `f33b439cd97` stay on `feature/pov/v1-parity`.
- **Last kept state (for the ladder):** the step 9 jar, `jars/step9/jars/step9.jar` (`sdk.commit` `f33b439cd97`, sha256
  `f4d2aeb6…f444`, host name `e2e-f33b439cd978-f4d2aeb6df90.jar`).
- **Decision rows:** the task-local `decisions.yaml` V1P-9 row is now `Applied (re-implemented here)`, with the numbers
  and `ab_record`. `raw/decisions-before.yaml` is the file before this edit. For the branch's
  `docs/design/schema-serde/racecar-decisions.yaml` rows, see "Applied on the carrying branch".

## Arms and jars
| arm | sdk.commit | what it is | jar sha256 | host name |
|---|---|---|---|---|
| step8 | `bd7dfdef09b0ab52757ae18c49e26b52fe00a3c4` | `feature/pov/v1-parity`: step 7 + docs + H5a (8a, 8b, B1 fix); the last kept state before step 9 | `e1b9d30b02a7433706a520a858519f360bdc5916ae96f0f0ab60e2c15499416a` | `e2e-bd7dfdef09b0-e1b9d30b02a7.jar` |
| step9 | `f33b439cd9788468e4682858889052d2da988d95` | `feature/pov/v1-parity` head: step 8 + docs `6f091748459` + 9a-9f | `f4d2aeb6df90945f0764aaaa1dfac341497b0a38f494ec25c6b2fd053052f444` | `e2e-f33b439cd978-f4d2aeb6df90.jar` |
- **Step 8 jar:** the same bytes the step 8 A/B ran on (`jars/step8/jars/step8.jar`), not rebuilt. It was already on
  the host.
- **Step 9 jar:** built this session by `jars/build-step9.sh` (plan 4.1's recipe, derived from `build-step8.sh`) from
  `.worktrees/v1-parity` (clean, HEAD `f33b439cd97`), JDK 21.0.2,
  `PAIRED_AB_SDK_MODULES=':bom-internal,:codegen-maven-plugin,:dynamodb,:apache5-client,:aws-crt-client'`,
  `AWS_SDK_UA_APP_ID` unset. `paired-ab.sh --null step9=<sha> --build-only` ran `clean install -P quick -am` in a fresh
  detached worktree with its own fresh `-m2` repository. That kept `codegen-maven-plugin` in the reactor (cleaned and
  built), and DynamoDB was generated with it ("Generating DynamoDb schemas as shapeLocal and DynamoDbOperations as
  accessors"). The harness was then built against that SDK. BUILD SUCCESS, 50.6 s. The jar is kept for the ladder at
  `jars/step9/jars/step9.jar`. The build worktree and its `-m2` were removed after the checks passed.
- **Harness:** both jars have `git.commit=2f2c5aa5fd2d7a109a69700f1e586ec2825940ed` (the shared V1 harness commit, the
  same for steps 0-9; still the last commit touching `test/standalone-e2e-benchmarks` on the branch) and
  `git.dirty.files=0`. All 144 runs reported harness commit `2f2c5aa5fd2`.
- **Provenance before deploy** (`jars/step9/provenance-check.txt`):
  - `jars/check-provenance.sh step9`: `sdk.commit`, sha256 and `phase=step9` as in the table. Present: 82 `codecs/`
    entries, `FastV4HeaderSigner`, `CrtRequestAdapter$CrtHeaderArrayBuilder`, the V1 client, step 7's `PipelineCache`,
    step 8's `SdkInternalClientOption` and `DeclaredInterceptorHooks`, and the step 9 classes
    `core/internal/interceptor/ExecutionAttributesTemplate`, `core/internal/http/auth/AuthSchemeResolutionCache`
    (+ 2 inner classes) and `core/internal/useragent/UserAgentHeaderCache` (+ 3 inner classes).
  - `jars/step9/jar-diff-vs-step8.txt` (entry-by-entry CRC): 0 entries removed, 11 added and 22 changed. Every changed
    class is in a file that `git diff 6f091748459 f33b439cd97` touches, or is generated from the changed codegen:
    `AwsDefaultClientBuilder`, `AwsExecutionContextBuilder`, `AwsInternalClientOption`, `AuthSchemeResolver` (+ 2),
    `AmazonAsyncHttpClient` (+ 2), `HttpClientDependencies` (+ builder), `ApplyUserAgentStage`,
    `AuthSchemeResolutionStage`, `HttpChecksumStage` (+ 1), `BusinessMetricsUtils` (+ 1), `CompletableFutureUtils`, and
    the four generated DynamoDB and DynamoDB Streams sync and async clients.
  - **Stale-codegen check (9c changes generated code):** `javap -p` on the jar's `DefaultDynamoDbClient` and
    `DefaultDynamoDbAsyncClient` shows the two new fields `private final AuthSchemeOptionsResolver
    authSchemeOptionsResolver` and `private final EndpointResolver endpointResolver`. The in-reactor plugin therefore
    generated the step 9 code, not a stale `~/.m2` copy.
  - Local smoke (`jars/step9/smoke.txt`): v1, v2-sync and v2-async on small-get, small-put and batch-get. All 9 runs
    exit 0 and print a RESULT line, with no exceptions in the logs. Pipelines: `V1`, `SYNC SCHEMA` (apache5) and
    `ASYNC SCHEMA` (crt).
  - On the host, the sha256 and `benchmark-provenance.properties` of both jars were checked again before the session
    (`raw/host-provenance.txt`; no java process, 0 GiB used), and the session printed both jars' properties at start
    (`raw/session-log.txt`).
  - Run pipelines: `schema` + `v1` in both arms.

## Settings and session
- **Phase S:** each lane ran `paired-ab.sh --jar step8=... --jar step9=...` with clients v1, v2-sync and v2-async,
  scenarios small-get and small-put, 200,000 iterations and 30,000 warmup, 2 reps per lane with the arm order reversed
  on the even rep, concurrency 1, the lane's pins and port, and client and server JVM
  `-Xms2g -Xmx2g -XX:+AlwaysPreTouch -XX:ParallelGCThreads=4 -XX:CICompilerCount=4`. 144/144 runs ok. The 6 lanes were
  merged with `tools/merge_lanes.py --null runs/null/null-merged.json`, which found no outlier lane
  (`raw/step9/merged-S/lanes.md`).
- **Phase P:** as described under Mechanism. `jfrconv` ran on CPUs 48-63 after all profile runs. There was no phase M
  or B: the plan runs M only for step 6 and the null, and B only for step 4 and the null.
- **Host:** Corretto 25.0.5.1 on c6g.metal `i-0f22f0c3252d27c55` (Neoverse-N1, 64 cores).
- **Session `step9-20261201-234300`** (`sessions/step9.sh`, derived from `sessions/step8.sh` with the arms changed):
  23:43:15Z to 00:07:08Z. Phase S took 20.8 min (to 00:04:04Z) and phase P 3.0 min (to 00:07:06Z). Every lane exited
  0, and `EXPERIMENT_EXIT=0`.
- **During the session:**
  - The session held `~/bench.lock`. No other java process ran: none before the start (`raw/host-provenance.txt`) and
    none after the end (`raw/host-after-session.txt`).
  - I polled only with `e2e-remote.sh wait` and did nothing else on the host.
  - Memory peaked at 26.2 GiB of java RSS across 12 JVMs (`raw/step9/mem.log`), 21% of the host's 125 GiB. `free -g`
    showed 0 GiB used before and after.
- **Host access:** the host sits in a private subnet with no public IP (`describe-instances` showed `PublicIpAddress`
  None while running). VPC Block Public Access is `block-ingress` (checked this session), and SSH is tunneled through
  SSM (`ACCESS.md`).
  - The security group `sg-099d1992a25266d3d` had **no** inbound rules before and after the session
    (`raw/sg-before.json`, `raw/sg-after.json`). Egress is tcp/443 only.
  - There was no older IP rule to remove. I did not add a /32 SSH rule for the caller's IP. With no public IP and BPA
    blocking ingress, nothing could reach such a rule, and SSM needs no inbound rule. This keeps the group closed, the
    same choice as the earlier records.
  - Lifecycle: `host.sh up` (NAT `nat-0bf88aa6a1552f103`, EIP `eipalloc-02c78de5ccfe2233f`; `host-up.log`), then
    `host.sh down` (`host-down.log`). See "Host stopped" below.

## Files (this directory)
- `tables.md`: `tools/step_table.py` output for S (every metric, floors, per-rep app CPU, steady-only means, gap and
  impact).
- `verdict.md`: `optimization_experiment.py verdict V1P-9 --null runs/null/null-merged.json --ab
  raw/ab-feature-candidate.json --targets targets.json --yaml decisions.yaml` (KEEP).
- `raw/ab-feature-candidate.json`: the merged S paired-ab.json with arms relabelled `feature`/`candidate`
  (`tools/relabel_arms.py`). `raw/decisions-before.yaml` is the task-local decisions file before this step's edit.
- `raw/step9/S/lane<L>/<run>/`: `paired-ab.json`, `params.tsv`, `arms.tsv`, `runs.tsv`, `logs/`, `summary.md` per lane.
  `raw/step9/merged-S/{paired-ab.json,lanes.md}` is the lane merge.
- `raw/step9/P/`: the profiles (`step8/`, `step9/`: `.jfr`, `.collapsed`, `.log`), `results.csv` (the four lane CSVs
  concatenated) and `lane<L>.log`. `raw/profiles/{alloc,cpu}/` is the split by `tools/split_profiles.py`.
- `profiles-diff/`: `frame_us.sh` → `frame-us.md` (cpu) and `mechanism-alloc.md` (alloc), from `tools/frame_us.py`
  and `sdk_self.py`. Also `*-cpu-frame_diff.txt`, `*-alloc_diff.txt`, and `run_stats.py` → `run-stats.md` (JIT, GC,
  p50/p99 per arm and the commits every run reports). `profile-categories.md` is `e2e_profile_categories.py --arms
  step8,step9` on the alloc and cpu splits.
- `raw/step9/sessions/step9-20261201-234300/`: `session.sh`, `session.log`, `state` and the repo snapshot. Also in
  `raw/`: `step9/{host-info,host-before,host-after}.txt`, `step9/mem.log`, `session-log.txt`, `host-provenance.txt`
  (from `host-check.sh`), `host-after-session.txt`, `sg-before.json` and `sg-after.json`. In this directory:
  `host-up.log`, `host-down.log`, and the code review `review.md` / `review.json`.
- To regenerate: `python3 tools/step_table.py steps/step9/raw/step9/merged-S/paired-ab.json
  steps/null/raw/null-lanes6/merged/paired-ab.json` and `bash steps/step9/profiles-diff/frame_us.sh`.

## Applied on the carrying branch
After the KEEP, plan 5.4's "Apply the decision by hand" ran for this step on top of `f33b439cd97`. This record was
copied to `docs/design/schema-serde/optimizations/V1P-step9.md`. In `docs/design/schema-serde/racecar-decisions.yaml`
the `H7`, `H9` and `H10` rows become `Applied (re-implemented here)`. Each row gets:
- the bundle's measured numbers in `reason`, with the profile evidence for its own sites;
- `classes` (H7: `AuthSchemeResolutionCache`, `AuthSchemeResolver`; H9: `UserAgentHeaderCache`, `BusinessMetricsUtils`,
  `CompletableFutureUtils`; H10: `ExecutionAttributesTemplate`, `AwsExecutionContextBuilder`);
- `applied_in_phase: 5`, `ab_record: "optimizations/V1P-step9.md"`, and a note that the three rows were measured
  together.

Their `d6_decision` keys are dropped, as on the H11 row in step 7. `racecar-decisions.md` was regenerated with
`racecar_decisions.py`. No other row changed. The commit is docs only, so the branch code still equals the step 9
jar's `sdk.commit` (`f33b439cd97`). It is not pushed.

## Host stopped
`host.sh down` stopped the instance (never terminated), and `describe-instances` reports `stopped`. The script deleted
NAT `nat-0bf88aa6a1552f103` and released EIP `eipalloc-02c78de5ccfe2233f` (`host-down.log`). Afterwards no NAT gateway
(pending, available or deleting) remained in the VPC, the account had no EIP in us-east-1, and the security group still
had no inbound rules (`raw/sg-after.json`).
