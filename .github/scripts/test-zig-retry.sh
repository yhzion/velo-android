#!/usr/bin/env bash
# Self-test for zig-retry.sh with a fake zig that exits with the codes it is given. No zig required.
set -euo pipefail
script=$(cd "$(dirname "$0")" && pwd)/zig-retry.sh
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
export ZIG_RETRY_DELAY=0

# Run N exits with the Nth word of $work/codes.
cat >"$work/fake-zig" <<'FAKE'
#!/usr/bin/env bash
dir=$(dirname "$0")
n=$(($(cat "$dir/runs" 2>/dev/null || echo 0) + 1))
echo "$n" >"$dir/runs"
read -ra codes <"$dir/codes"
exit "${codes[$((n - 1))]}"
FAKE
chmod +x "$work/fake-zig"

check() { # name, codes, expected status, expected runs
  rm -f "$work/runs"
  echo "$2" >"$work/codes"
  set +e
  bash "$script" "$work/fake-zig" build test >/dev/null 2>&1
  status=$?
  set -e
  runs=$(cat "$work/runs")
  if [[ $status != "$3" || $runs != "$4" ]]; then
    echo "FAIL $1: status $status runs $runs, expected status $3 runs $4"
    exit 1
  fi
  echo "ok $1"
}

check "passes at once" "0" 0 1
check "a failing test is not run again" "1 0" 1 1
check "a crash then a pass" "134 0" 0 2
check "two crashes then a pass" "134 139 0" 0 3
check "three crashes end the run" "134 134 134 0" 134 3
check "a crash then a failing test" "134 1" 1 2
