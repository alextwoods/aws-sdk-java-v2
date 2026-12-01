> Copied from the v1-parity roadmap task record (`.agents/tasks/v1-parity-roadmap/steps/step5/record.md`, not in
> the repository). Relative file paths below are relative to that task directory.

# Step 5 record: H4 auth-scheme and sign-request plumbing against step 4
This record covers a paired A/B of the step 4 jar (`28de6e318a0`, the last kept state per `steps/step4/record.md`)
against the step 5 jar (carrying branch `feature/pov/v1-parity` head `3a2aefbe1f0`: step 4 + 5a `34055c05b90`
placeholder auth scheme built once per client, 5b `b6222fa86cb` sign request reads signer properties through the
`AuthSchemeOption`, 5c `3a2aefbe1f0` `InterceptorContext.withHttpRequest`). V1 ran in both jars as the control. The
roadmap numbers come from the ladder session; the numbers here are per-step evidence.

**Layout: 6 concurrent pinned lanes, 2 reps per lane, 12 reps per arm** (plan 5.2a and the AMENDMENT of 2026-11-30, the
layout of steps 3 and 4). Lane L pins its mock server to cores `8L..8L+3` and its client JVM to `8L+4..8L+7`, port
`19080+L`; cores 48-63 stay idle. The floors are therefore the **6-lane floors** (`steps/null/raw/null-lanes6`; verdict
input `runs/null/null-merged.json`), not the serial floors in `steps/null/record.md`. The brief's "16 + 16 cores, 7-9
reps" is the serial layout, which the user's lane decision replaced from step 3 onward.

**Verdict: KEEP (user override).** The keep rule (`optimization_experiment.py verdict V1P-5`, `verdict.md`) returned
REVERT on one target out of four: v2-async small-put fell −3.47% against a 3.84% floor (11/12 wins). The user kept the
step because v2-sync is the parity gate and passed beyond its floors at 12/12 (−6.9% and −6.5%), while v2-async
small-put moved the same way but fell 0.37 pp short of its floor. No guard regressed, the V1 control stayed inside its
floors, and no lane was an outlier. No revert. **The step 5 jar (`jars/step5/jars/step5.jar`, `3a2aefbe1f0`) is the
baseline for step 6.**

## Result (application-thread CPU per op, mean of 12 reps per arm)
| scenario | client | step 4 µs/op | step 5 µs/op | Δ µs | Δ | floor (6 lanes) | beyond floor by | wins (step 5 lower)/N | spread |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| small-get | V1 | 117.76 | 118.03 | +0.27 | +0.30% | 1.96% | (inside) | 5/12 | ±3.27% |
| small-get | v2-sync | 108.92 | 101.37 | −7.55 | **−6.86%** | 1.79% | 5.07 pp | 12/12 | ±3.97% |
| small-get | v2-async | 170.62 | 164.67 | −5.95 | **−3.43%** | 3.22% | 0.21 pp | 11/12 | ±3.26% |
| small-put | V1 | 98.62 | 97.83 | −0.79 | −0.76% | 3.03% | (inside) | 7/12 | ±2.42% |
| small-put | v2-sync | 105.42 | 98.61 | −6.81 | **−6.45%** | 3.00% | 3.45 pp | 12/12 | ±2.51% |
| small-put | v2-async | 166.84 | 161.00 | −5.84 | −3.47% | 3.84% | (inside by 0.37 pp) | 11/12 | ±1.88% |

Δ is the mean of the per-rep paired ratios minus 1. The floor is `max(|ratio − 1|, spread)` from the 6-lane null.
- **v2-sync (the gate):** −6.9% on small-get and −6.5% on small-put, 12/12 wins on both, 3.5-5.1 points beyond the
  floors. Impact on the small-get + small-put sum: **−6.69%** (paired per rep, ±1.82%, 12/12), 214.33 → 199.98 µs,
  which is −14.4 µs. This is the largest single-step change of the roadmap so far.
