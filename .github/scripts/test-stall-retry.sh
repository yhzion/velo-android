#!/usr/bin/env bash
# Self-test for stall-retry.sh: a fake Gradle writes the reports of the stalled runs of 2026-12-09 (#849) and of
# the failing test of #850. No Gradle, credentials or network required.
set -euo pipefail
script=$(cd "$(dirname "$0")" && pwd)/stall-retry.sh
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
repo=$work/repo
mkdir -p "$repo"
results=app/build/test-results/testDebugUnitTest

# Run N writes its arguments, one per line, to args.N; puts report.N, where that folder exists, where Gradle writes
# its report (made an hour old when old.N exists); and exits with status.N (0 when that file is absent).
cat >"$work/fake-gradle" <<'EOF'
#!/usr/bin/env bash
dir=$(dirname "$0")
n=$(($(cat "$dir/runs" 2>/dev/null || echo 0) + 1))
echo "$n" >"$dir/runs"
printf '%s\n' "$@" >"$dir/args.$n"
if [[ -d $dir/report.$n ]]; then
  rm -rf app/build/test-results/testDebugUnitTest
  mkdir -p app/build/test-results/testDebugUnitTest
  cp -r "$dir/report.$n/." app/build/test-results/testDebugUnitTest
  if [[ -e $dir/old.$n ]]; then touch -d '1 hour ago' app/build/test-results/testDebugUnitTest/*; fi
fi
exit "$(cat "$dir/status.$n" 2>/dev/null || echo 0)"
EOF
chmod +x "$work/fake-gradle"

fail() { echo "$*" >&2; exit 1; }

# case_start: forgets the reports and the exit statuses of the case before.
case_start() { rm -rf "$work"/report.[0-9]* "$work"/old.* "$work"/status.*; }

# report <run> <class> [name:seconds:outcome ...]: one class's file in the run's report. An outcome of failed or
# errored marks the test, skipped leaves it out, and any other outcome, or none, leaves it passed.
report() {
  local run=$1 class=$2 name seconds outcome
  shift 2
  mkdir -p "$work/report.$run"
  {
    echo '<?xml version="1.0" encoding="UTF-8"?>'
    echo "<testsuite name=\"$class\" tests=\"$#\" skipped=\"0\" failures=\"0\" errors=\"0\" time=\"0\">"
    for case in "$@"; do
      IFS=: read -r name seconds outcome <<<"$case"
      case $outcome in
        failed)
          echo "  <testcase name=\"$name\" classname=\"$class\" time=\"$seconds\">"
          echo "    <failure message=\"androidx.compose.ui.test.ComposeTimeoutException: Condition still not satisfied after 8000 ms\" type=\"androidx.compose.ui.test.ComposeTimeoutException\">stack</failure>"
          echo "  </testcase>" ;;
        errored)
          echo "  <testcase name=\"$name\" classname=\"$class\" time=\"$seconds\">"
          echo "    <error message=\"x\" type=\"java.util.concurrent.TimeoutException\">boom</error>"
          echo "  </testcase>" ;;
        skipped)
          echo "  <testcase name=\"$name\" classname=\"$class\" time=\"$seconds\">"
          echo "    <skipped/>"
          echo "  </testcase>" ;;
        *) echo "  <testcase name=\"$name\" classname=\"$class\" time=\"$seconds\"/>" ;;
      esac
    done
    echo '</testsuite>'
  } >"$work/report.$run/TEST-$class.xml"
}

# exits <run> <status>
exits() { echo "$2" >"$work/status.$1"; }

# expect <expected status> <expected runs> -- <command...>: runs the command through the script from the fake
# repository's root, with the script's output in $work/stdout.
expect() {
  local want_status=$1 want_runs=$2 got_status=0 got_runs
  shift 2
  [[ ${1:-} == -- ]] || fail "expect: no -- before the command"
  shift
  rm -f "$work/runs" "$work"/args.*
  rm -rf "$repo/app"
  (cd "$repo" && bash "$script" "$@") >"$work/stdout" 2>"$work/stderr" || got_status=$?
  got_runs=$(cat "$work/runs" 2>/dev/null || echo 0)
  if [[ $got_status != "$want_status" || $got_runs != "$want_runs" ]]; then
    echo "Case at line ${BASH_LINENO[0]}: status $got_status after $got_runs runs, expected $want_status after $want_runs" >&2
    cat "$work/stdout" "$work/stderr" >&2
    exit 1
  fi
}

has() { # has <text>: the script's output holds it
  grep -qF -- "$1" "$work/stdout" || { echo "Case at line ${BASH_LINENO[0]}: the output lacks '$1'" >&2; cat "$work/stdout" >&2; exit 1; }
}
lacks() { # lacks <text>: the script's output does not hold it
  if grep -qF -- "$1" "$work/stdout"; then echo "Case at line ${BASH_LINENO[0]}: the output has '$1'" >&2; exit 1; fi
}
ran_with() { # ran_with <run> <expected arguments, space separated>
  local got
  got=$(paste -sd' ' "$work/args.$1")
  [[ $got == "$2" ]] || { echo "Case at line ${BASH_LINENO[0]}: run $1 got '$got', expected '$2'" >&2; exit 1; }
}
kept() { # kept <class>: the first run's report holds the class's file
  [[ -f $repo/$results-first-run/TEST-$1.xml ]] || { echo "Case at line ${BASH_LINENO[0]}: $1 is missing from the first run's report" >&2; exit 1; }
}

wiring=io.github.yhzion.velo.ui.TailnetConnectionWiringTest
control=io.github.yhzion.velo.ui.TailnetControlPathTest
gate=io.github.yhzion.velo.PaneNotificationGateOpenTest
ssh=io.github.yhzion.velo.RemoteDisconnectSshTest

# The command passes: its status comes back, and nothing is said.
expect 0 1 -- "$work/fake-gradle" gradle :app:testDebugUnitTest
lacks '::warning::'

# velo-ws-8, 2026-12-09 (48336129120): one test failed after 306.6 s, and one passed after 199.7 s. Only the
# class runs again, with `--tests` right after the task and the rest of the command after it.
case_start
report 1 "$wiring" \
  aStartCountsTheFifteenSecondsAgain:16.995: \
  aConnectedNodeAndAnOffOneSayTheyCanTConnectNoMore:306.627:failed \
  theNetworkSReturnCountsTheFifteenSecondsAgain:199.724: \
  theNodeSaysItCanTConnectFifteenSecondsAfterItsStart:12.072:
exits 1 1
expect 0 2 -- "$work/fake-gradle" gradle --no-daemon :app:testDebugUnitTest -x zigCore
ran_with 2 "gradle --no-daemon :app:testDebugUnitTest --tests $wiring -x zigCore"
has '::warning::1 class failed by a stall of the shared host: a test ran 60 s or more. It runs once more (#852).'
has "  $wiring.aConnectedNodeAndAnOffOneSayTheyCanTConnectNoMore failed after 306.627 s"
lacks 'theNetworkSReturnCountsTheFifteenSecondsAgain'
has "  The first run's report is in $results-first-run."
kept "$wiring"

# velo-ws-4, 2026-12-09 (48335797058): after the 308.1 s test the rest of the class failed in 14 s and less.
# The class runs again as a whole: those came in the stall's wake.
case_start
report 1 "$control" \
  aSelfHostedNodeFindsRexAtItsTailnetListenerAndADefaultNodeAsksHttpsOnly:308.102:failed \
  enabledStartingMustBecomeReadyBeforeCallingDestructiveLogout:14.1:failed \
  onlyTheLoggingPolicyStoppedNodeMaySendLogout:0.2:failed \
  uncheckpointableStoreNeverReachesNativeLogout:188.8:errored \
  aTestThatPassed:1.3:
exits 1 1
expect 0 2 -- "$work/fake-gradle" gradle :app:testDebugUnitTest
ran_with 2 "gradle :app:testDebugUnitTest --tests $control"
has '::warning::1 class failed by a stall'
has "  $control.aSelfHostedNodeFindsRexAtItsTailnetListenerAndADefaultNodeAsksHttpsOnly failed after 308.102 s"
has "  $control.uncheckpointableStoreNeverReachesNativeLogout failed after 188.8 s"
has "  $control.onlyTheLoggingPolicyStoppedNodeMaySendLogout failed after 0.2 s"

# Two stalled classes run again, each with its own `--tests`, in the order of the report's files.
case_start
report 1 "$gate" aPaneThatClosesWhileItOpensEndsUnavailable:306.888:failed thePaneIsOpenedOneStepAtATime:10.0:
report 1 "$wiring" aConnectedNodeAndAnOffOneSayTheyCanTConnectNoMore:306.627:failed
exits 1 1
expect 0 2 -- "$work/fake-gradle" gradle :app:testDebugUnitTest
ran_with 2 "gradle :app:testDebugUnitTest --tests $gate --tests $wiring"
has '::warning::2 classes failed by a stall of the shared host: a test ran 60 s or more. They run once more (#852).'
kept "$gate"
kept "$wiring"

# release.yml's command: the second task stays after the options of the first.
case_start
report 1 "$gate" aPaneThatClosesWhileItOpensEndsUnavailable:306.888:failed
exits 1 1
expect 0 2 -- "$work/fake-gradle" gradle --no-daemon --init-script .github/gradle/release-repositories.gradle \
  :app:testDebugUnitTest :app:assembleRelease
ran_with 2 "gradle --no-daemon --init-script .github/gradle/release-repositories.gradle :app:testDebugUnitTest --tests $gate :app:assembleRelease"

# pr-check-android.yml's command, in which another script runs Gradle; and an argument with spaces stays one
# argument.
case_start
report 1 "$gate" aPaneThatClosesWhileItOpensEndsUnavailable:306.888:failed
exits 1 1
jvm='-Dorg.gradle.jvmargs=-Xmx2g -XX:MaxMetaspaceSize=1g'
expect 0 2 -- bash "$work/fake-gradle" gradle --no-daemon --no-scan "$jvm" :app:testDebugUnitTest \
  -x zigCore -x tailscale
ran_with 2 "gradle --no-daemon --no-scan $jvm :app:testDebugUnitTest --tests $gate -x zigCore -x tailscale"

# A failure of the code ends the run: #850's test failed after 19 ms, and a wait that is not answered after its 8 s.
case_start
report 1 "$ssh" theRemoteIsOpenedAgainOnlyOnceThePoolDroppedTheOldLogin:0.019:failed
report 1 "$wiring" aConnectedNodeAndAnOffOneSayTheyCanTConnectNoMore:8.2:failed
exits 1 1
expect 1 1 -- "$work/fake-gradle" gradle :app:testDebugUnitTest
lacks '::warning::'
has 'A test failed in under 60 s, which is a failure of the code and not a stall of the host, so no class runs again:'
has "  $ssh.theRemoteIsOpenedAgainOnlyOnceThePoolDroppedTheOldLogin failed after 0.019 s"
has "  $wiring.aConnectedNodeAndAnOffOneSayTheyCanTConnectNoMore failed after 8.2 s"

# A stall beside a failure of the code in another class: nothing runs again, since the run fails either way.
case_start
report 1 "$gate" aPaneThatClosesWhileItOpensEndsUnavailable:306.888:failed
report 1 "$ssh" theRemoteIsOpenedAgainOnlyOnceThePoolDroppedTheOldLogin:5.0:failed
exits 1 1
expect 1 1 -- "$work/fake-gradle" gradle :app:testDebugUnitTest
lacks '::warning::'
has "  $gate.aPaneThatClosesWhileItOpensEndsUnavailable failed after 306.888 s"
has "  $ssh.theRemoteIsOpenedAgainOnlyOnceThePoolDroppedTheOldLogin failed after 5.0 s"

# Once more means once: a second failure ends the run, stalled or not.
case_start
report 1 "$gate" aPaneThatClosesWhileItOpensEndsUnavailable:306.888:failed
report 2 "$gate" aPaneThatClosesWhileItOpensEndsUnavailable:306.9:failed
exits 1 1
exits 2 1
expect 1 2 -- "$work/fake-gradle" gradle :app:testDebugUnitTest
has '::warning::1 class failed by a stall'
case_start
report 1 "$gate" aPaneThatClosesWhileItOpensEndsUnavailable:306.888:failed
report 2 "$gate" aPaneThatClosesWhileItOpensEndsUnavailable:9.5:failed
exits 1 1
exits 2 1
expect 1 2 -- "$work/fake-gradle" gradle :app:testDebugUnitTest

# The line is at STALL_RETRY_SECONDS: a test that failed a moment sooner is a failure of the code.
case_start
report 1 "$gate" aPaneThatClosesWhileItOpensEndsUnavailable:59.9:failed
exits 1 1
expect 1 1 -- "$work/fake-gradle" gradle :app:testDebugUnitTest
case_start
report 1 "$gate" aPaneThatClosesWhileItOpensEndsUnavailable:60:failed
exits 1 1
expect 0 2 -- "$work/fake-gradle" gradle :app:testDebugUnitTest
case_start
report 1 "$gate" aPaneThatClosesWhileItOpensEndsUnavailable:250.5:failed
exits 1 1
(
  export STALL_RETRY_SECONDS=300
  expect 1 1 -- "$work/fake-gradle" gradle :app:testDebugUnitTest
) || exit 1
lacks '::warning::'
case_start
report 1 "$gate" aPaneThatClosesWhileItOpensEndsUnavailable:306.888:failed
exits 1 1
(
  export STALL_RETRY_SECONDS=300
  expect 0 2 -- "$work/fake-gradle" gradle :app:testDebugUnitTest
) || exit 1

# A failure before the tests (a compile error) writes no report: the status comes back. A skipped test and a
# passing one are no failure either, when a later task failed.
case_start
exits 1 3
expect 3 1 -- "$work/fake-gradle" gradle :app:testDebugUnitTest
lacks '::warning::'
case_start
report 1 "$gate" aPaneThatClosesWhileItOpensEndsUnavailable:309:skipped thePaneIsOpenedOneStepAtATime:10.0:
exits 1 1
expect 1 1 -- "$work/fake-gradle" gradle :app:testDebugUnitTest
lacks '::warning::'

# A report of an earlier run, still in the folder, is not read.
case_start
report 1 "$gate" aPaneThatClosesWhileItOpensEndsUnavailable:306.888:failed
touch "$work/old.1"
exits 1 1
expect 1 1 -- "$work/fake-gradle" gradle :app:testDebugUnitTest
lacks '::warning::'

# A report file that cannot be read ends the run: what failed in it is not known.
case_start
mkdir -p "$work/report.1"
printf '<?xml version="1.0" encoding="UTF-8"?>\n<testsuite name="x"><testcase name="x" classname="X" time="306"><failure>' \
  >"$work/report.1/TEST-X.xml"
exits 1 1
expect 1 1 -- "$work/fake-gradle" gradle :app:testDebugUnitTest
lacks '::warning::'
has '::error::1 test report file(s) could not be read, so no class runs again'

# The exit status of the command comes back, before and after the class ran again.
case_start
exits 1 7
expect 7 1 -- "$work/fake-gradle" gradle :app:testDebugUnitTest
case_start
report 1 "$gate" aPaneThatClosesWhileItOpensEndsUnavailable:306.888:failed
exits 1 7
exits 2 7
expect 7 2 -- "$work/fake-gradle" gradle :app:testDebugUnitTest

# Without a command, or without the unit test task, nothing runs.
if bash "$script" >/dev/null 2>&1; then
  echo "Accepted no command" >&2; exit 1
fi
rm -f "$work/runs"
if bash "$script" "$work/fake-gradle" gradle :app:assembleRelease >/dev/null 2>&1; then
  echo "Accepted a command without the unit test task" >&2; exit 1
fi
[[ ! -e $work/runs ]] || { echo "Ran a command without the unit test task" >&2; exit 1; }

echo "stall-retry.sh: all cases pass"
