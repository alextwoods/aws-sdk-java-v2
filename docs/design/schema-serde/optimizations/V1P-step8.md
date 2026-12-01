# Step 8 record: H5a interceptor chain built once per client + per-hook dispatch, against step 7
This record covers a paired A/B of the step 7 jar (`648ff4872ba`, the last kept state per `steps/step7/record.md`)
against the step 8 jar (carrying branch `feature/pov/v1-parity` head `bd7dfdef09b`). That head is step 7, plus the step 7
docs commit `67a97a41877` and the three step 8 commits:
- `bf276bb09ac` `perf(core): build the interceptor chain once per client` (8a, racecar `634044a78c2`);
- `1debceb63a1` `perf(sdk-core): dispatch interceptors per hook` (8b, racecar `414f1d62225`);
- `bd7dfdef09b` `fix(sdk-core): limit hook skipping to SDK classes` (review finding B1).

The code difference between the arms is therefore H5a alone (`git diff 67a97a41877 bd7dfdef09b` touches sdk-core and
aws-core main code, tests and two changelog entries). `EXECUTION_INTERCEPTORS` membership is unchanged: racecar's
`943673acf8a` and `dbc7588b125` are not in either arm. V1 ran in both jars as the control. The roadmap numbers come from
the ladder session; the numbers here are per-step evidence.

**Layout: 6 concurrent pinned lanes, 2 reps per lane, 12 reps per arm** (plan 5.2a and the AMENDMENT of 2026-11-30, the
layout of steps 3-7). Lane L pins its mock server to cores `8L..8L+3` and its client JVM to `8L+4..8L+7`, port
`19080+L`; cores 48-63 stay idle. The floors are the **6-lane floors** from `runs/null/null-merged.json`
(`steps/null/raw/null-lanes6`), not the serial floors in `steps/null/record.md`.

**Verdict: KEEP.** The keep rule (`optimization_experiment.py verdict V1P-8`, `verdict.md`; targets are v2-sync app CPU
only, plan AMENDMENT 2026-12-01) found both targets beyond their floors:
- v2-sync small-get fell −3.95% against a 1.79% floor (11/12 wins).
- v2-sync small-put fell −6.01% against a 3.00% floor (12/12 wins).

The guards passed. v2-async fell −4.17% (beyond its 3.22% floor, 11/12) and −3.18% (inside its 3.84% floor, 12/12). No
B/op cell rose; v2-sync small-put B/op fell −0.73% (beyond its 0.36% floor, 10/12) and the rest stayed inside. The V1
control stayed inside its floors, and no lane was an outlier. Nothing was reverted. **The step 8 jar
(`jars/step8/jars/step8.jar`, `bd7dfdef09b`) is the baseline for step 9.**

## Result (application-thread CPU per op, mean of 12 reps per arm)
| scenario | client | step 7 µs/op | step 8 µs/op | Δ µs | Δ | floor (6 lanes) | beyond floor by | wins (step 8 lower)/N | spread |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| small-get | V1 | 117.77 | 117.42 | −0.35 | −0.31% | 1.96% | (inside) | 8/12 | ±2.11% |
| small-get | **v2-sync** | 92.24 | 88.55 | −3.69 | **−3.95%** | 1.79% | 2.16 pp | **11/12** | ±3.52% |
| small-get | v2-async | 159.04 | 152.37 | −6.67 | **−4.17%** | 3.22% | 0.95 pp | 11/12 | ±2.56% |
| small-put | V1 | 99.02 | 98.30 | −0.72 | −0.70% | 3.03% | (inside) | 7/12 | ±1.79% |
| small-put | **v2-sync** | 89.17 | 83.80 | −5.37 | **−6.01%** | 3.00% | 3.01 pp | **12/12** | ±4.03% |
| small-put | v2-async | 154.66 | 149.74 | −4.92 | −3.18% | 3.84% | (inside) | 12/12 | ±1.89% |

Δ is the mean of the per-rep paired ratios minus 1. The floor is `max(|ratio − 1|, spread)` from the 6-lane null.
- **v2-sync (the gate):** −4.0% and −6.0%, at 11/12 and 12/12. Impact on the small-get + small-put sum: **−4.98%**
  (paired per rep, ±3.18%, 12/12), 181.42 → 172.35 µs, which is −9.07 µs. Every lane fell. Lane ratios are 0.926-0.984
  on small-get and 0.917-0.982 on small-put (`raw/step8/merged-S/lanes.md`).
