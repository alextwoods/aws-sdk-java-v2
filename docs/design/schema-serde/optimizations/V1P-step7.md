# Step 7 record: H11 stage graph built once per client configuration, against step 5
This record covers a paired A/B of the step 5 jar (`3a2aefbe1f0`, the last kept state per `steps/step6/record.md`)
against the step 7 jar (carrying branch `feature/pov/v1-parity` head `648ff4872ba`). That head is step 5, plus the step 5
docs commit `804725d3f81`, the step 6 revert `8972f8a95f5`, the step 6 docs commit `90b96d8d1a3`, and the H11 commit
`648ff4872ba` `perf(sdk-core): build stage graph once per config`. The code difference between the arms is therefore
H11 alone (`git diff 3a2aefbe1f0 648ff4872ba` touches sdk-core main code only, besides docs and tests). V1 ran in both
jars as the control. The roadmap numbers come from the ladder session; the numbers here are per-step evidence.

**Layout: 6 concurrent pinned lanes, 2 reps per lane, 12 reps per arm** (plan 5.2a and the AMENDMENT of 2026-11-30, the
layout of steps 3-6). Lane L pins its mock server to cores `8L..8L+3` and its client JVM to `8L+4..8L+7`, port
`19080+L`; cores 48-63 stay idle. The floors are the **6-lane floors** from `runs/null/null-merged.json`
(`steps/null/raw/null-lanes6`), not the serial floors in `steps/null/record.md`.

**Verdict: KEEP.** The keep rule (`optimization_experiment.py verdict V1P-7`, `verdict.md`; targets are v2-sync app CPU
only, plan AMENDMENT 2026-12-01) found both targets beyond their floors:
- v2-sync small-get fell −10.57% against a 1.79% floor (12/12 wins).
- v2-sync small-put fell −11.11% against a 3.00% floor (12/12 wins).

The guards passed. v2-async fell −2.82% (inside its 3.22% floor, 9/12) and −3.87% (beyond its 3.84% floor, 11/12). B/op
fell beyond the floor on every V2 cell (12/12 each). The V1 control stayed inside its floors, and no lane was an
outlier. Nothing was reverted. **The step 7 jar (`jars/step7/jars/step7.jar`, `648ff4872ba`) is the baseline for
step 8.**

## Result (application-thread CPU per op, mean of 12 reps per arm)
| scenario | client | step 5 µs/op | step 7 µs/op | Δ µs | Δ | floor (6 lanes) | beyond floor by | wins (step 7 lower)/N | spread |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| small-get | V1 | 117.23 | 117.12 | −0.11 | −0.09% | 1.96% | (inside) | 7/12 | ±1.15% |
| small-get | **v2-sync** | 102.49 | 91.63 | −10.86 | **−10.57%** | 1.79% | 8.78 pp | **12/12** | ±3.75% |
| small-get | v2-async | 162.37 | 157.68 | −4.69 | −2.82% | 3.22% | (inside) | 9/12 | ±3.66% |
| small-put | V1 | 99.10 | 98.52 | −0.58 | −0.55% | 3.03% | (inside) | 9/12 | ±2.29% |
| small-put | **v2-sync** | 98.08 | 87.14 | −10.94 | **−11.11%** | 3.00% | 8.11 pp | **12/12** | ±3.65% |
| small-put | v2-async | 162.19 | 155.87 | −6.32 | **−3.87%** | 3.84% | 0.03 pp | 11/12 | ±2.06% |

Δ is the mean of the per-rep paired ratios minus 1. The floor is `max(|ratio − 1|, spread)` from the 6-lane null.
- **v2-sync (the gate):** −10.6% and −11.1%, both at 12/12. Impact on the small-get + small-put sum: **−10.87%**
  (paired per rep, ±2.32%, 12/12), 200.57 → 178.77 µs, which is −21.8 µs. Every rep pair clears the floor on its own:
  the weakest small-get pair is −4.4% (r6) and the weakest small-put pair is −5.3% (r1). Every lane fell. Lane ratios
  are 0.873-0.913 on small-get and 0.845-0.918 on small-put (`raw/step7/merged-S/lanes.md`).
- **v2-async (guard):** −2.8% and −3.9%, 9/12 and 11/12. Impact on the sum: **−3.39%** (±1.56%, **12/12**),
  324.56 → 313.55 µs, which is −11.0 µs. The small-put cell clears its floor by 0.03 pp. Under the amended rule
  v2-async does not decide the verdict, and it does not regress.
