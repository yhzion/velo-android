#!/usr/bin/env bash
# Runs a zig command, and again only when the process died on a signal (exit 128 or more).
#
# On GitHub's runners `zig build test` has died as "General protection exception (no address
# available)" then "Aborted (core dumped)", exit 134, with no test reported: the build runner
# itself crashed, not a test. On 2026-11-30 it took 4 of 5 pull request runs within an hour on
# branches with and without native changes, and a rerun of the same commit passed each time
# (runs 46438575698, 46449311787, 46452742994, 46454067426). A failing test makes the runner
# name its step and exit 1, a compile error exits 1 too: those end the run at once.
#
# Usage: zig-retry.sh <command> [args...]
# ZIG_RETRY_ATTEMPTS (default 3) bounds the runs; ZIG_RETRY_DELAY (default 10) is the wait in
# seconds between them.
set -uo pipefail

if (($# == 0)); then
  echo "usage: $0 <command> [args...]" >&2
  exit 2
fi

attempts=${ZIG_RETRY_ATTEMPTS:-3}
delay=${ZIG_RETRY_DELAY:-10}

for ((run = 1; ; run++)); do
  "$@"
  status=$?
  if ((status < 128)); then
    exit "$status"
  fi
  if ((run >= attempts)); then
    echo "::error::$* died on signal $((status - 128)) in all $attempts runs"
    exit "$status"
  fi
  echo "::warning::$* died on signal $((status - 128)) (run $run of $attempts); running it again"
  sleep "$delay"
done
