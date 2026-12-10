#!/usr/bin/env bash
# Runs a Gradle command with the unit tests, and runs the classes once more that failed by a stall of the shared
# host (#852, the owner's decision for #849). It is the one exception to gradle-retry.sh's rule of #212, which never
# runs a failing test again: that rule is for failures of the code, and a stall is not one.
#
# On 2026-12-09 the test JVMs of two runners stood still for about 300 s at the same minute, while other sessions
# read models from the one disk, and the tests that were running failed once their real-time budgets had passed:
# after 306.6 s, 306.9 s and 308.1 s. In a passing run of 3651 tests the slowest test took 20.0 s. So a failed test
# that ran STALL_RETRY_SECONDS (60 by default) or more is read as stalled, whatever exception ended it.
#
# Usage, from the repository's root: stall-retry.sh <command> [args...], with :app:testDebugUnitTest among the
# arguments.
# - The command passes: its status comes back.
# - The command fails, and every failed test in app/build/test-results/testDebugUnitTest ran that long or more:
#   the classes of those tests run once more, by the same command with `--tests <class>` after the task. The other
#   tests of a stalled class run with it, since they can have failed in the stall's wake. The first run's report
#   is kept in app/build/test-results/testDebugUnitTest-first-run, and a ::warning:: line names what ran again.
# - The command fails, and a failed test ended sooner, or a report file could not be read: nothing runs again.
#   The same after the second run: one stall is retried, and a second failure ends the run.
# The command's exit status comes back in every case.
set -uo pipefail

if (($# == 0)); then
  echo "usage: $0 <command> [args...]" >&2
  exit 2
fi

task=:app:testDebugUnitTest
results=app/build/test-results/testDebugUnitTest
seconds=${STALL_RETRY_SECONDS:-60}

# Where the task is among the arguments, for the `--tests` options that belong to it.
at=0
for ((i = 1; i <= $#; i++)); do
  if [[ ${!i} == "$task" ]]; then
    at=$i
    break
  fi
done
if ((at < 1)); then
  echo "usage: $0: the command has no $task task whose classes could run again" >&2
  exit 2
fi

started=$(date +%s)
"$@"
status=$?
((status == 0)) && exit 0

# What failed, from the reports the command wrote. A file older than the command is of an earlier run. Each line is
# a failed test, "stalled" or "other", with its class, its name and its seconds. The last line counts the files
# that could not be read.
report=$(python3 - "$results" "$seconds" "$started" <<'PY'
import glob, os, re, sys, xml.etree.ElementTree as ET

results, seconds, started = sys.argv[1], float(sys.argv[2]), int(sys.argv[3])
unreadable = 0
for path in sorted(glob.glob(os.path.join(results, 'TEST-*.xml'))):
    try:
        if os.path.getmtime(path) < started - 2:
            continue
        with open(path, 'rb') as source:
            data = source.read()
        root = ET.fromstring(re.sub(rb'[\x00-\x08\x0b\x0c\x0e-\x1f]', b'', data))
    except (OSError, ET.ParseError):
        unreadable += 1
        continue
    for case in root.iter('testcase'):
        if case.find('failure') is None and case.find('error') is None:
            continue
        try:
            ran = float(case.get('time'))
        except (TypeError, ValueError):
            ran = 0.0
        print('stalled' if ran >= seconds else 'other', case.get('classname'), case.get('name'), ran, sep='\t')
print('unreadable', unreadable, sep='\t')
PY
)

declare -A seen=()
stalled_classes=()
kinds=()
tests=()
times=()
classes=()
unreadable=0
while IFS=$'\t' read -r kind class name ran; do
  [[ -n $kind ]] || continue
  if [[ $kind == unreadable ]]; then
    unreadable=$class
    continue
  fi
  if [[ $kind == stalled && -z ${seen[$class]:-} ]]; then
    seen[$class]=1
    stalled_classes+=("$class")
  fi
  kinds+=("$kind")
  classes+=("$class")
  tests+=("$class.$name")
  times+=("$ran")
done <<<"$report"

# A test that failed in under that time is a failure of the code, unless its class stalled: then it came in the
# stall's wake and runs again with the class.
others=0
for ((i = 0; i < ${#kinds[@]}; i++)); do
  if [[ ${kinds[i]} == other && -z ${seen[${classes[i]}]:-} ]]; then
    others=$((others + 1))
  fi
done

failed() { # failed [stalled]: the failed tests, or those of the classes that stalled, with the seconds each ran
  local i
  for ((i = 0; i < ${#kinds[@]}; i++)); do
    if [[ -z ${1:-} || -n ${seen[${classes[i]}]:-} ]]; then
      echo "  ${tests[i]} failed after ${times[i]} s"
    fi
  done
}

if ((unreadable > 0)); then
  echo "::error::$unreadable test report file(s) could not be read, so no class runs again"
  exit "$status"
fi
if ((others > 0)); then
  echo "A test failed in under $seconds s, which is a failure of the code and not a stall of the host, so no class runs again:"
  failed
  exit "$status"
fi
if (( ${#stalled_classes[@]} == 0 )); then
  exit "$status"
fi

# The second run rewrites the report folder with the classes it ran.
rm -rf "${results}-first-run"
mv "$results" "${results}-first-run" 2>/dev/null || :
count=${#stalled_classes[@]}
word=classes
it=They
run=run
if ((count == 1)); then
  word=class
  it=It
  run=runs
fi
echo "::warning::$count $word failed by a stall of the shared host: a test ran $seconds s or more. $it $run once more (#852)."
failed stalled
echo "  The first run's report is in ${results}-first-run."

args=("${@:1:at}")
for class in "${stalled_classes[@]}"; do
  args+=(--tests "$class")
done
args+=("${@:at + 1}")
"${args[@]}"
exit $?