- **V1 control:** −0.1% and −0.6%, inside its floors, 7/12 and 9/12 wins. V1 impact on the sum is −0.31% (±1.25%,
  8/12). V1 did not move beyond its floor, so plan 5.4's rerun condition does not apply.
- **A/B spreads against the floor:** both v2-sync cells are wider than their null floors: small-get ±3.75% against
  1.79%, and small-put ±3.65% against 3.00%. v2-async small-get is also wider (±3.66% against 3.22%). The other three
  cells are inside. The wider v2-sync spread comes from the step 7 arm: its per-rep values range 85.2-97.3 µs on
  small-get, against 98.8-106.4 for step 5. It does not affect the verdict, because every single pair clears the floor.

### Ops per application-CPU-second (1e6 / µs)
| client | small-get step 5 → step 7 | small-put step 5 → step 7 |
|---|---|---|
| V1 | 8,530 → 8,538 | 10,091 → 10,150 |
| v2-sync | 9,757 → **10,913** | 10,196 → **11,476** |
| v2-async | 6,159 → 6,342 | 6,166 → **6,416** |

### Remaining gap (V1 = mean of all 24 V1 runs per scenario: 117.17 + 98.81 = 215.99 µs)
| arm | client | small-get | small-put | sum | remaining gap | gap vs same-jar V1 |
|---|---|---:|---:|---:|---:|---:|
| step 5 (previous kept state) | v2-sync | 102.49 | 98.08 | 200.57 | −15.42 µs | −15.77 |
| **step 7 (kept)** | v2-sync | 91.63 | 87.14 | 178.77 | **−37.21 µs** | −36.87 |
| step 5 (previous kept state) | v2-async | 162.37 | 162.19 | 324.56 | +108.57 µs | +108.22 |
| **step 7 (kept)** | v2-async | 157.68 | 155.87 | 313.55 | **+97.56 µs** | +97.91 |
- **After step 7 the remaining gap is v2-sync −37.2 µs and v2-async +97.6 µs.**
- v2-sync is 17.2% below V1 on the sum. Small-get is 25.5 µs below V1 (91.63 against 117.17), and small-put is
  11.7 µs below (87.14 against 98.81).
- This session's step 5 arm matches the step 6 session's step 5 arm. v2-sync measured 200.57 µs here against 200.78
  there, v2-async 324.56 against 329.05, and V1 215.99 against 216.36.

## Other metrics (paired, step 7 vs step 5; floors from the 6-lane null)
| scenario | client | whole-process CPU µs/op (Δ, floor) | B/op (Δ, floor, wins) | mean latency µs (Δ, floor) |
|---|---|---|---|---|
| small-get | V1 | 118.82 → 118.72 (−0.07%, 1.96%) | 40,514 → 40,389 (−0.31%, 0.54%, 8/12) | 159.20 → 158.95 (−0.14%, 1.44%) |
| small-get | v2-sync | 103.39 → 92.48 (**−10.53%**, 1.83%) | 32,551 → 30,916 (**−5.01%**, 0.81%, 12/12) | 145.23 → 134.76 (**−7.19%**, 1.31%) |
| small-get | v2-async | 167.42 → 162.42 (−2.94%, 3.89%) | 40,752 → 39,403 (**−3.31%**, 0.21%, 12/12) | 184.73 → 179.51 (**−2.79%**, 2.61%) |
| small-put | V1 | 100.48 → 99.92 (−0.53%, 3.06%) | 37,014 → 37,030 (+0.04%, 0.76%, 5/12) | 141.09 → 140.66 (−0.29%, 2.55%) |
| small-put | v2-sync | 98.86 → 87.89 (**−11.06%**, 2.98%) | 27,093 → 25,268 (**−6.73%**, 0.36%, 12/12) | 141.15 → 130.93 (**−7.20%**, 2.42%) |
| small-put | v2-async | 166.56 → 160.15 (**−3.82%**, 3.64%) | 33,034 → 31,820 (**−3.67%**, 0.21%, 12/12) | 184.38 → 178.10 (**−3.39%**, 2.98%) |
- **Whole-process CPU** (JIT, GC and VM threads included) tracks application CPU within 0.15 points on every cell.
- **Allocation** falls by 1,634 and 1,825 B/op on v2-sync and by 1,349 and 1,214 B/op on v2-async, at 12/12 on every V2
  cell. V1 is flat.
