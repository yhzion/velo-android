#!/usr/bin/env bash
# No Gradle, credentials or network required.
# No workflow sets actions/checkout's sparse-checkout inputs (#617). The self-hosted runner has one work folder
# that the next job reuses, and a non-cone sparse checkout leaves core.sparseCheckout=true in .git/config, so the
# next job's checkout still sees only the sparse files.
set -euo pipefail
cd "$(dirname "$0")/../workflows"
status=0
# Comment lines may name the input; only a YAML key counts.
if grep -nE '^[[:space:]]*(-[[:space:]]+)?sparse-checkout(-cone-mode)?:' ./*.yml; then
  echo "A workflow uses a sparse checkout; see #617." >&2
  status=1
fi
exit "$status"
