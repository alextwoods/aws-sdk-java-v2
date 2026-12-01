> Copied from the v1-parity roadmap task record (`.agents/tasks/v1-parity-roadmap/steps/step6/record.md`, not in
> the repository). Relative file paths below are relative to that task directory.

# Step 6 record: H8 skip metric measurement without a metric publisher, against step 5
This record covers a paired A/B of the step 5 jar (`3a2aefbe1f0`, the last kept state per `steps/step5/record.md`)
against the step 6 jar (carrying branch `feature/pov/v1-parity` head `e866e7e0e44`: step 5 + the docs commit
`804725d3f81` + 6a `2662510ceb4` sdk-core skips metric work with no publisher, 6b `dabb4fb9029` Apache 5 lease timing
only with a collector, 6c `e866e7e0e44` generated async clients skip the publish stage without publishers). V1 ran in
both jars as the control. A metrics-on phase (M, a metric publisher attached) ran on both arms. The roadmap numbers come
from the ladder session; the numbers here are per-step evidence.

**Layout: 6 concurrent pinned lanes, 2 reps per lane, 12 reps per arm** (plan 5.2a and the AMENDMENT of 2026-11-30, the
layout of steps 3-5). Lane L pins its mock server to cores `8L..8L+3` and its client JVM to `8L+4..8L+7`, port
`19080+L`; cores 48-63 stay idle. The floors are therefore the **6-lane floors**: S from `runs/null/null-merged.json`
(`steps/null/raw/null-lanes6`), M from `runs/null/null-M-lanes6.json` (`steps/null/lanes-record.md`), not the serial
floors in `steps/null/record.md`.

**Verdict: REVERT.** The keep rule (`optimization_experiment.py verdict V1P-6`, `verdict.md`; targets v2-sync app CPU
only, plan AMENDMENT 2026-12-01) found that neither target gained beyond its floor:
- v2-sync small-get fell −1.76% against a 1.79% floor (8/12 wins).
- v2-sync small-put fell −0.41% against a 3.00% floor (7/12 wins).

The guards passed. v2-async gained −4.05% and −4.43% (11/12 each, beyond its floors), allocation fell on every V2 cell,
the V1 control stayed inside its floors, and no lane was an outlier. With a publisher attached the step changed
nothing measurable (+0.6% on both clients, inside the M floors). The three step 6 commits are reverted in
**`8972f8a95f5`** `revert: undo step 6 H8 after REVERT`. **The step 5 jar (`jars/step5/jars/step5.jar`,
`3a2aefbe1f0`) stays the baseline for step 7.**

## Result (application-thread CPU per op, mean of 12 reps per arm)
| scenario | client | step 5 µs/op | step 6 µs/op | Δ µs | Δ | floor (6 lanes) | beyond floor by | wins (step 6 lower)/N | spread |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| small-get | V1 | 118.04 | 116.83 | −1.21 | −0.99% | 1.96% | (inside) | 7/12 | ±2.97% |
| small-get | **v2-sync** | 102.64 | 100.77 | −1.87 | **−1.76%** | 1.79% | (inside by 0.03 pp) | 8/12 | ±3.30% |
| small-get | v2-async | 165.51 | 158.71 | −6.80 | **−4.05%** | 3.22% | 0.83 pp | 11/12 | ±2.70% |
| small-put | V1 | 99.24 | 98.61 | −0.63 | −0.59% | 3.03% | (inside) | 8/12 | ±2.52% |
| small-put | **v2-sync** | 98.14 | 97.67 | −0.47 | **−0.41%** | 3.00% | (inside by 2.6 pp) | 7/12 | ±3.13% |
| small-put | v2-async | 163.54 | 156.22 | −7.32 | **−4.43%** | 3.84% | 0.59 pp | 11/12 | ±3.73% |

Δ is the mean of the per-rep paired ratios minus 1. The floor is `max(|ratio − 1|, spread)` from the 6-lane null.
- **v2-sync (the gate):** −1.8% and −0.4%, both inside their floors, with 8/12 and 7/12 wins. Impact on the small-get +
  small-put sum: −1.11% (paired per rep, ±2.56%, 7/12), 200.78 → 198.44 µs, which is −2.3 µs. Five of the six lanes
  lowered small-get (lane ratios 0.969-1.002, `raw/step6/merged-S/lanes.md`). Small-put lane ratios range 0.978-1.026,
  centred on 1. The profiles below show why the step cannot clear these floors: step 6 removes about 1.5 µs/op of
  metric work on v2-sync, which is 1.4-1.5% of the call.
- **v2-async (guard):** −4.1% and −4.4%, 11/12 wins each, beyond its floors. Impact on the sum: **−4.27%** (±2.25%,
  **12/12**), 329.05 → 314.93 µs, which is −14.1 µs. Under the amended rule v2-async no longer decides the verdict.