- **Latency:** v2-sync is −7.2% on both scenarios (12/12), and v2-async is −2.8% and −3.4%, all beyond their floors.
  V1 is flat. The latency change on v2-sync (−10.5 and −10.2 µs) is close to the CPU change (−10.9 µs), as expected at
  concurrency 1.
- **JIT and GC per run** did not move on v2-sync. JIT time was 40.2 → 38.5 ms on small-get and 42.3 → 43.1 ms on
  small-put; GC time was 43.8 → 40.7 ms and 36.1 → 34.5 ms (4-5 collections per run in both arms). On v2-async, JIT time
  fell from 825 to 782 ms (small-get) and from 735 to 721 ms (small-put).

## steady_state and latency
| scenario | client | runs | steady_state=false |
|---|---|---:|---|
| small-get, small-put | V1, v2-sync | 24 each | none |
| small-get | v2-async | 24 | step 5 reps 3, 5, 6, 7, 10, 11; step 7 reps 1, 2, 3, 4, 6, 8, 9, 10, 11, 12 |
| small-put | v2-async | 24 | step 5 reps 2, 3, 6, 8, 10, 11, 12; step 7 reps 2, 3, 4, 5, 7, 8, 9, 10, 12 |
- V1 and v2-sync were at steady state in every run, so the gate cells are not affected.
- v2-async was often not steady, and less often in the step 7 arm: 2 of 12 small-get runs and 3 of 12 small-put runs
  were steady, against 6 and 5 for step 5. Steady runs only (app CPU / latency µs): small-get step 5 (6 runs)
  164.13 / 186.68 against step 7 (2 runs) 160.85 / 181.20, which is −2.0% / −2.9%; small-put step 5 (5 runs)
  164.10 / 186.22 against step 7 (3 runs) 155.30 / 177.63, which is −5.4% / −4.6%. These agree in direction with the
  all-run means (−2.8% and −3.9% app CPU; −2.8% and −3.4% latency over all runs). The steady samples are too small to
  give their own floor.