- **Not every rep pair clears the floor on its own**, unlike step 7. On small-get, the r4 pair rose +1.0% (89.7 against
  88.8 µs), and r2 (−1.4%) and r7 (−1.1%) fell by less than the 1.79% floor. The other 9 pairs fell 2.5-13.4%. On
  small-put every pair fell; the weakest are r6 (−0.6%) and r9 (−1.0%), and 9 of 12 pairs fell by more than the 3.00%
  floor. The pooled means decide the verdict, and both clear their floors by at least 2.2 pp.
- **v2-async (guard):** −4.2% and −3.2%, 11/12 and 12/12. Impact on the sum: **−3.69%** (±1.45%, **12/12**),
  313.70 → 302.11 µs, which is −11.59 µs. The small-put cell stays 0.66 pp inside its floor. Under the amended rule
  v2-async does not decide the verdict, and it does not regress.
- **V1 control:** −0.3% and −0.7%, inside its floors, 8/12 and 7/12 wins. V1 impact on the sum is −0.49% (±1.20%,
  8/12). V1 did not move beyond its floor, so plan 5.4's rerun condition does not apply.
- **A/B spreads against the floor:** both v2-sync cells are wider than their null floors: small-get ±3.52% against
  1.79%, and small-put ±4.03% against 3.00%. V1 small-get is slightly wider (±2.11% against 1.96%). The three other
  cells are inside. As in step 7, the wider v2-sync spread comes from the candidate arm: its per-rep values range
  83.1-91.6 µs on small-get (r1 is the low one) and 77.8-89.4 on small-put, against 88.8-96.0 and 85.7-92.2 for step 7.

### Ops per application-CPU-second (1e6 / µs)
| client | small-get step 7 → step 8 | small-put step 7 → step 8 |
|---|---|---|
| V1 | 8,491 → 8,516 | 10,099 → 10,173 |
| v2-sync | 10,841 → **11,293** | 11,214 → **11,933** |
| v2-async | 6,288 → **6,563** | 6,466 → 6,678 |

### Remaining gap (V1 = mean of all 24 V1 runs per scenario: 117.60 + 98.66 = 216.26 µs)
| arm | client | small-get | small-put | sum | remaining gap | gap vs same-jar V1 |
|---|---|---:|---:|---:|---:|---:|
| step 7 (previous kept state) | v2-sync | 92.24 | 89.17 | 181.42 | −34.84 µs | −35.37 |
| **step 8 (kept)** | v2-sync | 88.55 | 83.80 | 172.35 | **−43.91 µs** | −43.38 |
| step 7 (previous kept state) | v2-async | 159.04 | 154.66 | 313.70 | +97.44 µs | +96.91 |
| **step 8 (kept)** | v2-async | 152.37 | 149.74 | 302.11 | **+85.85 µs** | +86.38 |
- **After step 8 the remaining gap is v2-sync −43.9 µs and v2-async +85.9 µs.**
- v2-sync is 20.3% below V1 on the sum. Small-get is 29.1 µs below V1 (88.55 against 117.60), and small-put is
  14.9 µs below (83.80 against 98.66).
- This session's step 7 arm is 2.65 µs (1.5%) above the step 7 session's step 7 arm on v2-sync (181.42 against
  178.77): small-get 92.24 against 91.63 and small-put 89.17 against 87.14. v2-async measured 313.70 against 313.55, and
  V1 216.26 against 215.99. The v2-sync difference is inside the session-to-session variation the 6-lane null allows
  (small-put floor 3.0%), and the paired comparison does not depend on it.

