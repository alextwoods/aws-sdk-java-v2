#!/usr/bin/env bash
# Build-cost metric, basket v1: runs one basket item once in the current aws-sdk-java-v2 tree and appends one row
# to $OUT/basket-v1.tsv. Only the item's own Maven commands are timed. State preparation, the scripted edit, its
# revert, and the restore build that returns the module to its warm state are untimed and logged separately.
#
# Usage: basket.sh <B1..B12> <round> [attempt]   (run from the root of the tree; attempt > 1 is a retry)
# Env:   TREE    label written to the TSV, for example master or poc (required)
#        COMMIT  commit written to the TSV (optional)
#        M2      local Maven repository (default: $FB_M2)
#        OUT     output directory (default: $FB_RUN/logs/basket-v1)
#
# A round runs B1..B12 in order. B1 starts cold; every later item starts from the state its predecessors leave,
# so the order is part of the basket definition. Requires bash 3.2+, find, xargs, sha256sum, python3 and mvn on
# PATH (Linux or macOS).
set -uo pipefail

BASKET=v1
HERE="$(cd "$(dirname "$0")" && pwd)"
item="${1:?item}"; round="${2:?round}"; attempt="${3:-1}"
TREE="${TREE:?set TREE}"; COMMIT="${COMMIT:-unknown}"
M2="${M2:-${FB_M2:?set M2 or FB_M2}}"; OUT="${OUT:-${FB_RUN:?set OUT or FB_RUN}/logs/basket-v1}"
ROOT="$PWD"
LOGS="$OUT/logs"; mkdir -p "$LOGS" "$OUT/counts"
BACKUP="$OUT/edit-backup"   # outside the tree, so the edit backup is never built or synced
CGCT=test/codegen-generated-classes-test
tag="$item-r$round"; (( attempt > 1 )) && tag+="-a$attempt"

# The basket. Command strings are identical on every tree. run_mvn adds only the harness flags -B and
# -Dmaven.repo.local, which are also identical on every tree.
creds=0; prep=""; edit=""; restore=""; mods=""; genmods=""
case "$item" in
  B1)  cmds=("mvn install -pl :s3 -am -P quick -T 1C -Dmaven.test.skip=true"); creds=1; prep=cold ;;
  B2)  cmds=("mvn install -pl :s3 -am -P quick -T 1C -Dmaven.test.skip=true"); creds=1 ;;
  B3)  cmds=("mvn install -pl :s3 -P quick"); creds=1; prep=warmup; genmods=services/s3 ;;
  B4)  cmds=("mvn verify -pl :sdk-core -P dev"); edit=sdk-core; mods=core/sdk-core
       restore="mvn test-compile -pl :sdk-core -P dev" ;;
  B5)  cmds=("mvn verify -pl :utils -P dev"); edit=utils; mods=utils
       restore="mvn test-compile -pl :utils -P dev" ;;
  B6)  cmds=("mvn verify -pl :s3 -P dev"); creds=1; edit=s3; mods=services/s3; genmods=services/s3
       restore="mvn test-compile -pl :s3 -P dev" ;;
  B7)  cmds=("mvn verify -pl :codegen-generated-classes-test -P dev"); creds=1; mods=$CGCT; genmods=$CGCT ;;
  B8)  cmds=("mvn test -pl :sdk-core -P dev -Dtest=SdkBytesTest"); mods=core/sdk-core ;;
  B9)  cmds=("mvn test -pl :s3 -P dev -Dtest=S3UtilitiesTest"); creds=1; mods=services/s3; genmods=services/s3 ;;
  B10) cmds=("mvn verify -pl :sdk-core,:s3 -P dev"); creds=1; edit=sdk-core; mods=core/sdk-core,services/s3
       genmods=services/s3; restore="mvn test-compile -pl :sdk-core,:s3 -P dev" ;;
  B11) cmds=("mvn install -pl :codegen,:codegen-maven-plugin -P dev"
             "mvn verify -pl :codegen-generated-classes-test -P dev"); creds=1; edit=codegen
       mods=codegen,codegen-maven-plugin,$CGCT; genmods=$CGCT
       restore="mvn install -pl :codegen,:codegen-maven-plugin -P quick" ;;
  B12) cmds=("mvn clean verify -pl :sdk-core" "mvn clean verify -pl :s3"); creds=1
       mods=core/sdk-core,services/s3; genmods=services/s3 ;;
  *)   echo "unknown item $item" >&2; exit 2 ;;