- **V1 control:** −1.0% and −0.6%, inside its floors, 7/12 and 8/12 wins. V1 impact on the sum is −0.83% (±2.24%, 7/12).
  V1 did not move beyond its floor, so plan 5.4's rerun condition does not apply.
- **A/B spreads against the floor:** these cells are wider than their null floors: v2-sync small-get (±3.30% against
  1.79%), V1 small-get (±2.97% against 1.96%) and v2-sync small-put (±3.13% against 3.00%). The other three cells are
  inside. The same cells were wider in step 5 (±3.97%, ±3.27%). The wide small-get spread has two rep pairs where
  step 5 ran high (r2 108.6, r5 108.3 µs; `tables.md`). Without those two pairs the small-get change would be smaller,
  not larger.

### Ops per application-CPU-second (1e6 / µs)
| client | small-get step 5 → step 6 | small-put step 5 → step 6 |
|---|---|---|
| V1 | 8,472 → 8,559 | 10,076 → 10,141 |
| v2-sync | 9,743 → 9,924 | 10,189 → 10,238 |
| v2-async | 6,042 → **6,301** | 6,115 → **6,401** |

### Remaining gap (V1 = mean of all 24 V1 runs per scenario: 117.44 + 98.92 = 216.36 µs)
| arm | client | small-get | small-put | sum | remaining gap | gap vs same-jar V1 |
|---|---|---:|---:|---:|---:|---:|
| step 5 (kept) | v2-sync | 102.64 | 98.14 | 200.78 | **−15.58 µs** | −16.50 |
| step 6 (reverted) | v2-sync | 100.77 | 97.67 | 198.44 | −17.92 µs | −17.00 |
| step 5 (kept) | v2-async | 165.51 | 163.54 | 329.05 | **+112.69 µs** | +111.77 |
| step 6 (reverted) | v2-async | 158.71 | 156.22 | 314.93 | +98.56 µs | +99.48 |
- **After the revert, the remaining gap is the step 5 arm's: v2-sync −15.6 µs and v2-async +112.7 µs.**
- v2-sync stays past parity, 7.2% below V1 on the sum. Small-get is 14.8 µs below V1 (102.64 against 117.44), and
  small-put is 0.8 µs below (98.14 against 98.92).
- This session's step 5 arm matches the step 5 session's step 5 arm. v2-sync measured −15.58 µs here against
  −16.15 µs there, and v2-async +112.69 µs against +109.55 µs. V1 is 0.24 µs higher this session (216.36 against 216.12).

## Metrics-on path (phase M: `--metrics`, small-get, 200k + 30k, 12 reps per arm)
The harness attaches `MetricsSupport.V2Publisher`, a real `MetricPublisher` that walks every collection, to the client.
Every M run log prints the 11 duration-metric families with `count=200,000` on v2-sync (for example
`ApiCallDuration`, `ConcurrencyAcquireDuration`, `TimeToFirstByte`), the same on both arms. The summary is
`paired_ab_summary.py summarize <M> --null runs/null/null-M-lanes6.json` (`metrics-on.md`).

| client | metric | step 5 | step 6 | Δ | floor (M null) | wins (step 6 lower)/N | spread | verdict |
|---|---|---:|---:|---:|---:|---:|---:|---|
| v2-sync | app CPU µs/op | 120.31 | 120.94 | +0.56% | 1.47% | 5/12 | ±2.4% | no measurable difference |
| v2-async | app CPU µs/op | 189.34 | 190.41 | +0.60% | 2.38% | 6/12 | ±2.2% | no measurable difference |
| v2-sync | process CPU µs/op | 121.5 | 122.2 | +0.6% | 1.44% | 4/12 | ±2.3% | no measurable difference |
| v2-async | process CPU µs/op | 195.2 | 197.0 | +1.0% | 3.51% | 5/12 | ±2.9% | no measurable difference |
| v2-sync | B/op | 42,684 | 42,666 | −0.04% | 0.89% | 7/12 | ±0.9% | no measurable difference |
| v2-async | B/op | 51,267 | 51,339 | +0.14% | 0.82% | 5/12 | ±0.4% | no measurable difference |
| v2-sync | mean latency µs | 163.4 | 164.2 | +0.5% | 1.35% | 5/12 | ±1.8% | no measurable difference |
| v2-async | mean latency µs | 209.4 | 210.8 | +0.7% | 1.67% | 5/12 | ±2.1% | no measurable difference |
- **The metrics-on path is unchanged.** Every cell is inside its M floor, and B/op is flat to within 0.14%. Plan 5.4
  asks for a report to the user only on a regression beyond the floor, and there is none.