- **v2-async:** −3.4% and −3.5%, 11/12 wins each. Small-get is 0.21 points beyond its 3.22% floor; small-put is 0.37
  points inside its 3.84% floor. Impact on the sum: −3.48% (±1.65%, **12/12**), 337.46 → 325.67 µs, −11.8 µs. The
  v2-async small-put floor is the widest S floor (set by the null's ±3.84% spread, which included unsteady runs). This
  A/B's spread on that cell is ±1.88%, half the floor.
- **V1 control:** +0.3% and −0.8%, inside its floors, 5/12 and 7/12. V1 impact on the sum −0.20% (±2.37%, 6/12).
- **A/B spreads against the floor:** v2-sync small-get (±3.97% against 1.79%), V1 small-get (±3.27% against 1.96%) and
  v2-async small-get (±3.26% against 3.22%) are wider than their null floors; the other three cells are inside. The
  v2-sync small-get change (−6.86%) is beyond both its floor and its own spread, and every one of its 12 reps fell
  (per-rep ratios 0.85-0.99, `tables.md`). The lane ratios (`raw/step5/merged-S/lanes.md`) range 0.919-0.956 on that
  cell, so no single lane drives the spread.

### Ops per application-CPU-second (1e6 / µs)
| client | small-get step 4 → step 5 | small-put step 4 → step 5 |
|---|---|---|
| V1 | 8,492 → 8,472 | 10,140 → 10,221 |
| v2-sync | 9,181 → **9,865** | 9,486 → **10,141** |
| v2-async | 5,861 → **6,073** | 5,994 → 6,211 |

### Remaining gap (V1 = mean of all 24 V1 runs per scenario: 117.90 + 98.23 = 216.12 µs)
| arm | client | small-get | small-put | sum | remaining gap | gap vs same-jar V1 |
|---|---|---:|---:|---:|---:|---:|
| step 4 | v2-sync | 108.92 | 105.42 | 214.33 | −1.79 µs | −2.04 |
| step 5 | v2-sync | 101.37 | 98.61 | 199.98 | **−16.15 µs** | −15.89 |
| step 4 | v2-async | 170.62 | 166.84 | 337.46 | +121.34 µs | +121.08 |
| step 5 | v2-async | 164.67 | 161.00 | 325.67 | **+109.55 µs** | +109.81 |
- **v2-sync is past parity:** −16.15 µs on a 216 µs sum is −7.5%.
- **v2-sync small-get** is 16.5 µs **below** V1 (101.37 against 117.90).
- **v2-sync small-put** is now 0.4 µs **above** V1 (98.61 against 98.23), inside the floor. Before step 5 it was 7.2 µs
  above, so small-put is at parity too.
- The step 4 arm here (−1.79 µs) matches the step 4 session's step 4 arm (−1.80 µs). V1 is 0.5 µs lower this session.

## Comparison with the pre-run estimates (brief)
| | estimate | measured | miss |
|---|---|---|---|
| V1 sum | 211.1 | 216.12 | +5.0 |
| step 5 v2-sync small-get / small-put | ~94 / ~90 | 101.37 / 98.61 | +7.4 / +8.6 |
| step 5 alone, v2-sync sum | ≈ −17 µs (−11 → −28; plan: ≈ −8/−9 µs per op) | **−14.36 µs** (−6.69%) | +2.6 (smaller) |
| step 5 v2-sync gap | −28 | **−16.15** | **+11.9** |
| step 5 alone, v2-async sum | ≈ −14 µs (+114 → +100) | −11.79 µs (−3.48%) | +2.2 (smaller) |
| step 5 v2-async gap | +100 | **+109.55** | **+9.6** |
- **v2-sync gap, +11.9 µs miss:**
  - +9.2 µs inherited from before step 5. The step 4 arm measures −1.79 µs here against the brief's −11 for step 4;
    the step 4 record explains that miss (stock master costs more than assumed, serde gained less, V1 is 5 µs higher).
  - +2.6 µs because step 5 removed 14.4 µs where the brief expected about 17.
  - 9.2 + 2.6 = 11.9 µs. The per-scenario misses (+7.4, +8.6 µs) have the same two parts: the step 4 arm starts 6-8 µs
    above the brief's step 4 level (step 3's ~103/~98 minus about 1 µs), and step 5 removes a little less than the
    brief expected.