## Other metrics (paired, step 8 vs step 7; floors from the 6-lane null)
| scenario | client | whole-process CPU µs/op (Δ, floor) | B/op (Δ, floor, wins) | mean latency µs (Δ, floor) |
|---|---|---|---|---|
| small-get | V1 | 119.30 → 118.98 (−0.28%, 1.96%) | 40,437 → 40,449 (+0.03%, 0.54%, 8/12) | 159.96 → 159.76 (−0.13%, 1.44%) |
| small-get | v2-sync | 93.13 → 89.45 (**−3.90%**, 1.83%) | 30,805 → 30,785 (−0.07%, 0.81%, 9/12) | 135.78 → 131.99 (**−2.76%**, 1.31%) |
| small-get | v2-async | 164.12 → 156.88 (**−4.36%**, 3.89%) | 39,443 → 39,374 (−0.18%, 0.21%, 9/12) | 181.02 → 174.97 (**−3.33%**, 2.61%) |
| small-put | V1 | 100.41 → 99.70 (−0.68%, 3.06%) | 36,987 → 36,981 (−0.01%, 0.76%, 6/12) | 141.09 → 140.65 (−0.30%, 2.55%) |
| small-put | v2-sync | 89.91 → 84.58 (**−5.91%**, 2.98%) | 25,330 → 25,142 (**−0.73%**, 0.36%, 10/12) | 132.82 → 127.49 (**−4.00%**, 2.42%) |
| small-put | v2-async | 159.10 → 153.84 (−3.31%, 3.64%) | 31,763 → 31,731 (−0.10%, 0.21%, 6/12) | 176.73 → 172.83 (−2.20%, 2.98%) |
- **Whole-process CPU** (JIT, GC and VM threads included) tracks application CPU within 0.2 points on every cell.
- **Allocation** barely moves: −20 and −187 B/op on v2-sync, −69 and −32 B/op on v2-async. Only v2-sync small-put
  clears its floor. That is the expected size: the equal-op alloc profiles put the removed allocation at about 160-260
  B/op (the per-call chain and its list copy, 66-144 B/op, plus the capturing per-hook lambdas, 92-118 B/op), which is
  below the 0.2-0.8% B/op floors (about 65-250 B/op).
- **Latency:** v2-sync −2.8% and −4.0% (10/12 and 12/12), v2-async −3.3% and −2.2%. All but v2-async small-put are
  beyond their floors. V1 is flat. On v2-sync the latency change (−3.8 and −5.3 µs) matches the CPU change (−3.7 and
  −5.4 µs), as expected at concurrency 1.
- **JIT and GC per run** did not move on v2-sync: JIT time 44.7 → 39.8 ms (small-get) and 42.5 → 46.1 ms (small-put);
  GC time 41.3 → 42.6 ms and 33.2 → 34.7 ms, at 4-5 collections per run in both arms. On v2-async, JIT time fell from
  845 to 735 ms (small-get) and from 749 to 680 ms (small-put); GC was flat. V1 was flat (GC 64-65 and 56-57 ms).

## steady_state and latency
| scenario | client | runs | steady_state=false |
|---|---|---:|---|
| small-get, small-put | V1, v2-sync | 24 each | none |
| small-get | v2-async | 24 | step 7 reps 1, 2, 4, 5, 6, 7, 8, 9, 12; step 8 reps 1, 2, 4, 8, 10, 11, 12 |
| small-put | v2-async | 24 | step 7 reps 1, 2, 3, 5, 6, 8, 9, 11, 12; step 8 reps 1, 3, 6, 8, 9, 11 |
- V1 and v2-sync were at steady state in every run, so the gate cells are not affected.
- v2-async was often not steady: 3 of 12 step 7 runs per scenario were steady, against 5 (small-get) and 6 (small-put)
  for step 8. Steady runs only (app CPU / latency µs): small-get step 7 (3 runs) 159.77 / 181.57 against step 8 (5 runs)
  151.70 / 174.40, which is −5.1% / −3.9%; small-put step 7 (3 runs) 153.10 / 175.53 against step 8 (6 runs)
  149.33 / 172.80, which is −2.5% / −1.6%. These agree in direction with the all-run means (−4.2% and −3.2% app CPU;
  −3.3% and −2.2% latency). The steady samples are too small to give their own floor.

## Mechanism (equal-op profiles)
**Method.** As in steps 6 and 7: each (client, scenario) case ran in its own lane (lanes 0-3, the S-phase pins, ports
and TUNE). Both arms of a case ran back to back in that lane, with the arm order alternated by lane and mode and
`--warmup-mode fixed`: alloc 35,000 + 5,000 ops; cpu 300,000 + 30,000 ops, 10 ms interval. Values are per op over
warmup + measured ops, from the whole client JVM with JIT/GC/VM threads excluded. One cpu sample is 0.03 µs/op. A single
profile per arm has no floor: it shows where the cost moved, and the S phase measures how much. Data:
`raw/step8/P/results.csv`; scripts `profiles-diff/frame_us.sh`, which runs `tools/frame_us.py` (inclusive frame groups),
`profiles-diff/chain_split.py` (new: construct, lookup, dispatch, interceptor bodies, rest) and
`profiles-diff/sdk_self.py` (step 7's deepest-SDK-frame attribution, with the chain's frames).