- **Steady state in M:** v2-sync was steady in all 24 runs. v2-async was unsteady in step 5 reps 3, 5, 6 and 7, and in
  step 6 reps 2, 5, 9 and 12. Steady-only means are 188.84 µs (step 5, 8 runs) against 189.96 µs (step 6, 8 runs), with
  latency 209.06 against 209.94 µs. These agree with the all-run means.
- **Lanes:** no lane is a consistent outlier (`raw/step6/merged-M/lanes.md`). Lane ratios are 0.990-1.024 (v2-sync)
  and 0.992-1.035 (v2-async).
- **What metrics cost with a publisher:** v2-sync small-get costs 120.3 µs/op with a publisher against 102.6 without
  (step 5 arms), so publishing metrics adds about 18 µs/op. Racecar measured the same 18 µs (97 against 79). Step 6
  changes only the no-publisher side.
- **Local check of the metric set** (`jars/step6/provenance.md`): with `--metrics`, both jars publish the same 11
  metric names. The counts are the same on v2-sync. On v2-async they are the same except `ServiceCallDuration`
  (1,998 on step 5 against 1,996 on step 6, of 2,000), a shortfall the step 5 jar shows too.

## Other metrics (paired, step 6 vs step 5; floors from the 6-lane null)
| scenario | client | whole-process CPU µs/op (Δ, floor) | B/op (Δ, floor, wins) | mean latency µs (Δ, floor) |
|---|---|---|---|---|
| small-get | V1 | 119.58 → 118.37 (−0.99%, 1.96%) | 40,539 → 40,540 (+0.00%, 0.54%, 6/12) | 160.15 → 159.39 (−0.46%, 1.44%) |
| small-get | v2-sync | 103.58 → 101.67 (−1.78%, 1.83%) | 32,594 → 32,013 (**−1.77%**, 0.81%, 10/12) | 145.81 → 143.59 (**−1.49%**, 1.31%) |
| small-get | v2-async | 170.46 → 162.96 (**−4.35%**, 3.89%) | 40,714 → 39,732 (**−2.41%**, 0.21%, 12/12) | 186.95 → 181.90 (**−2.66%**, 2.61%) |
| small-put | V1 | 100.58 → 99.98 (−0.55%, 3.06%) | 37,027 → 36,964 (−0.17%, 0.76%, 7/12) | 141.62 → 141.13 (−0.31%, 2.55%) |
| small-put | v2-sync | 98.94 → 98.48 (−0.40%, 2.98%) | 27,019 → 26,404 (**−2.26%**, 0.36%, 12/12) | 141.57 → 141.64 (+0.10%, 2.42%) |
| small-put | v2-async | 167.96 → 160.30 (**−4.51%**, 3.64%) | 33,062 → 32,074 (**−2.99%**, 0.21%, 12/12) | 185.31 → 179.12 (**−3.31%**, 2.98%) |
- **Whole-process CPU** (JIT, GC and VM threads included) tracks application CPU within 0.3 points on every cell.
- **Allocation** falls by 581 and 615 B/op on v2-sync and by 982 and 988 B/op on v2-async, beyond the floors on every
  V2 cell (10/12 to 12/12 wins). V1 is flat.
- **Latency:** v2-sync small-get −1.5% is just beyond its 1.31% floor, and v2-sync small-put is flat. v2-async is
  −2.7% and −3.3%, beyond its floors. V1 is flat.

## steady_state and latency
| scenario | client | runs | steady_state=false |
|---|---|---:|---|
| small-get, small-put | V1, v2-sync | 24 each | none |
| small-get | v2-async | 24 | step 5 reps 2, 3, 4, 6, 7, 8, 9, 11, 12; step 6 rep 12 |
| small-put | v2-async | 24 | step 5 reps 1, 2, 5, 7, 9, 10, 11; step 6 reps 2, 3, 4, 8, 9, 11 |
- V1 and v2-sync were at steady state in every run, so the gate cells are not affected.
- **v2-async reached steady state more often with step 6.** On small-get, 11 of 12 step 6 runs were steady, against 3 of
  12 step 5 runs. Mean JIT time per run fell from 806 to 682 ms on small-get and from 750 to 679 ms on small-put. GC
  time fell from 56 to 48 ms on small-get and was flat on small-put. The same counters for v2-sync and V1 moved by no
  more than 5 ms. This fits the change: with fewer future stages and decorators per call, the JIT has less code to
  compile, so the async call reaches its compiled form sooner.
- Steady runs only (app CPU / latency µs), v2-async: small-get step 5 (3 runs) 169.63 / 189.90 against step 6
  (11 runs) 158.73 / 181.89; small-put step 5 (5 runs) 162.04 / 184.00 against step 6 (6 runs) 159.00 / 182.27. The
  steady-only small-put change (−1.9%) is smaller than the all-run change (−4.4%). Part of the all-run v2-async gain
  therefore comes from earlier JIT convergence and not only from the per-call work removed. Latency over all runs:
  −2.66% (10/12) and −3.31% (10/12).