- **Why step 5 alone is smaller than the estimate.** The estimate is racecar's H4 result (−9.1% and −7.9% sync,
  −4.0% and −5.5% async, plus −1.8% and −1.3% for `7fe1f0973d4`) on racecar's straight-line pipeline. Here the stock
  pipeline still rebuilds part of the auth-scheme option graph per call outside the code H4 changes:
  `DefaultAuthSchemeOption.toBuilder` keeps 0.6-0.8 µs/op and 340-540 B/op (from `AuthSchemeResolver` merging the
  pre-existing scheme properties), and `DefaultAuthSchemeOption.<init>` keeps about 170 B/op of its HashMaps, where
  racecar's H4 table shows 0 (`project_racecar_summary.md`, Phase H4). That remaining work is what step 9's H7
  (auth-scheme resolution cache) targets. Racecar measured H4 at −9.1%/−7.9% sync and −4.0%/−5.5% async, and
  `7fe1f0973d4` at another −1.8% sync and −1.3% async; this step's −6.9%/−6.5% and −3.4%/−3.5% are about two thirds
  of that combined change.
- **v2-async gap, +9.6 µs miss:** +7.3 µs inherited (step 4 arm +121.34 against the brief's +114) and +2.2 µs because
  step 5 removed 11.8 µs where about 14 was expected. 7.3 + 2.2 = 9.6 µs. The lane layout's effect on v2-async
  (+6.9 µs, step 3 record) is part of the inherited amount.

## Other metrics (paired, step 5 vs step 4; floors from the 6-lane null)
| scenario | client | whole-process CPU µs/op (Δ, floor) | B/op (Δ, floor, wins) | mean latency µs (Δ, floor) |
|---|---|---|---|---|
| small-get | V1 | 119.27 → 119.61 (+0.35%, 1.96%) | 40,443 → 40,542 (+0.25%, 0.54%, 2/12) | 159.97 → 159.73 (−0.12%, 1.44%) |
| small-get | v2-sync | 109.78 → 102.28 (**−6.76%**, 1.83%) | 35,241 → 32,536 (**−7.67%**, 0.81%, 12/12) | 152.04 → 144.88 (**−4.65%**, 1.31%) |
| small-get | v2-async | 175.93 → 169.90 (−3.38%, 3.89%) | 43,007 → 40,721 (**−5.31%**, 0.21%, 12/12) | 192.25 → 186.63 (**−2.89%**, 2.61%) |
| small-put | V1 | 100.02 → 99.22 (−0.76%, 3.06%) | 37,031 → 36,929 (−0.27%, 0.76%, 9/12) | 140.54 → 140.22 (−0.20%, 2.55%) |
| small-put | v2-sync | 106.34 → 99.42 (**−6.51%**, 2.98%) | 29,959 → 27,161 (**−9.34%**, 0.36%, 12/12) | 148.98 → 142.64 (**−4.25%**, 2.42%) |
| small-put | v2-async | 171.79 → 165.66 (−3.54%, 3.64%) | 35,429 → 33,078 (**−6.63%**, 0.21%, 12/12) | 188.70 → 183.37 (−2.81%, 2.98%) |
- **Whole-process CPU** (JIT, GC and VM threads included) tracks application CPU within 0.1 points on every cell.
- **Allocation** falls by 2,705 and 2,798 B/op on v2-sync and 2,286 and 2,351 B/op on v2-async, 12/12 wins on every
  V2 cell, 9 to 32 times their floors. V1 is flat (+0.25%, −0.27%, inside the floors).
- **Latency** agrees with application CPU: −4.7% and −4.3% on v2-sync (beyond the floors), −2.9% and −2.8% on v2-async
  (small-get just beyond its floor, small-put inside), V1 flat.

## steady_state and latency
| scenario | client | runs | steady_state=false |
|---|---|---:|---|
| small-get, small-put | V1, v2-sync | 24 each | none |
| small-get | v2-async | 24 | step 4 all but rep 5; step 5 reps 1, 2, 5, 6, 7, 10, 11 |
| small-put | v2-async | 24 | step 4 all but reps 8 and 11; step 5 all but reps 5, 8, 12 |
- V1 and v2-sync were at steady state in every run.
- v2-async small ops were often not steady, as in every lane session. Mean JIT time per run: small-get 873 ms (step 4)
  against 863 ms (step 5), small-put 836 against 793 ms, inside the lane null's 740-1,070 ms. The two arms had the same
  JIT load, so unsteadiness does not favour either arm.
- Steady runs only (app CPU / latency µs): v2-async small-get, step 4 (1 run) 172.20 / 195.20 and step 5 (5 runs)
  164.68 / 186.46; small-put, step 4 (2 runs) 171.25 / 192.30 and step 5 (3 runs) 160.23 / 182.47. Too few step 4
  runs to compare on their own, but they point the same way as the all-run means. Latency over all runs: −2.89% (10/12)
  and −2.81% (11/12).

## Mechanism (equal-op profiles)
**Method.** Each (client, scenario) case ran in its own lane (lanes 0-3, the S-phase pins, ports and TUNE), and both
arms of a case ran back to back in that lane, with the arm order alternated by lane and mode and `--warmup-mode fixed`:
alloc 35,000 + 5,000 ops; cpu 300,000 + 30,000 ops, 10 ms interval. Values are per op over warmup + measured ops,
from the whole client JVM. A single profile per arm has no floor: it shows where the cost moved, and the S phase
measures how much. Data: `raw/step5/P/results.csv`; scripts `profiles-diff/frame_us.sh`.

Profile totals agree in direction with S on every case. The alloc totals: v2-sync −3,329 and −3,329 B/op, v2-async
−1,756 and −2,739 B/op (S: −2,705, −2,798, −2,286, −2,351). The cpu totals (all non-JIT/GC threads): v2-sync −2.1 and
−9.0 µs, v2-async −2.0 and −5.5 µs (S: −7.6, −6.8, −6.0, −5.8). The v2-sync small-get cpu pair (−2.1 against −7.6) is a
one-run-level difference like the ones in the step 3 and step 4 records; its mechanism frames still fall by 3.4 µs.

### CPU (`profiles-diff/frame-us.md`, `*-cpu-frame_diff.txt`)
| inclusive µs/op (cpu profile) | sync get | sync put | async get | async put |
|---|---|---|---|---|
| all non-JIT/GC threads | 126.1 → 124.0 (one-run level) | 127.3 → 118.3 | 191.1 → 189.1 | 181.5 → 176.1 |
| `AwsExecutionContextBuilder.invokeInterceptorsAndCreateExecutionContext` | 8.5 → 6.6 | 9.4 → 6.5 | 11.9 → 8.7 | 11.5 → 8.8 |
| of which 5a: signing-name, signing-region and checksum write mappings | 1.4 → 0.2 | 2.3 → 0.2 | 2.8 → 0.1 | 2.8 → 0.1 |
| `SigningStage` / `AsyncSigningStage.execute` | 12.6 → 10.5 | 13.0 → 10.4 | 16.5 → 16.7 | 16.2 → 14.4 |
| of which 5b: sign request properties (copy or read-through, build) | 2.4 → 1.0 | 3.6 → 0.8 | 3.1 → 1.0 | 2.3 → 1.2 |
| 5c: `InterceptorContext` copy (`toBuilder`/`copy`/`build`/`withHttpRequest`) | 0.3 → 0.1 | 0.4 → 0.2 | 0.5 → 0.2 | 0.8 → 0.2 |
| `DefaultAuthSchemeOption.toBuilder`, all callers (not changed by H4) | 0.6 → 0.7 | 0.7 → 0.7 | 0.8 → 0.6 | 1.1 → 0.8 |
- **5a:** the per-call `SERVICE_SIGNING_NAME` and `SIGNING_REGION` writes, each of which rebuilt the
  `SelectedAuthScheme` through `AwsSignerExecutionAttribute.serviceSigningNameWriteMapping` /
  `signingRegionWriteMapping` (`DefaultAuthSchemeOption.toBuilder` → `BuilderImpl.<init>` → `build`), are gone:
  1.4-2.8 µs/op down to 0.1-0.2. `invokeInterceptorsAndCreateExecutionContext` as a whole falls 1.8-3.2 µs/op.
- **5b:** the property copy into the sign request (`forEachSignerProperty` → `putProperty`, then the sign request's
  `new HashMap<>(builder.properties)`) falls from 2.3-3.6 µs/op to 0.8-1.2.
- **5c:** the interceptor-context rebuild after signing falls 0.2-0.6 µs/op.
- **Mechanism sum:** 3.4 µs (sync get), 5.8 (sync put), 5.6 (async get) and 4.5 (async put), against the S changes of
  7.6, 6.8, 6.0 and 5.8 µs. On three cases the frames explain 78-93% of the S change; the rest is spread thinly (less
  allocation work in TLAB refills and GC). v2-sync small-get's profile pair is the one-run-level outlier noted above.

### Allocation (`profiles-diff/mechanism-alloc.md`, `*-alloc_diff.txt`, `profile-categories.md`)
| case | S B/op Δ (12 reps) | profile total Δ | 5a `invokeInterceptorsAndCreateExecutionContext` | of which write mappings | 5b sign request properties | 5c `InterceptorContext` copy | mechanism sum |
|---|---:|---:|---:|---:|---:|---:|---:|
| v2-sync small-get | −2,705 | −3,329 | 2,700 → 590 | 1,730 → 0 | 472 → 315 | 498 → 433 | −2,333 |
| v2-sync small-put | −2,798 | −3,329 | 2,569 → 800 | 1,560 → 0 | 537 → 262 | 721 → 498 | −2,267 |
| v2-async small-get | −2,286 | −1,756 | 2,097 → 485 | 1,481 → 0 | 603 → 170 | 485 → 603 | −1,927 |
| v2-async small-put | −2,351 | −2,739 | 2,176 → 551 | 1,507 → 0 | 341 → 210 | 564 → 537 | −1,782 |
- **The write mappings' allocation is gone** on all four cases (1,481-1,730 B/op → 0): `DefaultAuthSchemeOption.<init>`
  and `BuilderImpl.<init>` HashMaps, nodes and tables, as `alloc_diff` lists by site. Reading the
  `SIGNING_REGION`/`SERVICE_SIGNING_NAME` lazy client options per call also allocated `AttributeMap$ExpectCachedLazyValueSource`
  (393-406 B/op on v2-sync); with the prebuilt scheme that is 26-275 B/op.
- **5b:** `DefaultBaseSignRequest.<init>` HashMap nodes (105-144 B/op) and `BuilderImpl.putSignerProperty`/`putProperty`
  tables are gone or smaller; 131-433 B/op in total.
- **5c:** `InterceptorContext$Builder` and the rebuilt context fall on v2-sync (66 and 223 B/op). The 5c call sites
  replace only the post-signing copy and the sync client's copy; `BaseClientHandler`'s body branch (every DynamoDB
  call has a JSON body) still uses the builder, which is why `InterceptorContext.toBuilder` remains in step 5's
  profiles. On v2-async the single-profile values move by −26 and +118 B/op, which is sampling noise at this size.
- **The mechanism sums are 76-86% of the S change on all four cases.** The remainder sits in sites the alloc profile
  samples coarsely (hidden-class lambda allocations under `RequestPipelineBuilder.then` and `LowCopyListMap`, whose
  names change between builds and so appear as add/remove pairs). One site moves against the change on every case:
  `Object[]` under `ExecutionAttributes.<init>`, +131 to +446 B/op. Step 5 changes no `ExecutionAttributes` sizing, and
  one profile per arm cannot tell sampling from a real shift; the S phase's B/op (12/12 lower on every V2 cell) already
  includes it.
- **Categories** (`profile-categories.md`): the `signing` group's allocation falls from 5,977 to 3,460 B/op (v2-sync
  small-get) and from 6,881 to 5,269 B/op (v2-async small-put); its cpu falls from 15.3 to 10.9 µs/op on v2-sync
  small-get.