**What H5a should remove.** Before H5a, every call ran `new ExecutionInterceptorChain(EXECUTION_INTERCEPTORS)` once, in
`AwsExecutionContextBuilder.invokeInterceptorsAndCreateExecutionContext` (the `BaseClientHandler` copy is used only by
non-AWS handlers and tests), which copies the list into a new `ArrayList`.
Each hook then visited every interceptor: the `forEach` hooks through a capturing lambda per hook call, the reverse hooks
through `reverseForEach`/`reverseForEachWithResponseCleanup` and a lambda, and the modify hooks by calling the interface
default on every interceptor that does not override it (each returns the unchanged message or `Optional.empty()`). With
H5a the chain is built once per client, and each hook loops over an array of only the interceptors that declare it.
The interceptors seen under chain hooks in these profiles are `TraceIdExecutionInterceptor`,
`HttpChecksumValidationInterceptor` and `EventStreamInitialRequestInterceptor`; all three are SDK classes, so the B1 fix
does not stop them from being skipped.

### CPU (`profiles-diff/frame-us.md`, `*-cpu-frame_diff.txt`)
| µs/op (cpu profile, one run per arm) | sync get | sync put | async get | async put |
|---|---|---|---|---|
| all non-JIT/GC threads | 118.1 → 111.5 (−6.5) | 108.3 → 106.7 (−1.6) | 175.0 → 167.8 (−7.2) | 176.5 → 165.4 (−11.0) |
| **all chain hooks, inclusive** (interceptor bodies included) | **4.5 → 1.5** | **5.2 → 1.2** | **4.2 → 1.9** | **5.8 → 1.9** |
| of which per-hook lambdas and `reverseForEach` helpers | 1.9 → 0.0 | 2.2 → 0.0 | 1.9 → 0.0 | 2.9 → 0.0 |
| of which `ExecutionInterceptor` interface defaults (no-op hooks) | 0.6 → 0.0 | 0.7 → 0.0 | 0.4 → 0.0 | 0.8 → 0.0 |
| chain_split: dispatch (deepest SDK frame is the chain, a lambda or a default) | 3.03 → 0.24 | 3.55 → 0.18 | 2.82 → 0.21 | 3.82 → 0.18 |
| chain_split: interceptor bodies under a hook | 1.45 → 1.24 | 1.61 → 1.06 | 1.42 → 1.73 | 2.00 → 1.73 |
| chain_split: construction (`ExecutionInterceptorChain.<init>`, `DeclaredInterceptorHooks`) | 0.21 → 0.03 | 0.12 → 0.00 | 0.09 → 0.03 | 0.24 → 0.00 |
| chain_split: cached-chain lookup (`SdkInternalClientOption`) | 0 → 0.12 | 0 → 0.03 | 0 → 0.12 | 0 → 0.12 |
| **direct saving** (dispatch + construction − lookup) | **−2.85** | **−3.45** | **−2.55** | **−3.76** |
| chain_split: rest of the call | −3.48 | +2.39 | −4.97 | −7.00 |
| S phase app CPU Δ (12 reps) | −3.69 | −5.37 | −6.67 | −4.92 |
- **The dispatch overhead is gone where H5a says it should be.** Every per-hook lambda (`ExecutionInterceptorChain$$Lambda`,
  `lambda$afterTransmission$7`, `lambda$beforeUnmarshalling$10` and the rest), `reverseForEach` and
  `reverseForEachWithResponseCleanup` fall to 0 in all four cases. So do the interface defaults
  (`ExecutionInterceptor.afterExecution`, `.modifyHttpResponseContent`, `.modifyAsyncHttpContent` and the rest), except
  one 0.03 µs/op sample of `modifyHttpContent` on sync get, which the `modifyHttpRequestAndHttpContent` hook still calls
  on an interceptor that declares one of its three hooks. Per-call chain construction falls from 0.09-0.24 µs/op to
  0-0.03. The remaining 0.18-0.24 µs/op of dispatch is the indexed loops themselves.
- **The cached-chain lookup costs 0.03-0.12 µs/op**: `SdkInternalClientOption.interceptorChain`, one `AttributeMap`
  read of the lazy option. The one-time chain build (`DeclaredInterceptorHooks.of` and its `ClassValue`) shows as one
  sample.