## Mechanism (equal-op profiles)
**Method.** Each (client, scenario) case ran in its own lane (lanes 0-3, the S-phase pins, ports and TUNE). Both arms of
a case ran back to back in that lane, with the arm order alternated by lane and mode and `--warmup-mode fixed`:
alloc 35,000 + 5,000 ops; cpu 300,000 + 30,000 ops, 10 ms interval. Values are per op over warmup + measured ops, from
the whole client JVM. A single profile per arm has no floor: it shows where the cost moved, and the S phase measures how
much. Data: `raw/step6/P/results.csv`; script `profiles-diff/frame_us.sh`.

**Attribution.** H8 removes work that sits inside wrapper frames such as `MetricUtils.measureDurationUnsafe`, whose
inclusive time is mostly the marshalling or HTTP call they time (77.5 → 13.5 µs/op inclusive on v2-sync small-get).
Inclusive frame totals therefore do not measure H8. `profiles-diff/sdk_self.py` charges each sample to its deepest SDK
frame instead: the SDK method closest to the leaf, plus the JDK and native code that method calls. Under this
attribution `System.nanoTime` is charged to the metric method that called it. This is the same "own frames plus the JDK
they call" measure that racecar's H8 phase used.

### CPU (`profiles-diff/frame-us.md`, `*-cpu-frame_diff.txt`)
| µs/op (cpu profile, deepest SDK frame) | sync get | sync put | async get | async put |
|---|---|---|---|---|
| all non-JIT/GC threads (one run per arm) | 127.2 → 117.8 | 113.3 → 108.8 | 192.0 → 183.8 | 170.6 → 173.4 |
| **H8 metric-work methods, sum** | **1.88 → 0.42** | **1.88 → 0.36** | **3.21 → 0.82** | **2.73 → 0.85** |
| of which `MetricUtils.measureDuration(Unsafe)`/`reportDuration`/`measureAndReport` | 0.81 → 0.21 | 0.48 → 0.06 | 0.60 → 0.06 | 0.48 → 0.06 |
| of which Apache 5 lease timing (`InstrumentedConnectionRequest`) | 0.42 → 0.00 | 0.30 → 0.09 | — | — |
| of which byte counting (`BytesReadTrackingInputStream`, `TrackingContentStreamProvider`, tracking publishers and handlers) | 0.30 → 0.03 | 0.48 → 0.00 | 0.66 → 0.15 | 0.78 → 0.15 |
| of which attempt start-time and stage bookkeeping (`resetApiCallAttemptStartNanoTime`, attempt stages) | 0.03 → 0.03 | 0.09 → 0.00 | 1.03 → 0.00 | 0.63 → 0.00 |
| clock reads anywhere in the stack (`nanoTime`, `Instant.now`; inclusive) | 2.0 → 1.2 | 1.6 → 1.1 | 3.2 → 2.5 | 3.3 → 2.1 |
| S phase app CPU Δ (12 reps) | −1.87 | −0.47 | −6.80 | −7.32 |
- **The metric work is gone where H8 says it should be.** Every timed `measureDuration` and `reportDuration` site, the
  Apache 5 lease timing, the byte-counting decorators and the attempt start-time bookkeeping fall to 0 or close to 0.
  What remains (0.36-0.85 µs) is the code that still runs: `measureAndReport`'s own frame, the generated
  `publishMetrics` call, which loops over an empty list, `forwardExceptionTo` on the async call chain (0.48-0.55 µs,
  flat), and the decorators that also do non-metric work.
- **v2-sync: the mechanism is 1.45-1.52 µs/op**, which is 1.4-1.5% of a 100 µs call. That is below the 1.79% small-get
  floor and half the 3.00% small-put floor. The S result (−1.87 and −0.47 µs) is the same size as the mechanism on
  small-get. On small-put it is a third of it, inside the noise. Even a perfectly measured −1.5% could not pass
  small-put's floor, so step 6 cannot pass the v2-sync gate in this layout. Racecar's sync H7 profile showed the same
  size of work, 1.36 µs/op.
- **v2-async: the mechanism is 2.39 and 1.88 µs/op**, a third of the S change (−6.8, −7.3 µs). The rest comes from
  sources outside these frames: the faster JIT convergence above (steady-only small-put −1.9%), fewer `CompletableFuture`
  stages per call (`MakeAsyncHttpRequestStage.doExecuteHttpRequest` allocation falls 406 → 118 B/op on small-get), and
  less GC.
