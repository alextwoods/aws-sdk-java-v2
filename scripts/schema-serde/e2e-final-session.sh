#!/usr/bin/env bash
#
# Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
#
# Licensed under the Apache License, Version 2.0 (the "License").
# You may not use this file except in compliance with the License.
# A copy of the License is located at
#
#  http://aws.amazon.com/apache2.0
#
# or in the "license" file accompanying this file. This file is distributed
# on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
# express or implied. See the License for the specific language governing
# permissions and limitations under the License.
#
# The final end-to-end client comparison on the metal host (.agents plan racecar-opt-e2e section 6): every arm
# through the E2E DynamoDB harness with racecar's canonical settings, a null experiment on one arm, a --metrics run,
# cold start and async-profiler profiles. Runs on the host from a session snapshot (cwd: the session directory with
# ./repo), started with scripts/schema-serde/e2e-remote.sh start, so it holds ~/bench.lock through bench-session.sh.
# All arms are prebuilt harness jars from one harness commit (paired-ab.sh jar-only mode checks that).
#
# Phases, in the default order. Each writes <out>/<phase>/DONE (or FAILED) when it ends; a phase whose DONE exists
# is skipped, so a rerun with the same --out resumes.
#   cold      benchmark.sh --main ClientColdStartBenchmark --repeat 10, per arm and client (Requirement 34.7);
#             cold/<label>-<client>.csv
#   profiles  benchmark.sh --profile cpu and --profile alloc (JFR output) per arm, client and scenario (small-get,
#             batch-put), --iterations 30000 --warmup 5000 --warmup-mode fixed (racecar agent guide section 4.4); then
#             jfrconv to collapsed stacks (cpu samples; alloc --total bytes) and HTML, on CPUs 48-63
#   S         paired-ab.sh over every arm: small-get, small-put, describe-table; --iterations 150000 --warmup 20000
#             --reps 5
#   B         paired-ab.sh over every arm: batch-get, batch-put, batch-put-large; --iterations 80000 --warmup 15000
#             --reps 3
#   nullS     paired-ab.sh --null <null arm> with the S settings
#   nullB     paired-ab.sh --null <null arm> with the B settings
#   metrics   paired-ab.sh --metrics over every arm, batch-put-large, B settings (Requirement 34.2)
# Every run: --concurrency 1, --pin-server 0-15 --pin-client 32-47, TUNE as the client and server JVM options.
#
# Usage: e2e-final-session.sh --out DIR --jar LABEL=PATH... [--null-arm LABEL] [--phases LIST] [--from PHASE]
#                             [--smoke]
#   --out DIR          output root (one subdirectory per phase)
#   --jar LABEL=PATH   an arm; repeat; the first is the baseline of the paired runs
#   --null-arm LABEL   the arm of the null experiments (default: the last --jar)
#   --phases LIST      comma-separated phases to run, in the order given (default: cold,profiles,S,B,nullS,nullB,metrics)
#   --from PHASE       skip the phases before PHASE in the list
#   --smoke            tiny operation counts and one repetition (a tooling check, not a measurement)
# Exit status: 0 every phase passed, 3 some phase failed (see <out>/<phase>/FAILED), 2 usage error.
set -uo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
BENCH="$REPO_ROOT/test/standalone-e2e-benchmarks/scripts/benchmark.sh"
PAIRED="$SCRIPT_DIR/paired-ab.sh"
TUNE="-Xms2g -Xmx2g -XX:+AlwaysPreTouch -XX:ParallelGCThreads=4 -XX:CICompilerCount=4"
PINS=(--pin-server 0-15 --pin-client 32-47)
JFRCONV="${JFRCONV:-/opt/async-profiler/bin/jfrconv}"
OUT=""
LABELS=()
JARS=()
NULL_ARM=""
PHASES="cold,profiles,S,B,nullS,nullB,metrics"
FROM=""
SMOKE=0
usage() { sed -n '/^# Usage:/,/^set -uo pipefail/p' "$0" | sed '$d' | sed 's/^# \{0,1\}//'; }
while [[ $# -gt 0 ]]; do
    case "$1" in
        --out) OUT="$2"; shift 2 ;;
        --jar) LABELS+=("${2%%=*}"); JARS+=("${2#*=}"); shift 2 ;;
        --null-arm) NULL_ARM="$2"; shift 2 ;;
        --phases) PHASES="$2"; shift 2 ;;
        --from) FROM="$2"; shift 2 ;;
        --smoke) SMOKE=1; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "Unknown argument: $1" >&2; usage >&2; exit 2 ;;
    esac