- **v2-sync: the direct saving is 2.9 and 3.5 µs/op, about 77% and 64% of the S change** (−3.7 and −5.4 µs). The rest
  of the call moves by −3.5 and +2.4 µs/op in these one-run profiles. That swing is the usual one-run variation, for
  example `Apache5SdkHttpClient.executeOpen` +1.6 and +1.3 µs on the two cases, and no single frame outside the chain
  carries a consistent remainder. JIT and GC per run did not change on v2-sync (see above). So these profiles show the
  mechanism (the chain's dispatch overhead is removed) and put the direct part at 2.9-3.5 µs. The S phase is the
  measured amount.
- **v2-async: the direct saving is 2.6 and 3.8 µs/op**, against S changes of −6.7 and −4.9 µs. The async case has the
  same chain and the same hooks, so the direct saving is about the same as on sync. The larger S change on async small-get
  comes with 110 ms less JIT time per run and with more steady runs in the step 8 arm. With 3-6 of 12 v2-async runs
  steady per cell, a one-run async profile mostly reflects JIT state.
- **Interceptor bodies** (`TraceIdExecutionInterceptor` about 1 µs/op, `HttpChecksumValidationInterceptor` 0.2-0.4,
  `EventStreamInitialRequestInterceptor` 0.03-0.2) stay as they were, within one-run noise. H5a does not change what
  the interceptors do; racecar's `943673acf8a` and `dbc7588b125` would, and they are out of scope.

### Allocation (`profiles-diff/mechanism-alloc.md`, `*-alloc_diff.txt`, `profile-categories.md`)
| B/op (alloc profile, one run per arm) | sync get | sync put | async get | async put |
|---:|---:|---:|---:|---:|
| S phase B/op Δ (12 reps) | −20 | −187 | −69 | −32 |
| profile total Δ | −603 | +341 | +865 | +1,874 |
| chain construction (`ExecutionInterceptorChain.<init>`, inclusive) | 92 → 0 | 66 → 13 | 144 → 0 | 79 → 13 |
| per-hook lambdas and `reverseForEach` helpers, inclusive | 105 → 0 | 92 → 0 | 118 → 0 | 92 → 0 |
| cached-chain lookup | 0 → 0 | 0 → 0 | 0 → 26 | 0 → 0 |
- The per-call chain (the object and its `ArrayList` copy) and the capturing per-hook lambdas fall to about 0 in every
  case: 160-260 B/op removed. The 13 B/op left under construction, and the 26 B/op under the lookup on async get, are
  single samples of the one-time chain build, amortized over 40,000 profiled ops.
- The profile totals swing by up to ±1,900 B/op from run to run (async put +1,874 here against −32 in S), so a one-run
  alloc profile cannot show a 200 B/op change in its total. The S B/op is the measured amount, and it is inside the
  floor on three of the four V2 cells, as the size of the removed allocation predicts.

## Comparison with the pre-run estimates (brief)
| | estimate | measured | miss |
|---|---|---|---|
| V1 sum | 211.1 | 216.26 | +5.2 |
| step 8 v2-sync small-get / small-put | ~85 / ~80 | 88.55 / 83.80 | +3.6 / +3.8 |
| step 8 alone, v2-sync sum | ≈ −5 µs (gap −42 → −47; plan: ≈ −2/−3 µs per op) | **−9.07 µs** (−4.98%) | −4.1 (larger) |
| step 8 v2-sync gap | −47 | **−43.91** | **+3.1** |
| step 8 alone, v2-async sum | ≈ −7 µs (+86 → +79) | −11.59 µs (−3.69%) | −4.6 (larger) |
| step 8 v2-async gap | +79 | **+85.85** | **+6.9** |
- **v2-sync gap, +3.1 µs miss.** The estimate's v2-sync sum is 211.1 − 47 = 164.1 µs; measured is 172.35 µs.
  - +12.3 µs is inherited. This session's step 7 arm measures 181.42 µs against the brief's step 7 level of
    211.1 − 42 = 169.1 µs. The step 7 record explains most of that (+9.7 µs there, from the step 5 inheritance, the
    step 6 revert and step 7's larger gain). The other +2.65 µs is this session's step 7 arm measuring above the step 7
    session's (181.42 against 178.77).
  - −4.1 µs because step 8 removed 9.1 µs where the brief expected about 5.
  - −5.2 µs because V1 is 5.2 µs higher than the brief assumed, which makes the gap more negative.
  - 12.3 − 4.1 − 5.2 = 3.0 µs (3.1 before rounding).
- **Why step 8 alone is larger than the estimate.** The plan's ≈ −2/−3 µs per op came from racecar's H5a commits. The
  racecar commit `414f1d62225` describes its chain as four SDK-owned interceptors, each implementing one or two hooks,
  for about 60 interface calls per call. This record did not measure racecar's chain. Here the chain keeps master's
  `EXECUTION_INTERCEPTORS` membership, and its dispatch overhead (lambdas, helpers and no-op defaults) is 2.8-3.8
  µs/op in the step 7 profiles. H5a removes nearly all of it, 2.6-3.8 µs/op directly. On v2-sync the S change
  (3.7 and 5.4 µs) is 1.3-1.6× that direct part. Step 7's remainder had the same shape, and these one-run profiles
  cannot attribute it to a single frame.
- **v2-async gap, +6.9 µs miss:**
  - +16.6 µs is inherited. This session's step 7 arm is 313.70 µs against the brief's step 7 level of 211.1 + 86 =
    297.1 µs. The step 7 session measured the same arm at 313.55 µs, and the step 7 record explains that level (the
    step 5 inheritance, the step 6 revert and step 7's larger gain).
  - −4.6 µs because step 8 removed 11.6 µs where about 7 was expected.
  - −5.2 µs from V1.
  - 16.6 − 4.6 − 5.2 = 6.8 µs (6.9 before rounding).

## Verdict
**Keep rule (branch README, `optimization_experiment.py verdict V1P-8`, targets `targets.json` V1P-8 = v2-sync app CPU
on small-get and small-put): KEEP, suggested decision Applied (re-implemented here).** Both targets gain beyond their
floors:
- v2-sync small-get: −3.9% against the 1.8% floor (11/12).
- v2-sync small-put: −6.0% against the 3.0% floor (12/12).

The other conditions pass:
- no guard regresses: V1 app CPU −0.3% and −0.7%, v2-async app CPU −4.2% and −3.2%, and every B/op guard is flat or
  lower (v2-sync small-put −0.7%, beyond its floor in the improving direction);
- every case has a floor, all 144 S runs are ok, and every run reports the one harness commit `2f2c5aa5fd2` (72 runs
  with `sdk_commit` `648ff4872ba`, 72 with `bd7dfdef09b`);
- the V1 control stayed inside its floors, so no rerun is called for; no lane is a consistent outlier.

**Decision: KEEP.** No revert. `bf276bb09ac`, `1debceb63a1` and `bd7dfdef09b` stay on `feature/pov/v1-parity`.
- **Baseline for step 9:** the step 8 jar, `jars/step8/jars/step8.jar` (`sdk.commit` `bd7dfdef09b`, sha256
  `e1b9d30b…416a`, host name `e2e-bd7dfdef09b0-e1b9d30b02a7.jar`).
- **Decision rows:**
  - Task-local `decisions.yaml` V1P-8 is now `Applied (re-implemented here)`, with the numbers and `ab_record`.
  - In the branch's `docs/design/schema-serde/racecar-decisions.yaml`, the `H5` row **stays `Deferred (later individual
    optimization)`**. `racecar_decisions.py` requires D2, H1 and H5 to be Deferred, because H5 as a whole includes the
    membership changes (checksum validation as a direct call, trace-ID interceptor only in Lambda) that need an API
    review. The row's reason now records the measured H5a numbers and the row gets `ab_record` and a note saying that
    the chain-once and per-hook-dispatch parts are applied on this branch (see "Applied on the carrying branch").
- **Residual gap from the code review, not changed here:** an inline-maker Mockito mock or spy of a concrete SDK
  interceptor class keeps that class's name, so it is still skipped on hooks the class does not declare
  (`steps/step8/review.md`). Nothing in this benchmark uses mocks.

## Arms and jars
| arm | sdk.commit | what it is | jar sha256 | host name |
|---|---|---|---|---|
| step7 | `648ff4872ba0567b86d787c9ca5c69708b86073d` | `feature/pov/v1-parity`: step 5 + docs + step 6 revert + docs + H11 (last kept state before step 8) | `28bc453f418e5bcb827996a16794752c0407e52bf9d0c7b00ff491295ca06a34` | `e2e-648ff4872ba0-28bc453f418e.jar` |
| step8 | `bd7dfdef09b0ab52757ae18c49e26b52fe00a3c4` | `feature/pov/v1-parity` head: step 7 + docs `67a97a41877` + 8a `bf276bb09ac` + 8b `1debceb63a1` + fix `bd7dfdef09b` | `e1b9d30b02a7433706a520a858519f360bdc5916ae96f0f0ab60e2c15499416a` | `e2e-bd7dfdef09b0-e1b9d30b02a7.jar` |
- **Step 7 jar:** the same bytes the step 7 A/B ran on (`jars/step7/jars/step7.jar`), not rebuilt. It was already on
  the host.
- **Step 8 jar:** built this session by `jars/build-step8.sh` (plan 4.1's recipe) from `.worktrees/v1-parity` (clean,
  HEAD `bd7dfdef09b`), JDK 21.0.2, `PAIRED_AB_SDK_MODULES=':bom-internal,:codegen-maven-plugin,:dynamodb,:apache5-client,:aws-crt-client'`,
  `AWS_SDK_UA_APP_ID` unset. `paired-ab.sh --null step8=<sha> --build-only` ran `clean install -P quick -am` in a fresh
  detached worktree with its own fresh `-m2` repository. That kept `codegen-maven-plugin` in the reactor, cleaned and
  built, and generated DynamoDB with it ("Generating DynamoDb schemas as shapeLocal"). The harness was then built
  against that SDK. BUILD SUCCESS, 41.6 s. Kept for the ladder at `jars/step8/jars/step8.jar`. The build worktree and
  its `-m2` were removed after the checks passed.
- **Harness:** both jars have `git.commit=2f2c5aa5fd2d7a109a69700f1e586ec2825940ed` (the shared V1 harness commit, the
  same for steps 0-8) and `git.dirty.files=0`. All 144 runs reported harness commit `2f2c5aa5fd2`.
- **Provenance before deploy** (`jars/step8/provenance.md`):
  - `jars/check-provenance.sh step8`: `sdk.commit`, sha256 and `phase=step8` as in the table. Present: 82 `codecs/`
    entries, `FastV4HeaderSigner`, `CrtRequestAdapter$CrtHeaderArrayBuilder`, the V1 client, step 7's `PipelineCache`,
    and the step 8 classes `core/internal/SdkInternalClientOption.class` and
    `core/internal/interceptor/DeclaredInterceptorHooks.class` (+ 2 inner classes).
  - `jars/step8/jar-diff-vs-step7.txt` (entry-by-entry CRC): 0 entries removed, 4 added (`SdkInternalClientOption` and
    the 3 `DeclaredInterceptorHooks` classes), and 7 changed, all classes in files that `git diff 67a97a41877
    bd7dfdef09b` touches (`AwsExecutionContextBuilder`, `SdkDefaultClientBuilder` + 2 nested classes,
    `ExecutionInterceptorChain` + `$CancellingSubscriber`, `BaseClientHandler`). No generated client, model, Apache 5 or
    CRT class changed, so the stale-codegen-plugin gotcha cannot affect this comparison.
  - Local smoke (`jars/step8/smoke.txt`): v1, v2-sync and v2-async on small-get, small-put and batch-get. All 9 runs
    exit 0 and print a RESULT line, with no exceptions. Pipelines: `V1`, `SYNC SCHEMA` (apache5), `ASYNC SCHEMA` (crt).
  - On the host, the sha256 and `benchmark-provenance.properties` of both jars were checked again before the session
    (`raw/host-provenance.txt`), and the session printed both jars' properties at start (`raw/session-log.txt`).
  - Run pipelines: `schema` + `v1` in both arms.

## Settings and session
- **Phase S:** each lane ran `paired-ab.sh --jar step7=... --jar step8=...` with clients v1, v2-sync and v2-async,
  scenarios small-get and small-put, 200,000 iterations and 30,000 warmup, 2 reps per lane with the arm order reversed
  on the even rep, concurrency 1, the lane's pins and port, and client and server JVM
  `-Xms2g -Xmx2g -XX:+AlwaysPreTouch -XX:ParallelGCThreads=4 -XX:CICompilerCount=4`. 144/144 runs ok. The 6 lanes were
  merged with `tools/merge_lanes.py --null runs/null/null-merged.json`. It found no outlier lane
  (`raw/step8/merged-S/lanes.md`).
- **Phase P:** as described under Mechanism. `jfrconv` ran on CPUs 48-63 after all profile runs. There was no phase M:
  the plan runs it only for step 6 and the null.
- **Host:** Corretto 25.0.5.1 on c6g.metal `i-0f22f0c3252d27c55` (Neoverse-N1, 64 cores).
- **Session `step8-20261201-212846`** (`sessions/step8.sh`, derived from `sessions/step7.sh` with the arms changed):
  21:28:57Z to 21:53:15Z. Phase S took 21.2 min (to 21:50:06Z), and phase P 3.1 min (to 21:53:12Z). Every lane exited
  0, and `EXPERIMENT_EXIT=0`.
- **During the session:**
  - The session held `~/bench.lock`. No other java process ran: none before the start (`raw/host-provenance.txt`) and
    none after the end (`raw/host-after-session.txt`).
  - I polled only with `e2e-remote.sh wait` and did nothing else on the host.
  - Memory peaked at 26.2 GiB of java RSS across 12 JVMs (`raw/step8/mem.log`), 21% of the host's 125 GiB. `free -g`
    showed 0 GiB used before and after.
- **Host access:** the host sits in a private subnet with no public IP. VPC Block Public Access is `block-ingress`
  (checked this session), and SSH is tunneled through SSM (`ACCESS.md`).
  - The security group `sg-099d1992a25266d3d` had **no** inbound rules before and after the session
    (`raw/sg-before.json`, `raw/sg-after.json`). Egress is tcp/443 only.
  - There was no older IP rule to remove. I did not add a /32 SSH rule for the caller's IP. With no public IP and BPA
    blocking ingress, nothing could reach such a rule, and SSM needs no inbound rule. This keeps the group closed, the
    same choice as the earlier records.
  - Lifecycle: `host.sh up` (NAT `nat-05d439e9b1bc8cb34`, EIP `eipalloc-0a8a1102c8210f18a`; `host-up.log`), then
    `host.sh down` (`host-down.log`). See "Host stopped" below.

## Files (this directory)
- `tables.md`: `tools/step_table.py` output for S (every metric, floors, per-rep app CPU, steady-only means, gap and
  impact).
- `verdict.md`: `optimization_experiment.py verdict V1P-8 --null runs/null/null-merged.json --ab
  raw/ab-feature-candidate.json --targets targets.json --yaml decisions.yaml` (KEEP).
- `raw/ab-feature-candidate.json`: the merged S paired-ab.json with arms relabelled `feature`/`candidate`
  (`tools/relabel_arms.py`). `raw/decisions-before.yaml` is the task-local decisions file before this step's edit.
- `raw/step8/S/lane<L>/<run>/`: `paired-ab.json`, `params.tsv`, `arms.tsv`, `runs.tsv`, `logs/`, `summary.md` per lane.
  `raw/step8/merged-S/{paired-ab.json,lanes.md}` is the lane merge.
- `raw/step8/P/`: the profiles (`step7/`, `step8/`: `.jfr`, `.collapsed`, `.log`), `results.csv` (the four lane CSVs
  concatenated) and `lane<L>.log`. `raw/profiles/{alloc,cpu}/` is the split by `tools/split_profiles.py`.
- `profiles-diff/`: `frame_us.sh` → `frame-us.md` (cpu) and `mechanism-alloc.md` (alloc), from `tools/frame_us.py`,
  `chain_split.py` and `sdk_self.py`. Also `*-cpu-frame_diff.txt` and `*-alloc_diff.txt`. `profile-categories.md` is
  `e2e_profile_categories.py --arms step7,step8`.
- `raw/step8/sessions/step8-20261201-212846/`: `session.sh`, `session.log`, `state` and the repo snapshot. Also in
  `raw/`: `step8/{host-info,host-before,host-after}.txt`, `step8/mem.log`, `session-log.txt`, `host-provenance.txt`
  (from `host-check.sh`), `host-after-session.txt`, `sg-before.json` and `sg-after.json`. In this directory:
  `host-up.log`, `host-down.log`, and the code review `review.md` / `review.json`.
- To regenerate: `python3 tools/step_table.py steps/step8/raw/step8/merged-S/paired-ab.json
  steps/null/raw/null-lanes6/merged/paired-ab.json` and `bash steps/step8/profiles-diff/frame_us.sh`.

## Host stopped
`host.sh down` stopped the instance (never terminated), and `describe-instances` reports `stopped`. The script deleted
NAT `nat-05d439e9b1bc8cb34` and released EIP `eipalloc-0a8a1102c8210f18a` (`host-down.log`). Afterwards no NAT gateway
(pending, available or deleting) remained in the VPC, the account had no EIP in us-east-1, and the security group still
had no inbound rules (`raw/sg-after.json`).