- **The per-arm profile totals are one-run values**, with the known per-run swings: −9.5 µs on sync get against −1.9 in
  S, and +2.8 µs on async put against −7.3 in S. The largest non-metric movers (`FastV4HeaderSigner.sign` +1.4/+1.8 µs,
  `Apache5SdkHttpClient.executeOpen` −1.0 µs) are frames that step 6 does not touch, and their changes come from JIT
  inlining differences between runs.
- **Kept on purpose, measured:** the coder kept the request rebuild around the body provider in `MakeHttpRequestStage`
  (6a decision; racecar dropped it). On v2-sync it costs about 0.1 µs/op and 250-370 B/op in both arms, so keeping it
  does not explain the sync miss.

### Allocation (`profiles-diff/mechanism-alloc.md`, `*-alloc_diff.txt`, `profile-categories.md`)
| B/op (alloc profile, deepest SDK frame) | sync get | sync put | async get | async put |
|---|---:|---:|---:|---:|
| S phase B/op Δ (12 reps) | −581 | −615 | −982 | −988 |
| profile total Δ (one run per arm) | −131 | +826 | −2,477 | −2,215 |
| H8 metric-work sites, sum | 419 → 79 (−341) | 367 → 79 (−288) | 1,769 → 1,062 (−708) | 1,783 → 957 (−826) |
- **On v2-sync**, these sites drop to zero: `MetricUtils.reportDuration`, its lambda, `measureDuration(Unsafe)`,
  `MetricCollectingHttpResponseHandler.collector`, `HandleResponseStage.collectMetrics`, the attempt stage's
  `resetBytesRead`/`resetBytesWritten` (`RequestBodyMetrics` and its `AtomicLong`s) and the Apache 5 lease's `Instant`.
- **On v2-async**, the attempt stage's `whenComplete` (131 B/op), the generated `publishMetricsWhenComplete` stage
  (131 B/op → 0), `reportDuration` (157 → 0), the tracking publisher and handler decorators (39 B/op each → 0) and part
  of `forwardExceptionTo` (−170 B/op) fall. On small-get, `MakeAsyncHttpRequestStage.doExecuteHttpRequest` falls by another
  288 B/op (406 → 118), where the no-metrics path no longer chains a `whenComplete` onto the HTTP client's future.
- The mechanism sums are 47-59% of the S change on v2-sync and 72-84% on v2-async. Alloc samples here are coarse, at
  about 13 B/op per sample (`alloc_diff` sites move in multiples of 13). The profile totals swing by ±800 B/op run to
  run (sync put +826 against −615 in S). The S B/op (10/12 to 12/12 lower on every V2 cell) is the measured amount.
- **Categories** (`profile-categories.md`): the `pipeline-framework` group, which holds the metric stages and wrappers,
  allocates less on all four cases: 10,394 → 9,660 and 9,568 → 9,241 B/op on v2-sync, and 11,338 → 9,542 and
  11,167 → 9,922 B/op on v2-async. The tool has no metrics group, and its groups are one-run values.

## Comparison with the pre-run estimates (brief)
| | estimate | measured | miss |
|---|---|---|---|
| V1 sum | 211.1 | 216.36 | +5.3 |
| step 6 v2-sync small-get / small-put | ~91 / ~86 | 100.77 / 97.67 | +9.8 / +11.7 |
| step 6 alone, v2-sync sum | ≈ −7 µs (−28 → −35; plan: ≈ −3/−4 µs per op) | **−2.34 µs** (−1.11%) | +4.7 (smaller) |
| step 6 v2-sync gap | −35 | −17.92 (step 6 arm) | **+17.1** |
| step 6 alone, v2-async sum | ≈ −9 µs (+100 → +91) | −14.12 µs (−4.27%) | −5.1 (larger) |
| step 6 v2-async gap | +91 | +98.56 (step 6 arm) | +7.6 |
| gap after the revert (last kept state) | — | v2-sync −15.58, v2-async +112.69 | — |
- **v2-sync gap, +17.1 µs miss.** The estimate's v2-sync sum is 211.1 − 35 = 176.1 µs.
  - +17.7 µs is inherited from before step 6. The step 5 arm measures 200.78 µs here against the brief's step 5 level
    of 211.1 − 28 = 183.1 µs. The step 5 record explains that miss: stock master costs more than assumed, serde gained
    less, and H4 removed less than racecar did.
  - +4.7 µs because step 6 removed 2.3 µs where the brief expected about 7.
  - −5.3 µs because V1 is 5.3 µs higher than the brief assumed, which makes the gap more negative.
  - 17.7 + 4.7 − 5.3 = 17.1 µs.
