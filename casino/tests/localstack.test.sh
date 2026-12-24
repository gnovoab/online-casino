#!/usr/bin/env bash
# A failed image build must fail `redeploy` and never restart the stack on the old image.
set -euo pipefail
SCRIPT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../scripts" && pwd)/localstack.sh"
STUB="$(mktemp -d "${TMPDIR:-/tmp}/localstack.XXXXXX")"
trap 'rm -rf "$STUB"' EXIT
cat >"$STUB/docker" <<'STUBEOF'
#!/bin/sh
echo "$*" >>"$(dirname "$0")/calls"
case "$*" in build*casino-local-backend*) exit 1 ;; esac # only the first build fails
STUBEOF
chmod +x "$STUB/docker"
if PATH="$STUB:$PATH" "$SCRIPT" redeploy >/dev/null 2>&1; then echo "FAIL: redeploy succeeded"; exit 1; fi
grep -q '^build ' "$STUB/calls" || { echo "FAIL: build not attempted"; exit 1; }
if grep -q ' up ' "$STUB/calls"; then echo "FAIL: stack started after a failed build"; exit 1; fi
echo "PASS"