done
[[ -n "$OUT" && ${#LABELS[@]} -ge 2 ]] || { echo "Need --out and at least two --jar arms" >&2; exit 2; }
NULL_ARM="${NULL_ARM:-${LABELS[${#LABELS[@]}-1]}}"
NULL_JAR=""
for i in "${!LABELS[@]}"; do
    [[ -f "${JARS[$i]}" ]] || { echo "Jar not found: ${JARS[$i]}" >&2; exit 2; }
    [[ "${LABELS[$i]}" == "$NULL_ARM" ]] && NULL_JAR="${JARS[$i]}"
done
[[ -n "$NULL_JAR" ]] || { echo "--null-arm $NULL_ARM is not one of the arms" >&2; exit 2; }
IFS=',' read -r -a PHASE_LIST <<< "$PHASES"
for p in "${PHASE_LIST[@]}"; do
    case "$p" in cold|profiles|S|B|nullS|nullB|metrics) ;; *) echo "Unknown phase: $p" >&2; exit 2 ;; esac
done
if [[ $SMOKE -eq 1 ]]; then
    S_SETTINGS=(--iterations 300 --warmup 200 --reps 1)
    B_SETTINGS=(--iterations 300 --warmup 200 --reps 1)
    PROFILE_OPS=(--iterations 300 --warmup 200)
    COLD_REPEAT=2
else
    S_SETTINGS=(--iterations 150000 --warmup 20000 --reps 5)
    B_SETTINGS=(--iterations 80000 --warmup 15000 --reps 3)
    PROFILE_OPS=(--iterations 30000 --warmup 5000)
    COLD_REPEAT=10
fi
COMMON=(--clients v2-sync,v2-async --concurrency 1 "${PINS[@]}" --jvm-args "$TUNE" --server-jvm-args "$TUNE")
S_SCENARIOS=small-get,small-put,describe-table
B_SCENARIOS=batch-get,batch-put,batch-put-large
JAR_ARGS=()
for i in "${!LABELS[@]}"; do JAR_ARGS+=(--jar "${LABELS[$i]}=${JARS[$i]}"); done
mkdir -p "$OUT"
stamp() { date -u +%Y-%m-%dT%H:%M:%SZ; }
echo "final e2e session: out $OUT, arms ${LABELS[*]}, null arm $NULL_ARM, phases $PHASES${FROM:+ from $FROM}," \
     "smoke $SMOKE, $(stamp)"
{
    printf 'label\tjar\tsha256\tsdk.commit\tgit.commit\n'
    for i in "${!LABELS[@]}"; do
        printf '%s\t%s\t%s\t%s\t%s\n' "${LABELS[$i]}" "${JARS[$i]}" "$(sha256sum "${JARS[$i]}" | cut -d' ' -f1)" \
            "$(unzip -p "${JARS[$i]}" benchmark-provenance.properties | sed -n 's/^sdk.commit=//p')" \
            "$(unzip -p "${JARS[$i]}" benchmark-provenance.properties | sed -n 's/^git.commit=//p')"
    done
} > "$OUT/arms.tsv"

phase_cold() {
    local d="$OUT/cold" i client rc=0
    for i in "${!LABELS[@]}"; do
        for client in v2-sync v2-async; do
            echo "[$(stamp)] cold ${LABELS[$i]} $client"
            "$BENCH" --jar "${JARS[$i]}" --main ClientColdStartBenchmark --repeat "$COLD_REPEAT" --client "$client" \
                "${PINS[@]}" --jvm-args "$TUNE" --server-jvm-args "$TUNE" \
                --append-to-results-file "$d/${LABELS[$i]}-$client.csv" \
                > "$d/${LABELS[$i]}-$client.log" 2>&1 || { echo "  FAILED"; rc=1; }
        done
    done
    return $rc
}

phase_profiles() {
    local d="$OUT/profiles" i client scenario ev base rc=0
    for i in "${!LABELS[@]}"; do
        mkdir -p "$d/${LABELS[$i]}"
        for client in v2-sync v2-async; do
            for scenario in small-get batch-put; do
                for ev in cpu alloc; do
                    base="$d/${LABELS[$i]}/$client-$scenario-$ev"
                    echo "[$(stamp)] profile ${LABELS[$i]} $client $scenario $ev"
                    "$BENCH" --jar "${JARS[$i]}" --client "$client" --scenario "$scenario" "${PROFILE_OPS[@]}" \
                        --warmup-mode fixed --progress-seconds 0 --concurrency 1 "${PINS[@]}" \
                        --jvm-args "$TUNE -XX:+UnlockDiagnosticVMOptions -XX:+DebugNonSafepoints" \
                        --server-jvm-args "$TUNE" --profile "$ev" --profile-format jfr --profile-file "$base.jfr" \
                        --append-to-results-file "$d/results.csv" > "$base.log" 2>&1 || { echo "  FAILED"; rc=1; }
                done
            done
        done
    done
    echo "[$(stamp)] converting the profiles (CPUs 48-63)"
    local pin=() conv=() f
    [[ "$(nproc --all)" -ge 64 ]] && pin=(taskset -c 48-63)
    for f in "$d"/*/*.jfr; do
        [[ -f "$f" ]] || continue
        base="${f%.jfr}"
        if [[ "$base" == *-alloc ]]; then conv=(--alloc --total); else conv=(--cpu); fi
        ${pin[@]+"${pin[@]}"} nice -n 19 "$JFRCONV" "${conv[@]}" -o collapsed "$f" "$base.collapsed" \
            >> "$d/jfrconv.log" 2>&1 || { echo "  jfrconv collapsed FAILED: $f"; rc=1; }
        ${pin[@]+"${pin[@]}"} nice -n 19 "$JFRCONV" "${conv[@]}" -o html "$f" "$base.html" \
            >> "$d/jfrconv.log" 2>&1 || { echo "  jfrconv html FAILED: $f"; rc=1; }
    done
    return $rc
}

phase_paired() {  # <phase> paired-ab.sh options...
    local name="$1"
    shift
    bash "$PAIRED" "$@" "${COMMON[@]}" --out "$OUT/$name"
}

run_phase() {
    local p="$1" d="$OUT/$1" rc=0
    if [[ -f "$d/DONE" ]]; then
        echo "[$(stamp)] phase $p: already done ($(head -1 "$d/DONE")), skipped"
        return 0
    fi
    rm -f "$d/FAILED"
    mkdir -p "$d"
    echo "[$(stamp)] phase $p: starting"
    case "$p" in
        cold) phase_cold > "$d/phase.log" 2>&1 || rc=$? ;;
        profiles) phase_profiles > "$d/phase.log" 2>&1 || rc=$? ;;
        S) phase_paired S "${JAR_ARGS[@]}" "${S_SETTINGS[@]}" --scenarios "$S_SCENARIOS" > "$d/phase.log" 2>&1 || rc=$? ;;
        B) phase_paired B "${JAR_ARGS[@]}" "${B_SETTINGS[@]}" --scenarios "$B_SCENARIOS" > "$d/phase.log" 2>&1 || rc=$? ;;
        nullS) phase_paired nullS --null "$NULL_ARM=$NULL_JAR" "${S_SETTINGS[@]}" --scenarios "$S_SCENARIOS" \
                   > "$d/phase.log" 2>&1 || rc=$? ;;
        nullB) phase_paired nullB --null "$NULL_ARM=$NULL_JAR" "${B_SETTINGS[@]}" --scenarios "$B_SCENARIOS" \
                   > "$d/phase.log" 2>&1 || rc=$? ;;
        metrics) phase_paired metrics "${JAR_ARGS[@]}" "${B_SETTINGS[@]}" --scenarios batch-put-large --metrics \
                     > "$d/phase.log" 2>&1 || rc=$? ;;
    esac
    local run_dir
    run_dir="$(sed -n 's/^Run directory: //p' "$d/phase.log" | head -1)"
    if [[ $rc -eq 0 ]]; then
        echo "ok $(stamp)${run_dir:+ run $(basename "$run_dir")}" > "$d/DONE"
        echo "[$(stamp)] phase $p: done${run_dir:+ (run $(basename "$run_dir"))}"
    else
        echo "exit=$rc $(stamp)${run_dir:+ run $(basename "$run_dir")}" > "$d/FAILED"
        echo "[$(stamp)] phase $p: FAILED exit=$rc${run_dir:+ (run $(basename "$run_dir"))}; tail of $d/phase.log:"
        tail -n 15 "$d/phase.log" | sed 's/^/    /'
    fi
    return $rc
}

failures=0
started=0
[[ -z "$FROM" ]] && started=1
for p in "${PHASE_LIST[@]}"; do
    [[ "$p" == "$FROM" ]] && started=1
    [[ $started -eq 1 ]] || { echo "[$(stamp)] phase $p: before --from $FROM, skipped"; continue; }
    run_phase "$p" || failures=$((failures + 1))
done
echo "final e2e session finished at $(stamp): $failures failed phase(s)"
[[ $failures -eq 0 ]] || exit 3