- **Why step 6 alone is smaller than the estimate on v2-sync.** The estimate is racecar's paired H8 result on v2-sync,
  −3.7% and −5.1%, which is −3.0 and −4.1 µs (`project_racecar_summary.md`, Phase H8). Racecar's own mechanism table
  shows less: self time in the sync metric machinery fell from 1.36 to 0.91 µs/op, a 0.45 µs/op change. Racecar
  credited the rest to no longer rebuilding the request around the body provider. Here that rebuild was kept, and it
  costs about 0.1 µs/op in both arms, so it does not account for the difference either. Racecar's paired result was
  larger than the work its profiles show removed. This step's profiles find 1.9 µs/op of sync metric work on the stock
  pipeline at step 5 and show 1.5 of it removed. The measured −1.87 µs on small-get matches that. On sync, H8 removes
  about 1.5 µs/op, not 3-4.
- **v2-async gap, +7.6 µs miss:**
  - +18.0 µs is inherited. The step 5 arm is 329.05 µs here against the brief's step 5 level of 311.1 µs (gap +100).
  - −5.1 µs because step 6 removed 14.1 µs where about 9 was expected. That comes from the faster JIT convergence and
    fewer future stages described above.
  - −5.3 µs from V1.
  - 18.0 − 5.1 − 5.3 = 7.6 µs.

## Verdict
**Keep rule (branch README, `optimization_experiment.py verdict V1P-6`, targets `targets.json` V1P-6 = v2-sync app CPU
on small-get and small-put): REVERT, suggested decision Rejected.** Both targets fail:
- v2-sync small-get: −1.8% is within the 1.8% floor (−1.76% against 1.79%).
- v2-sync small-put: −0.4% is within the 3.0% floor.

The other conditions pass:
- no guard regresses (V1 app CPU −1.0% and −0.6%; v2-async app CPU −4.1% and −4.4%; every B/op guard falls or is flat);
- every case has a floor, all 144 S runs and 48 M runs are ok, and every run reports the one harness commit
  `2f2c5aa5fd2`;
- the V1 control stayed inside its floors, so no rerun is called for;
- the metrics-on (M) check shows no regression (+0.6%, inside the 1.47% and 2.38% floors).

**Decision: REVERT, applied.** `git -C .worktrees/v1-parity revert --no-commit e866e7e0e44 dabb4fb9029 2662510ceb4`,
committed as **`8972f8a95f5`** `revert: undo step 6 H8 after REVERT` on `feature/pov/v1-parity` (not pushed). The
commit message cites this record. The reverted tree equals `804725d3f81`'s tree (`git diff 804725d3f81 HEAD` is empty):
the step 5 jar's code plus the step 5 docs commit, both built and tested before, so no build was rerun. The revert also
removes the three step 6 changelog entries.
- **Baseline for step 7:** the step 5 jar, `jars/step5/jars/step5.jar` (`sdk.commit` `3a2aefbe1f0`, sha256
  `c2de3693…f658`, host name `e2e-3a2aefbe1f06-c2de3693241c.jar`).
- **The step 6 jar stays for the ladder** at `jars/step6/jars/step6.jar` (`e866e7e0e44`). Its rung is marked reverted
  (plan 5.5).
- **What the revert gives up:** v2-async −4.3% on the sum (12/12), and about 600 B/op on v2-sync and 1,000 B/op on
  v2-async. Under the amended rule these do not count toward the verdict. The change is easy to restore:
  `git revert 8972f8a95f5`. Whether to restore it for its v2-async gain, or to try it again in step 9's allocation-judged
  bundle (whose `forwardExceptionTo` change, 9f, overlaps 6c), is a decision for the user. This session did not make it.
- **Decision rows:**
  - Task-local `decisions.yaml` V1P-6 is now `Rejected` (component `—`), with the numbers and `ab_record`.
  - In the branch's `docs/design/schema-serde/racecar-decisions.yaml`, the `H8` row was updated by hand per the README
    (see "Applied on the carrying branch").

## Arms and jars
| arm | sdk.commit | what it is | jar sha256 | host name |
|---|---|---|---|---|
| step5 | `3a2aefbe1f06107e57365caa13a70a40925ec524` | `feature/pov/v1-parity`: step 4 + 5a + 5b + 5c (last kept state) | `c2de3693241cbc983191da6081bf2d58b3ee1c406d206bf0a60b91ebbdb9f658` | `e2e-3a2aefbe1f06-c2de3693241c.jar` |
| step6 | `e866e7e0e442ef425c15bd3da3d7da7d4f01cac5` | `feature/pov/v1-parity` head before the revert: step 5 + docs `804725d3f81` + 6a + 6b + 6c | `a1888c32929853db46fa1d8a9f2f86517e96459c8602858388f29e5d7c9b1238` | `e2e-e866e7e0e442-a1888c329298.jar` |
- **Step 5 jar:** the exact bytes the step 5 A/B ran on (`jars/step5/jars/step5.jar`), not rebuilt.
- **Step 6 jar:** built this session by `jars/build-step6.sh` (plan 4.1's recipe) from `.worktrees/v1-parity` (clean,
  HEAD `e866e7e0e44`), JDK 21.0.2, `PAIRED_AB_SDK_MODULES=':bom-internal,:codegen-maven-plugin,:dynamodb,:apache5-client,:aws-crt-client'`,
  `AWS_SDK_UA_APP_ID` unset. `paired-ab.sh --null step6=<sha> --build-only` ran `clean install -P quick -am` in a fresh
  detached worktree with its own fresh `-m2` repository. That kept `codegen-maven-plugin` in the reactor, cleaned and
  built it with the 6c `codegen` change, and generated DynamoDB with it ("Generating DynamoDb schemas as shapeLocal").
  The harness was then built against that SDK. BUILD SUCCESS, 49 s. Kept for the ladder at `jars/step6/jars/step6.jar`;
  the build worktree and its `-m2` were removed after the checks passed.