esac
# Untimed preparation commands.
WARMUP="mvn install -pl :codegen-generated-classes-test -am -P quick -T 1C -Dmaven.test.skip=true"

now() { date +%s.%N; }
elapsed() { awk -v a="$1" -v b="$2" 'BEGIN { printf "%.2f", b - a }'; }
sha() { if [[ -f "$1" ]]; then sha256sum "$1" | cut -c1-12; else echo none; fi; }
# Digest of every file a module's code generator wrote (generated-sources and generated-test-sources).
gen_hash() {
  (cd "$1/target" 2>/dev/null || exit 0
   find generated-sources generated-test-sources -type f -print0 2>/dev/null | LC_ALL=C sort -z \
     | xargs -0 -r sha256sum | sha256sum | cut -c1-12)
}
load1() {
  if [[ -r /proc/loadavg ]]; then cut -d' ' -f1 /proc/loadavg
  else sysctl -n vm.loadavg 2>/dev/null | awk '{ print $2 }' || echo NA; fi
}
run_mvn() {  # <command string> <log file>
  local words envs=()
  read -ra words <<< "$1"
  [[ "${words[0]}" == mvn ]] || { echo "not a mvn command: $1" >&2; return 2; }
  (( creds )) && envs=(AWS_REGION=us-west-2 AWS_ACCESS_KEY_ID=akid AWS_SECRET_ACCESS_KEY=skid)
  echo "+ ${envs[*]+${envs[*]} }mvn -B -Dmaven.repo.local=$M2 ${words[*]:1}" >> "$2"
  env ${envs[@]+"${envs[@]}"} mvn -B "-Dmaven.repo.local=$M2" "${words[@]:1}" >> "$2" 2>&1
}

prep_log="$LOGS/$tag-prep.log"
: > "$prep_log"
prep_rc=0
case "$prep" in
  cold)
    # Cold: no SDK artifacts built by this tree in the local repository (its *-SNAPSHOT versions and build-tools
    # 1.0) and no target/ directories. Third-party artifacts, including released SDK versions used by japicmp and
    # software.amazon.awssdk.crt, stay.
    if [[ -d "$M2/software/amazon/awssdk" ]]; then
      find "$M2/software/amazon/awssdk" -mindepth 2 -maxdepth 2 -type d \
        \( -name '*-SNAPSHOT' -o -path '*/build-tools/1.0' \) -prune -exec rm -rf {} +
      echo "SDK version dirs left in the local repository:" >> "$prep_log"
      find "$M2/software/amazon/awssdk" -mindepth 2 -maxdepth 2 -type d | sed "s|$M2/||" >> "$prep_log"
    fi
    find "$ROOT" -name target -type d -prune -exec rm -rf {} +
    echo "target dirs left: $(find "$ROOT" -name target -type d | wc -l | tr -d ' ')" >> "$prep_log"
    ;;
  warmup)
    # Warm state for the rest of the round: everything codegen-generated-classes-test needs is installed.
    run_mvn "$WARMUP" "$prep_log" || prep_rc=$?
    ;;