## Verdict
**Keep rule (branch README, `optimization_experiment.py verdict V1P-5`, targets `targets.json` V1P-5 = app CPU on
small-get and small-put for v2-sync and v2-async): REVERT, suggested decision Rejected.** The single failing condition
is the v2-async small-put target: −3.47% is 0.37 points inside its 3.84% floor. Everything else passes:
- three of four targets gain beyond their floors (v2-sync −6.86% and −6.45%, v2-async small-get −3.43%);
- no guard regresses (V1 app CPU +0.3% and −0.8%; every B/op guard falls or is flat);
- every case has a floor, no run failed, one harness commit (`2f2c5aa5fd2`) in every run.

**Decision: KEEP (user override, 2026-12-01).** I asked before running `git revert`, because reverting on a non-gate
cell that misses by 0.37 points is a product decision. The user chose to keep the step. Reason: v2-sync is the parity
gate and passed beyond its floors at 12/12 (−6.86%, 5.1 pp beyond; −6.45%, 3.5 pp beyond), while v2-async small-put
moved the same way (−3.47%, 11/12) but fell 0.37 pp short of its 3.84% floor. v2-async's sum impact was −3.48% at
12/12, and its B/op fell 12/12 on both cells, 25-32 times its floors.
- **No revert.** `34055c05b90`, `b6222fa86cb` and `3a2aefbe1f0` stay on `feature/pov/v1-parity`.
- **Baseline for step 6:** the step 5 jar, `jars/step5/jars/step5.jar` (`sdk.commit` `3a2aefbe1f0`, sha256
  `c2de3693…f658`, host name `e2e-3a2aefbe1f06-c2de3693241c.jar`).