- **Harness:** both jars have `git.commit=2f2c5aa5fd2d7a109a69700f1e586ec2825940ed` (the shared V1 harness commit, the
  same for steps 0-6) and `git.dirty.files=0`. All 192 runs (S and M) reported harness commit `2f2c5aa5fd2`.
- **Provenance before deploy** (`jars/step6/provenance.md`):
  - `jars/check-provenance.sh step6`: `sdk.commit`, sha256 and `phase=step6` as in the table. Present: 82 `codecs/`
    entries, `FastV4HeaderSigner`, `CrtRequestAdapter$CrtHeaderArrayBuilder` and the V1 client.
  - `jars/step6/jar-diff-vs-step5.txt` (entry-by-entry CRC): no entries added or removed, 20 changed. Every changed
    class belongs to a class the three commits touch: 14 sdk-core classes (6a), 3 Apache 5 classes (6b), and the
    generated `DefaultDynamoDbAsyncClient` and `DefaultDynamoDbStreamsAsyncClient` plus `utils/CompletableFutureUtils`
    (6c). No sync client or model class changed.
  - **Generated code (stale-plugin gotcha):** `javap` shows the jar's `DefaultDynamoDbAsyncClient.publishMetricsWhenComplete`
    starting with `List.isEmpty()` and an early `areturn`, which is the 6c shortcut.
  - Local smoke (`jars/step6/smoke.txt`): v1, v2-sync and v2-async on small-get, small-put and batch-get, all RESULT
    lines ok; pipelines `V1`, `SYNC SCHEMA` (apache5), `ASYNC SCHEMA` (crt). A local `--metrics` smoke on both jars
    gave the same 11 metric names (`jars/step6/smoke/metrics-*.log`).
  - On the host, the sha256 and `benchmark-provenance.properties` of both jars were checked again before the session
    (`raw/host-provenance.txt`), and the session printed both jars' properties at start (`raw/session-log.txt`).
  - Run pipelines: `schema` + `v1` in both arms.

## Settings and session
- **Phase S:** each lane ran `paired-ab.sh --jar step5=... --jar step6=...` with clients v1, v2-sync and v2-async,
  scenarios small-get and small-put, 200,000 iterations and 30,000 warmup, 2 reps per lane with the arm order reversed
  on the even rep, concurrency 1, the lane's pins and port, and client and server JVM
  `-Xms2g -Xmx2g -XX:+AlwaysPreTouch -XX:ParallelGCThreads=4 -XX:CICompilerCount=4`. 144/144 runs ok.
- **Phase M:** the same with `--metrics --clients v2-sync,v2-async --scenarios small-get`, as in the M null
  (`sessions/null-B-lanes6.sh`). 48/48 runs ok.
- The lanes were merged with `tools/merge_lanes.py`: S with `--null runs/null/null-merged.json`, M with
  `--null runs/null/null-M-lanes6.json`. Neither phase had a consistent outlier (`raw/step6/merged-{S,M}/lanes.md`).
- **Phase P:** as described under Mechanism. `jfrconv` ran on CPUs 48-63 after all profile runs.
- **Host:** Corretto 25.0.5.1 on c6g.metal `i-0f22f0c3252d27c55` (Neoverse-N1, 64 cores).
- **Session `step6-20261201-175832`** (`sessions/step6.sh`, derived from `sessions/step5.sh` with the arms swapped and
  phase M added): 17:58:43Z to 18:32:28Z. Phase S took 21.8 min (to 18:20:31Z), phase M 8.6 min (to 18:29:07Z), and
  phase P 3.3 min. Every lane exited 0, and `EXPERIMENT_EXIT=0`.
- **During the session:**
  - The session held `~/bench.lock`. No other java process ran: none before the start (`raw/host-provenance.txt`) and
    none after the end (`raw/host-after-session.txt`).
  - I polled only with `e2e-remote.sh wait`/`log` and did nothing else on the host. The local `--metrics` smoke ran on
    the laptop.
  - Memory peaked at 26 GiB used (java RSS 26.2 GiB across 12 JVMs, `raw/step6/mem.log`). `free -g` showed 0 GiB used
    before and after.