## Mechanism (equal-op profiles)
**Method.** As in step 6: each (client, scenario) case ran in its own lane (lanes 0-3, the S-phase pins, ports and
TUNE). Both arms of a case ran back to back in that lane, with the arm order alternated by lane and mode and
`--warmup-mode fixed`: alloc 35,000 + 5,000 ops; cpu 300,000 + 30,000 ops, 10 ms interval. Values are per op over
warmup + measured ops, from the whole client JVM with JIT/GC/VM threads excluded. A single profile per arm has no floor:
it shows where the cost moved, and the S phase measures how much. Data: `raw/step7/P/results.csv`; scripts
`profiles-diff/frame_us.sh` (inclusive frame groups with `tools/frame_us.py`, plus `profiles-diff/sdk_self.py`, the
deepest-SDK-frame attribution from step 6 with H11's construction frames) and `profiles-diff/call_split.py`.

**What H11 should remove.** Before H11, every call ran `RequestPipelineBuilder.first(...).then(...)...wrappedWith(...)
.build(dependencies)` again: about 29 `first`/`then`/`wrappedWith` steps for sync and 22 for async. Each step allocates
a builder and a lambda, and `build` then calls every stage constructor (several read client options from
`AttributeMap`) and wraps the stages in `ComposingRequestPipelineStage` nodes. The call also copied
`HttpClientDependencies` and made a new `java.util.Random` in `ApplyTransactionIdStage`. With H11 all of this runs once
per client configuration, and a call only looks up the cached graph.

### CPU (`profiles-diff/frame-us.md`, `call-split.md`, `frame-us-extra.md`, `*-cpu-frame_diff.txt`)
| µs/op (cpu profile, one run per arm) | sync get | sync put | async get | async put |
|---|---|---|---|---|
| all non-JIT/GC threads | 129.2 → 117.2 (−12.0) | 123.1 → 107.4 (−15.7) | 185.6 → 182.9 (−2.7) | 178.7 → 175.3 (−3.4) |
| **graph assembly and build, inclusive** | **6.3 → 0.0** | **5.7 → 0.0** | **4.4 → 0.0** | **4.9 → 0.1** |
| of which option reads inside construction | 0.6 → 0 | 0.6 → 0 | 0.9 → 0 | 1.1 → 0 |
| construction methods, deepest SDK frame (sum) | 4.18 → 0.09 | 3.85 → 0.06 | 2.67 → 0.15 | 2.82 → 0.24 |
| cache lookup (`PipelineCache`, `SingleEntryIdentityCache`) | 0 → 0.0 | 0 → 0.0 | 0 → 0.1 | 0 → 0.1 |
| running the stages (`ComposingRequestPipelineStage.execute`, inclusive) | 102.8 → 99.3 | 94.7 → 87.1 | 46.2 → 49.1 | 46.7 → 48.2 |
| rest of the call (handler, interceptors before the pipeline, harness) | 19.8 → 17.6 | 22.2 → 20.2 | 134.8 → 133.5 | 126.9 → 126.8 |
| all `AttributeMap.get` in the call, inclusive | 3.4 → 2.5 | 3.8 → 2.4 | 3.7 → 3.7 | 4.3 → 2.5 |
| `pipeline-framework` category (all threads) | 33.4 → 24.8 | 30.7 → 25.9 | 38.6 → 33.3 | 35.6 → 33.2 |
| S phase app CPU Δ (12 reps) | −10.86 | −10.94 | −4.69 | −6.32 |
- **The construction is gone where H11 says it should be.** Graph assembly and build falls from 4.4-6.3 µs/op to 0 on
  all four cases. Every construction method found by the deepest-SDK-frame attribution falls to 0: the `then`,
  `wrappedWith` and `build` lambdas, `RequestPipelineBuilder.<init>`, the stage constructors, `HttpClientDependencies`
  and its builder, and `ApplyTransactionIdStage.<init>`. So does the `RequestExecutionBuilderImpl` lambda that ran the
  build (1.36 and 1.15 µs/op deepest-frame on sync). The 0.06-0.24 µs left is per-call helper objects that stages
  create while they run, such as `MakeHttpRequestStage$TrackingContentStreamProvider` and
  `MakeAsyncHttpRequestStage$BodyCompletionTrackingResponseHandler`, which H11 does not touch. The cache lookup costs
  at most 0.1 µs/op.
- **v2-sync: the removed construction is 5.7-6.3 µs/op, about 55% of the S change** (−10.9 µs on both scenarios). The
  rest shows up as a broad reduction across the call. In these one-run profiles, running the stages costs 3.5 and
  7.6 µs/op less, and the rest of the call costs 2.2 and 2.0 µs/op less. `AttributeMap.get` across the whole call falls
  by 0.8 and 1.5 µs/op, of which 0.6 is the option reads inside construction. No single frame outside construction
  carries the remainder. The largest movers are spread across unrelated frames, for example
  `Apache5SdkHttpClient.executeOpen` −7.6 µs on small-put but +0.2 on small-get, which is the usual one-run swing. JIT
  and GC per run did not change (see above), so the collector does not explain it. Racecar's H11 record found the same
  pattern (1.6 µs of construction against a 3.9-5.0 µs paired change) and attributed the remainder to second-order
  effects: about 2 KB/op less allocation means less TLAB and cache churn, and one long-lived graph means stable
  receivers and warm fields at every `execute` call site. These profiles can show only that the remainder is spread
  across the call, not which of these effects causes it.
- **v2-async: the removed construction is 4.4-4.9 µs/op**, about as large as the S change (−4.7 and −6.3 µs). In
  the one-run profiles, running the stages costs 2.9 and 1.5 µs/op more, so the profile totals (−2.7, −3.4) are
  smaller than the S change. With 2-3 of 12 v2-async runs steady per step 7 cell, a one-run async profile mostly
  reflects JIT state. The S phase is the measured amount.

### Allocation (`profiles-diff/mechanism-alloc.md`, `call-split.md`, `*-alloc_diff.txt`, `profile-categories.md`)
| B/op (alloc profile, one run per arm) | sync get | sync put | async get | async put |
|---:|---:|---:|---:|---:|
| S phase B/op Δ (12 reps) | −1,634 | −1,825 | −1,349 | −1,214 |
| profile total Δ | −2,884 | −1,455 | −2,281 | +184 |
| graph assembly and build, inclusive | 2,386 → 26 | 2,084 → 39 | 1,770 → 0 | 1,494 → 0 |
| per-call `HttpClientDependencies` copy | 26 → 0 | 52 → 0 | 79 → 0 | 92 → 0 |
| per-call `java.util.Random` (`ApplyTransactionIdStage`) | 52 → 0 | 13 → 0 | 52 → 0 | 92 → 0 |
| cache lookup (one-time first build, amortized over 40,000 ops) | 0 → 144 | 0 → 105 | 0 → 26 | 0 → 13 |
| `pipeline-framework` category | 10,460 → 8,480 | 9,765 → 8,258 | 11,220 → 9,450 | 10,604 → 10,171 |
- The graph's allocation, 1.5-2.4 KB/op, falls to about 0 in every case. That is somewhat more than the S drop (1.2-1.8 KB/op). Alloc
  samples here are coarse, at about 13 B/op per sample, and the profile totals swing by ±1,000 B/op from run to run
  (async put +184 against −1,214 in S). The S B/op (12/12 lower on every V2 cell) is the measured amount.
- The cache-lookup allocation in the step 7 profiles is the first call's graph build, under
  `MethodHandleNatives.linkCallSite`, `ClassLoader.loadClass` and `RequestPipelineBuilder.build`. It happens once per
  client and shows up here only because a profile covers 40,000 ops including warmup. No per-call allocation appears
  under `PipelineCache` or `SingleEntryIdentityCache` beyond one 13 B/op sample (`PipelineCache$$Lambda`, the
  `this::build` method reference).

## Comparison with the pre-run estimates (brief)
| | estimate | measured | miss |
|---|---|---|---|
| V1 sum | 211.1 | 215.99 | +4.9 |
| step 7 v2-sync small-get / small-put | ~87 / ~83 | 91.63 / 87.14 | +4.6 / +4.1 |
| step 7 alone, v2-sync sum | ≈ −7 µs (gap −35 → −42; plan: ≈ −4/−5 µs per op) | **−21.80 µs** (−10.87%) | −14.8 (larger) |
| step 7 v2-sync gap | −42 | **−37.21** | **+4.8** |
| step 7 alone, v2-async sum | ≈ −5 µs (+91 → +86) | −11.01 µs (−3.39%) | −6.0 (larger) |
| step 7 v2-async gap | +86 | **+97.56** | **+11.6** |
- **v2-sync gap, +4.8 µs miss.** The estimate's v2-sync sum is 211.1 − 42 = 169.1 µs; measured is 178.77 µs.
  - +17.5 µs is inherited. The step 5 arm measures 200.57 µs here against the brief's step 5 level of
    211.1 − 28 = 183.1 µs. The step 5 record explains that miss: stock master costs more than assumed, serde gained
    less, and H4 removed less than racecar did.
  - +7.0 µs because step 6 was reverted, while the estimate's path assumed its ≈ −7 µs.
  - −14.8 µs because step 7 removed 21.8 µs where the brief expected about 7.
  - −4.9 µs because V1 is 4.9 µs higher than the brief assumed, which makes the gap more negative.
  - 17.5 + 7.0 − 14.8 − 4.9 = 4.8 µs.
- **Why step 7 alone is three times the estimate on v2-sync.** The estimate came from racecar's paired H11 result
  (−5.0 and −3.9 µs on v2-sync), which racecar built on its own straight-line pipeline. There the per-call graph was
  about 15 objects: 1.57 µs/op and about 1 KB/op of construction. The stock `RequestPipelineBuilder` graph is much
  larger. It has about 29 builder steps on sync, each with its own builder, lambda and composing wrapper, plus the
  dependencies copy and a new `Random`. That is 5.7-6.3 µs/op and 2.1-2.4 KB/op in these profiles, about four times
  racecar's. Removing a larger graph removes more directly (about 6 µs) and more second-order cost (about 5 µs). The
  total change is about 1.8× the direct part here, against 2.5-3.2× in racecar (3.9-5.0 µs against 1.57). Racecar's record already
  showed the paired result larger than the construction cost. The estimate used racecar's paired number without
  scaling it to the stock graph's size.
- **v2-async gap, +11.6 µs miss:**
  - +13.5 µs is inherited. The step 5 arm is 324.56 µs here against the brief's step 5 level of 311.1 µs (gap +100).
  - +9.0 µs because step 6 (≈ −9 µs expected) was reverted.
  - −6.0 µs because step 7 removed 11.0 µs where about 5 was expected. The cause is the same as on sync: the stock async
    graph's construction is 4.4-4.9 µs/op, against racecar's 2.26.
  - −4.9 µs from V1.
  - 13.5 + 9.0 − 6.0 − 4.9 = 11.6 µs.

## Verdict
**Keep rule (branch README, `optimization_experiment.py verdict V1P-7`, targets `targets.json` V1P-7 = v2-sync app CPU
on small-get and small-put): KEEP, suggested decision Applied (re-implemented here).** Both targets gain beyond their
floors:
- v2-sync small-get: −10.6% against the 1.8% floor (12/12).
- v2-sync small-put: −11.1% against the 3.0% floor (12/12).

The other conditions pass:
- no guard regresses: V1 app CPU −0.1% and −0.6%, v2-async app CPU −2.8% and −3.9%, and every B/op guard falls (V2) or
  is flat (V1);
- every case has a floor, all 144 S runs are ok, and every run reports the one harness commit `2f2c5aa5fd2` (72 runs
  with `sdk_commit` `3a2aefbe1f0`, 72 with `648ff4872ba`);
- the V1 control stayed inside its floors, so no rerun is called for.

**Decision: KEEP.** No revert. `648ff4872ba` stays on `feature/pov/v1-parity`.
- **Baseline for step 8:** the step 7 jar, `jars/step7/jars/step7.jar` (`sdk.commit` `648ff4872ba`, sha256
  `28bc453f…6a34`, host name `e2e-648ff4872ba0-28bc453f418e.jar`).
- **Decision rows:**
  - Task-local `decisions.yaml` V1P-7 is now `Applied (re-implemented here)`, with the numbers and `ab_record`.
  - In the branch's `docs/design/schema-serde/racecar-decisions.yaml`, the `H11` row was updated by hand per the README
    (see "Applied on the carrying branch").
- **Open item from the code review, not changed here:** after eight consecutive misses, the eight-miss guard in
  `SingleEntryIdentityCache` stops storing entries. If a client then goes back to plugin-free requests, it rebuilds
  the graph on every call. That is the per-call cost measured in the step 5 arm, about 11 µs/op on v2-sync. Nothing in
  this benchmark sends plugin requests, so the measurement does not exercise the guard. The plan and racecar specify
  it, and steps 9b and 9d reuse the class. Whether to drop the guard or let it retry is a decision for the user
  (`steps/step7/review.md`).

## Arms and jars
| arm | sdk.commit | what it is | jar sha256 | host name |
|---|---|---|---|---|
| step5 | `3a2aefbe1f06107e57365caa13a70a40925ec524` | `feature/pov/v1-parity`: step 4 + 5a + 5b + 5c (last kept state before step 7) | `c2de3693241cbc983191da6081bf2d58b3ee1c406d206bf0a60b91ebbdb9f658` | `e2e-3a2aefbe1f06-c2de3693241c.jar` |
| step7 | `648ff4872ba0567b86d787c9ca5c69708b86073d` | `feature/pov/v1-parity` head: step 5 + docs `804725d3f81` + revert `8972f8a95f5` + docs `90b96d8d1a3` + H11 `648ff4872ba` | `28bc453f418e5bcb827996a16794752c0407e52bf9d0c7b00ff491295ca06a34` | `e2e-648ff4872ba0-28bc453f418e.jar` |
- **Step 5 jar:** the same bytes the step 5 and step 6 A/Bs ran on (`jars/step5/jars/step5.jar`), not rebuilt. It was
  already on the host.
- **Step 7 jar:** built this session by `jars/build-step7.sh` (plan 4.1's recipe) from `.worktrees/v1-parity` (clean,
  HEAD `648ff4872ba`), JDK 21.0.2, `PAIRED_AB_SDK_MODULES=':bom-internal,:codegen-maven-plugin,:dynamodb,:apache5-client,:aws-crt-client'`,
  `AWS_SDK_UA_APP_ID` unset. `paired-ab.sh --null step7=<sha> --build-only` ran `clean install -P quick -am` in a fresh
  detached worktree with its own fresh `-m2` repository. That kept `codegen-maven-plugin` in the reactor, cleaned and
  built, and generated DynamoDB with it ("Generating DynamoDb schemas as shapeLocal"). The harness was then built
  against that SDK. BUILD SUCCESS, 39.9 s. Kept for the ladder at `jars/step7/jars/step7.jar`. The build worktree and
  its `-m2` were removed after the checks passed.
- **Harness:** both jars have `git.commit=2f2c5aa5fd2d7a109a69700f1e586ec2825940ed` (the shared V1 harness commit, the
  same for steps 0-7) and `git.dirty.files=0`. All 144 runs reported harness commit `2f2c5aa5fd2`.
- **Provenance before deploy** (`jars/step7/provenance.md`):
  - `jars/check-provenance.sh step7`: `sdk.commit`, sha256 and `phase=step7` as in the table. Present: 82 `codecs/`
    entries, `FastV4HeaderSigner`, `CrtRequestAdapter$CrtHeaderArrayBuilder`, the V1 client, and the step 7 classes
    `core/internal/http/PipelineCache.class` and `core/internal/util/SingleEntryIdentityCache.class` (+ 2 inner classes).
  - `jars/step7/jar-diff-vs-step5.txt` (entry-by-entry CRC): 2 entries removed (`AmazonSyncHttpClient$1` and
    `AmazonAsyncHttpClient$1`), 4 added (`PipelineCache` and the 3 `SingleEntryIdentityCache` classes), and 14 changed,
    all sdk-core classes that `648ff4872ba` touches. No generated client, model, Apache 5 or CRT class changed, so the
    stale-codegen-plugin gotcha cannot affect this comparison.
  - Local smoke (`jars/step7/smoke.txt`): v1, v2-sync and v2-async on small-get, small-put and batch-get. All 9 runs
    exit 0 and print a RESULT line, with no exceptions. Pipelines: `V1`, `SYNC SCHEMA` (apache5), `ASYNC SCHEMA` (crt).
  - On the host, the sha256 and `benchmark-provenance.properties` of both jars were checked again before the session
    (`raw/host-provenance.txt`), and the session printed both jars' properties at start (`raw/session-log.txt`).
  - Run pipelines: `schema` + `v1` in both arms.

## Settings and session
- **Phase S:** each lane ran `paired-ab.sh --jar step5=... --jar step7=...` with clients v1, v2-sync and v2-async,
  scenarios small-get and small-put, 200,000 iterations and 30,000 warmup, 2 reps per lane with the arm order reversed
  on the even rep, concurrency 1, the lane's pins and port, and client and server JVM
  `-Xms2g -Xmx2g -XX:+AlwaysPreTouch -XX:ParallelGCThreads=4 -XX:CICompilerCount=4`. 144/144 runs ok. The 6 lanes were
  merged with `tools/merge_lanes.py --null runs/null/null-merged.json`. It found no outlier lane
  (`raw/step7/merged-S/lanes.md`).
- **Phase P:** as described under Mechanism. `jfrconv` ran on CPUs 48-63 after all profile runs. There was no phase M:
  the plan runs it only for step 6 and the null.
- **Host:** Corretto 25.0.5.1 on c6g.metal `i-0f22f0c3252d27c55` (Neoverse-N1, 64 cores).
- **Session `step7-20261201-194045`** (`sessions/step7.sh`, derived from `sessions/step6.sh` with the arms changed and
  phase M removed): 19:40:56Z to 20:05:44Z. Phase S took 21.5 min (to 20:02:25Z), and phase P 3.3 min (to 20:05:42Z). Every lane exited 0, and
  `EXPERIMENT_EXIT=0`.
- **During the session:**
  - The session held `~/bench.lock`. No other java process ran: none before the start (`raw/host-provenance.txt`) and
    none after the end (`raw/host-after-session.txt`).
  - I polled only with `e2e-remote.sh wait`/`log` and did nothing else on the host.
  - Memory peaked at 26.2 GiB of java RSS across 12 JVMs (`raw/step7/mem.log`), 21% of the host's 125 GiB. `free -g`
    showed 0 GiB used before and after.
- **Host access:** the host sits in a private subnet with no public IP. VPC Block Public Access is `block-ingress`, and
  SSH is tunneled through SSM (`ACCESS.md`).
  - The security group `sg-099d1992a25266d3d` had **no** inbound rules before and after the session
    (`raw/sg-before.json`, `raw/sg-after.json`). Egress is tcp/443 only.
  - There was no older IP rule to remove. I did not add a /32 SSH rule for the caller's IP. With no public IP and BPA
    blocking ingress, nothing could reach such a rule, and SSM needs no inbound rule. This keeps the group closed, the
    same choice as the earlier records.
  - Lifecycle: `host.sh up` (NAT `nat-0dac4d73b0dbd9402`, EIP `eipalloc-0a0d5f618d7786856`; `host-up.log`), then
    `host.sh down` (`host-down.log`). See "Host stopped" below.

## Files (this directory)
- `tables.md`: `tools/step_table.py` output for S (every metric, floors, per-rep app CPU, steady-only means, gap and
  impact).
- `verdict.md`: `optimization_experiment.py verdict V1P-7 --null runs/null/null-merged.json --ab
  raw/ab-feature-candidate.json --targets targets.json --yaml decisions.yaml` (KEEP).
- `raw/ab-feature-candidate.json`: the merged S paired-ab.json with arms relabelled `feature`/`candidate`
  (`tools/relabel_arms.py`).
- `raw/step7/S/lane<L>/<run>/`: `paired-ab.json`, `params.tsv`, `arms.tsv`, `runs.tsv`, `logs/`, `summary.md` per lane.
  `raw/step7/merged-S/{paired-ab.json,lanes.md}` is the lane merge.
- `raw/step7/P/`: the profiles (`step5/`, `step7/`: `.jfr`, `.collapsed`, `.log`), `results.csv` (the four lane CSVs
  concatenated) and `lane<L>.log`. `raw/profiles/{alloc,cpu}/` is the split by `tools/split_profiles.py`.
- `profiles-diff/`: `frame_us.sh` → `frame-us.md` (cpu) and `mechanism-alloc.md` (alloc), from `tools/frame_us.py`
  and `sdk_self.py`. Also `call_split.py` → `call-split.md`, `frame-us-extra.md` (`AttributeMap.get`, option reads,
  marshalling and HTTP exchange groups), `*-cpu-frame_diff.txt` and `*-alloc_diff.txt`. `profile-categories.md` is
  `e2e_profile_categories.py --arms step5,step7`.
- `raw/step7/sessions/step7-20261201-194045/`: `session.sh`, `session.log`, `state` and the repo snapshot. Also in
  `raw/`: `step7/{host-info,host-before,host-after}.txt`, `step7/mem.log`, `session-log.txt`, `host-provenance.txt`,
  `host-after-session.txt`, `sg-before.json` and `sg-after.json`. In this directory: `host-up.log`, `host-down.log`,
  and the code review `review.md` / `review.json`.
- To regenerate: `python3 tools/step_table.py steps/step7/raw/step7/merged-S/paired-ab.json
  steps/null/raw/null-lanes6/merged/paired-ab.json` and `bash steps/step7/profiles-diff/frame_us.sh`.

## Applied on the carrying branch
After the KEEP, plan 5.4's "Apply the decision by hand" ran for this step on top of `648ff4872ba`. This record was
copied to `docs/design/schema-serde/optimizations/V1P-step7.md`. The `H11` row in
`docs/design/schema-serde/racecar-decisions.yaml` became `Applied (re-implemented here)`, with `classes`
(`PipelineCache`, `SingleEntryIdentityCache`, `RequestExecutionContext`), `applied_in_phase: 5`,
`ab_record: "optimizations/V1P-step7.md"`, the measured numbers in its reason and a note. Its `d6_decision` field was
dropped, because `racecar_decisions.py` allows that field only when the decision differs from D.6's, and D.6 also
says Applied. `racecar-decisions.md` was regenerated with `racecar_decisions.py` and checked with `--check`. The
commit is `docs(schema-serde): record the step 7 A/B` on `feature/pov/v1-parity`, and it is not pushed. The commit is
docs only, so the branch code still equals the step 7 jar's `sdk.commit` (`648ff4872ba`). No other row changed.

## Host stopped
`host.sh down` stopped the instance (never terminated), and `describe-instances` reports `stopped`. The script deleted
NAT `nat-0dac4d73b0dbd9402` and released EIP `eipalloc-0a0d5f618d7786856` (`host-down.log`). Afterwards no NAT gateway
(pending, available or deleting) remained in the VPC, and the account had no EIP in us-east-1.