- **Keep rule for steps 6-9, changed by the same user decision** (plan.md, AMENDMENT 2026-12-01; `targets.json` V1P-6
  … V1P-9 now list `"clients": ["v2-sync"]`):
  - The targets are v2-sync only: app CPU on small-get and small-put for steps 6-8, and B/op on small-get and
    small-put for step 9.
  - v2-async becomes a guard. It fails a step only if it regresses beyond its floor, and its deltas are always
    reported.
  - V1 stays the control, and the session reruns once if V1 moves beyond its floor.
  - All other guards are unchanged.
- **The amended rule applied to this session's data gives KEEP** (`verdict-amended-rule.md`, the same tool with
  `raw/targets-amended-check.json`, where V1P-5 targets v2-sync only). That check confirms that the branch tool treats
  v2-async as a guard without code changes; here v2-async shows −3.4% and −3.5% app CPU, "ok".
- **Decision rows:** task-local `decisions.yaml` V1P-5 is now `Applied (re-implemented here)`. The branch's `H4` row in
  `docs/design/schema-serde/racecar-decisions.yaml` was updated by hand per the README (see "Applied on the carrying
  branch").

## Arms and jars
| arm | sdk.commit | what it is | jar sha256 | host name |
|---|---|---|---|---|
| step4 | `28de6e318a02fa3d4dcc1ce00122807c90915665` | `feature/pov/v1-parity`: step 3 + V1 harness + 4a + 4b + 4c (last kept state) | `18b6e674f636e9b1047b9cd50c68c2efc8c00cedc83760eeb65c62ce7bae7ae0` | `e2e-28de6e318a02-18b6e674f636.jar` |
| step5 | `3a2aefbe1f06107e57365caa13a70a40925ec524` | `feature/pov/v1-parity` head: step 4 + 5a + 5b + 5c | `c2de3693241cbc983191da6081bf2d58b3ee1c406d206bf0a60b91ebbdb9f658` | `e2e-3a2aefbe1f06-c2de3693241c.jar` |
- **Step 4 jar:** the exact bytes the step 4 A/B ran on (`jars/step4/jars/step4.jar`), not rebuilt.
- **Step 5 jar:** built this session by `jars/build-step5.sh` (plan 4.1's recipe) from `.worktrees/v1-parity` (clean,
  HEAD `3a2aefbe1f0`), JDK 21.0.2, `PAIRED_AB_SDK_MODULES=':bom-internal,:codegen-maven-plugin,:dynamodb,:apache5-client,:aws-crt-client'`,
  `AWS_SDK_UA_APP_ID` unset. `paired-ab.sh --null step5=<sha> --build-only` ran `clean install -P quick -am` in a fresh
  detached worktree with its own fresh `-m2` repository, so `codegen-maven-plugin` was cleaned and built in the
  reactor ("Generating DynamoDb schemas as shapeLocal"), and the harness against it. BUILD SUCCESS, 40 s. Kept for the
  ladder at `jars/step5/jars/step5.jar`; the build worktree and its `-m2` were removed after the checks passed.
- **Harness:** both jars have `git.commit=2f2c5aa5fd2d7a109a69700f1e586ec2825940ed` (the shared V1 harness commit, the
  same for steps 0-5) and `git.dirty.files=0`. All 144 S runs reported harness commit `2f2c5aa5fd2`, and
  `paired_ab_summary` found no run problems.
- **Provenance before deploy** (`jars/step5/provenance.md`):
  - `jars/check-provenance.sh step5`: `sdk.commit`, sha256 and `phase=step5` as in the table; 82 `codecs/` entries,
    `FastV4HeaderSigner`, `CrtRequestAdapter$CrtHeaderArrayBuilder`, the V1 client, and the new
    `awscore/internal/AwsInternalClientOption.class` (5a) present.
  - `jars/step5/jar-diff-vs-step4.txt` (entry-by-entry CRC): 2 entries added (`AwsInternalClientOption`,
    `DefaultBaseSignRequest$1`), none removed, 20 changed, every one in a class the three commits touch (listed in
    `provenance.md`). No DynamoDB model or client class changed; step 5 does not touch codegen.
  - Local smoke (`jars/step5/smoke.txt`): v1, v2-sync and v2-async on small-get, small-put and batch-get, all RESULT
    lines ok; pipelines `V1`, `SYNC SCHEMA` (apache5), `ASYNC SCHEMA` (crt).
  - On the host, sha256 and `benchmark-provenance.properties` of both jars were checked again before the session
    (`raw/host-provenance.txt`), and the session printed both jars' properties at start.
  - Run pipelines: `schema` + `v1` in both arms.

## Settings and session
- **Phase S:** each lane ran `paired-ab.sh --jar step4=... --jar step5=...` with clients v1, v2-sync and v2-async,
  scenarios small-get and small-put, 200,000 iterations and 30,000 warmup, 2 reps per lane with the arm order reversed
  on the even rep, concurrency 1, the lane's pins and port, and client and server JVM
  `-Xms2g -Xmx2g -XX:+AlwaysPreTouch -XX:ParallelGCThreads=4 -XX:CICompilerCount=4`. 144/144 runs ok.
- No phase B: plan 5.2 runs batch-get only for step 4 and the null.
- The 6 lanes were merged with `tools/merge_lanes.py --null runs/null/null-merged.json`; no consistent outlier
  (`raw/step5/merged-S/lanes.md`).
- **Phase P:** as described under Mechanism. `jfrconv` ran on CPUs 48-63 after all profile runs.
- **Host:** Corretto 25.0.5.1 on c6g.metal `i-0f22f0c3252d27c55` (Neoverse-N1, 64 cores).
- **Session `step5-20261201-073019`** (`sessions/step5.sh`, derived from `sessions/step4.sh` without phase B and with
  the four small-op profile lanes): 07:30:31Z to 07:56:05Z. Phase S took 22.2 min (to 07:52:43Z), phase P 3.3 min.
  Every lane exited 0, `EXPERIMENT_EXIT=0`.
- **During the session:**
  - The session held `~/bench.lock`, and no other java process ran (checked just before the start and after the end,
    `raw/host-provenance.txt`, `raw/host-after-session.txt`).
  - I polled only with `e2e-remote.sh wait`/`log`, and did nothing else on the host.
  - Memory peaked at 26 GiB used (java RSS 26.2 GiB across 12 JVMs, `raw/step5/mem.log`). `free -g` showed 0 GiB used
    before and after.
- **Host access:** the host sits in a private subnet with no public IP. VPC Block Public Access is `block-ingress`, and
  SSH is tunneled through SSM (`ACCESS.md`).
  - The security group `sg-099d1992a25266d3d` had **no** inbound rules before and after the session
    (`raw/sg-before.json`, `raw/sg-after.json`). Egress is tcp/443 only.
  - There was no older IP rule to remove. I did not add a /32 SSH rule for the caller's IP: with no public IP and BPA
    blocking ingress, nothing could reach it, and SSM needs no inbound rule. This keeps the group closed, the same
    choice as the earlier records.
  - Lifecycle: `host.sh up` (NAT `nat-0bc39433a9af26acb`, EIP `eipalloc-0b5923f0fa2c8425f`; `host-up.log`), then
    `host.sh down` (`host-down.log`). See "Host stopped" below.

## Files (this directory)
- `tables.md`: `tools/step_table.py` output (every metric, floors, per-rep app CPU, steady-only means, gap and impact).
- `verdict.md`: `optimization_experiment.py verdict V1P-5 --null runs/null/null-merged.json --ab
  raw/ab-feature-candidate.json --targets targets.json --yaml decisions.yaml` (REVERT).
- `raw/ab-feature-candidate.json`: the merged S paired-ab.json with arms relabelled `feature`/`candidate`
  (`tools/relabel_arms.py`).
- `raw/step5/S/lane<L>/<run>/`: `paired-ab.json`, `params.tsv`, `arms.tsv`, `runs.tsv`, `runs/`, `logs/`, `summary.md`
  per lane. `raw/step5/merged-S/{paired-ab.json,lanes.md}` is the lane merge.
- `raw/step5/P/`: the profiles (`step4/`, `step5/`: `.jfr`, `.collapsed`, `.log`), `results.csv` (the four lane CSVs
  concatenated) and `lane<L>.log`. `raw/profiles/{alloc,cpu}/` is the split by `tools/split_profiles.py`.
- `profile-categories.md` (`e2e_profile_categories.py --arms step4,step5`) and `profiles-diff/` (`frame_us.sh` →
  `frame-us.md`, `mechanism-alloc.md`, `*-cpu-frame_diff.txt`, `*-alloc_diff.txt`). `tools/mechanism_alloc.py` now
  takes optional `-- NAME=REGEX[&&REGEX]` mechanisms; without them it prints step 4's, unchanged.
- `raw/step5/sessions/step5-20261201-073019/`: `session.sh`, `session.log`, `state` and the repo snapshot. Also
  `raw/step5/{host-info,host-before,host-after}.txt`, `raw/step5/mem.log`, `raw/session-log-tail.txt`,
  `raw/host-provenance.txt`, `raw/host-after-session.txt`, `raw/sg-before.json`, `raw/sg-after.json`, `host-up.log`,
  `host-down.log`.
- To regenerate: `python3 tools/step_table.py steps/step5/raw/step5/merged-S/paired-ab.json
  steps/null/raw/null-lanes6/merged/paired-ab.json` and `bash steps/step5/profiles-diff/frame_us.sh`.

## Applied on the carrying branch
After the user's KEEP, plan 5.4's "Apply the decision by hand" ran for this step. This record was copied to
`docs/design/schema-serde/optimizations/V1P-step5.md`. The `H4` row in
`docs/design/schema-serde/racecar-decisions.yaml` became `Applied (re-implemented here)`, with `classes`,
`applied_in_phase: 5` and `ab_record: "optimizations/V1P-step5.md"`. `racecar-decisions.md` was regenerated with
`racecar_decisions.py` and checked with `--check`. The commit is `docs(schema-serde): record the step 5 A/B` on
`feature/pov/v1-parity`, and it is not pushed. Its sha and checks are in the step's final report. The step 4 rows
(`D1`, `E4`) were not part of this decision and are unchanged.

## Host stopped
`host.sh down` stopped the instance (never terminated). `describe-instances` reports `stopped`. The script deleted
NAT `nat-0bc39433a9af26acb` and released EIP `eipalloc-0b5923f0fa2c8425f` (`host-down.log`). Afterwards no project NAT
gateway (pending or available) or EIP remained. The private route table's 0.0.0.0/0 route points at the deleted NAT
(`blackhole`) until the next `net.sh up` replaces it, as after earlier sessions.