- **Host access:** the host sits in a private subnet with no public IP. VPC Block Public Access is `block-ingress`, and
  SSH is tunneled through SSM (`ACCESS.md`).
  - The security group `sg-099d1992a25266d3d` had **no** inbound rules before and after the session
    (`raw/sg-before.json`, `raw/sg-after.json`). Egress is tcp/443 only.
  - There was no older IP rule to remove. I did not add a /32 SSH rule for the caller's IP. With no public IP and BPA
    blocking ingress, nothing could reach such a rule, and SSM needs no inbound rule. This keeps the group closed, the
    same choice as the earlier records.
  - Lifecycle: `host.sh up` (NAT `nat-0b74442bb1e647f41`, EIP `eipalloc-01ac77f40aa910af8`; `host-up.log`), then
    `host.sh down` (`host-down.log`). See "Host stopped" below.

## Files (this directory)
- `tables.md`: `tools/step_table.py` output for S (every metric, floors, per-rep app CPU, steady-only means, gap and
  impact).
- `verdict.md`: `optimization_experiment.py verdict V1P-6 --null runs/null/null-merged.json --ab
  raw/ab-feature-candidate.json --targets targets.json --yaml decisions.yaml` (REVERT).
- `metrics-on.md`: `paired_ab_summary.py summarize raw/M-feature-candidate.json --null runs/null/null-M-lanes6.json`.
  `raw/m_steady.py` prints the M per-rep values and steady_state flags.
- `raw/ab-feature-candidate.json`, `raw/M-feature-candidate.json`: the merged S and M paired-ab.json with arms
  relabelled `feature`/`candidate` (`tools/relabel_arms.py`).
- `raw/step6/{S,M}/lane<L>/<run>/`: `paired-ab.json`, `params.tsv`, `arms.tsv`, `runs.tsv`, `logs/`, `summary.md` per
  lane. `raw/step6/merged-{S,M}/{paired-ab.json,lanes.md}` are the lane merges.
- `raw/step6/P/`: the profiles (`step5/`, `step6/`: `.jfr`, `.collapsed`, `.log`), `results.csv` (the four lane CSVs
  concatenated) and `lane<L>.log`. `raw/profiles/{alloc,cpu}/` is the split by `tools/split_profiles.py`.
- `profiles-diff/`: `frame_us.sh` → `frame-us.md` and `mechanism-alloc.md` (both from `sdk_self.py`, the
  deepest-SDK-frame attribution, plus `frame_us.py`), and `*-cpu-frame_diff.txt` and `*-alloc_diff.txt`.
  `profile-categories.md` is `e2e_profile_categories.py --arms step5,step6`.
- `raw/step6/sessions/step6-20261201-175832/`: `session.sh`, `session.log`, `state` and the repo snapshot. Also in
  `raw/`: `step6/{host-info,host-before,host-after}.txt`, `step6/mem.log`, `session-log.txt`, `host-provenance.txt`,
  `host-after-session.txt`, `sg-before.json` and `sg-after.json`. In this directory: `host-up.log` and
  `host-down.log`.
- To regenerate: `python3 tools/step_table.py steps/step6/raw/step6/merged-S/paired-ab.json
  steps/null/raw/null-lanes6/merged/paired-ab.json` and `bash steps/step6/profiles-diff/frame_us.sh`.

## Applied on the carrying branch
After the REVERT, plan 5.4's "Apply the decision by hand" ran for this step on top of the revert commit `8972f8a95f5`.
This record was copied to `docs/design/schema-serde/optimizations/V1P-step6.md`. The `H8` row in
`docs/design/schema-serde/racecar-decisions.yaml` became `Rejected` with `component: "—"`, as the verdict suggests. The
measured numbers were added to its reason, and the row gained `ab_record: "optimizations/V1P-step6.md"` and a note
with the v2-async and metrics-on results. `racecar-decisions.md` was regenerated with `racecar_decisions.py` and
checked with `--check`. The commit is `docs(schema-serde): record the step 6 A/B` on
`feature/pov/v1-parity`, and it is not pushed. Its sha and checks are in the step's final report. No other row changed.

## Host stopped
`host.sh down` stopped the instance (never terminated), and `describe-instances` reports `stopped`. The script deleted
NAT `nat-0b74442bb1e647f41` and released EIP `eipalloc-01ac77f40aa910af8` (`host-down.log`). Afterwards no NAT gateway
(pending or available) remained in the VPC, and the account had no EIP in us-east-1. The private route table's
0.0.0.0/0 route points at the deleted NAT (`blackhole`) until the next `net.sh up` replaces it, as after earlier
sessions.