esac
for m in ${mods//,/ }; do rm -rf "$m/target/surefire-reports"; done

cls=""; sha_before=""; gen_before=""
if [[ -n "$edit" ]]; then
  cls="$(python3 "$HERE/edits.py" classfile "$edit")"
  sha_before="$(sha "$cls")"
  python3 "$HERE/edits.py" apply "$edit" "$ROOT" "$BACKUP" >> "$prep_log" 2>&1 || prep_rc=10
fi
[[ "$item" == B11 ]] && gen_before="$(gen_hash "$CGCT")"

marker="$OUT/.start-$tag"
start_utc="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
load1="$(load1)"
rc=0; parts=(); timed_logs=()
if (( prep_rc != 0 )); then
  rc="prep:$prep_rc"; wall=NA
else
  touch "$marker"
  t_start="$(now)"
  for i in "${!cmds[@]}"; do
    log="$LOGS/$tag-$((i + 1)).log"; : > "$log"; timed_logs+=("$log")
    t0="$(now)"; run_mvn "${cmds[$i]}" "$log"; r=$?; t1="$(now)"
    parts+=("$(elapsed "$t0" "$t1")")
    if (( r != 0 )); then rc=$r; break; fi
  done
  wall="$(elapsed "$t_start" "$(now)")"
fi

sha_edited=""; gen_after=""; gen_newer=""
[[ -n "$edit" ]] && sha_edited="$(sha "$cls")"
[[ "$item" == B11 ]] && gen_after="$(gen_hash "$CGCT")"
for m in ${genmods//,/ }; do
  n="$(find "$m/target/generated-sources" "$m/target/generated-test-sources" -name '*.java' -newer "$marker" \
         2>/dev/null | wc -l | tr -d ' ')"
  gen_newer+="${gen_newer:+;}$m=$n"
done

restore_rc=""
if [[ -n "$edit" ]]; then
  python3 "$HERE/edits.py" revert "$edit" "$ROOT" "$BACKUP" >> "$prep_log" 2>&1 || restore_rc=revert-failed
fi
if [[ -n "$restore" && -z "$restore_rc" ]]; then
  run_mvn "$restore" "$LOGS/$tag-restore.log"; restore_rc=$?
fi

bytecode=""
if [[ -n "$edit" ]]; then
  sha_restored="$(sha "$cls")"
  verdict=FAIL
  [[ "$sha_before" != none && "$sha_edited" != "$sha_before" && "$sha_restored" == "$sha_before" ]] && verdict=ok
  bytecode="$verdict:$sha_before>$sha_edited>$sha_restored"
fi
genout=""
if [[ "$item" == B11 ]]; then
  genout="DIFF:$gen_before>$gen_after"; [[ -n "$gen_before" && "$gen_before" == "$gen_after" ]] && genout="same:$gen_after"
fi

tests=""; failed_classes=""
if [[ -n "$mods" ]]; then
  python3 "$HERE/surefire_counts.py" "$ROOT" --modules "$mods" --out "$OUT/counts/$tag.json" >> "$prep_log" 2>&1
  tests="$(python3 "$HERE/counts_summary.py" "$OUT/counts/$tag.json" "$mods")"
  failed_classes="$(python3 "$HERE/counts_summary.py" "$OUT/counts/$tag.json" "$mods" --failed)"
fi
count_in_logs() { if (( ${#timed_logs[@]} )); then cat "${timed_logs[@]}" | grep -c "$1"; else echo 0; fi; }
downloads="$(count_in_logs 'Downloaded from')"
devwarn="$(count_in_logs 'requested profile "dev" could not be activated')"
cg_skip="$(count_in_logs 'up to date; skipping code generation')"
cg_gen="$(count_in_logs 'Generating code \[')"
parts_s="$(IFS=+; echo "${parts[*]-}")"

tsv="$OUT/basket-v1.tsv"
if [[ ! -s "$tsv" ]]; then
  printf 'basket\ttree\tcommit\tround\titem\tstart_utc\twall_s\tparts_s\texit\trestore_exit\tload1\tdownloads\tdevwarn\ttests\tfailed_classes\tbytecode\tgenout\tgen_newer\tcodegen_skip_gen\tlog_prefix\n' > "$tsv"
fi
printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' \
  "$BASKET" "$TREE" "$COMMIT" "$round" "$item" "$start_utc" "$wall" "$parts_s" "$rc" "$restore_rc" "$load1" \
  "$downloads" "$devwarn" "$tests" "$failed_classes" "$bytecode" "$genout" "$gen_newer" "$cg_skip/$cg_gen" "logs/$tag" >> "$tsv"
echo "[basket $BASKET] $TREE $tag wall=${wall}s parts=$parts_s exit=$rc restore=$restore_rc tests=$tests" \
     "failed=$failed_classes bytecode=$bytecode genout=$genout gen_newer=$gen_newer downloads=$downloads devwarn=$devwarn"
[[ "$rc" == 0 ]] || exit 1
[[ -z "$restore_rc" || "$restore_rc" == 0 ]] || exit 4
exit 0
