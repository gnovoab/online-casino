#!/usr/bin/env bash
# Deterministic, read-only PR size measurement/report for Stage 2 CI evidence.
# Exits 0 for any valid measurement, including over_ceiling=true; non-zero only for input,
# git, or malformed-numstat tooling errors (ERROR[CODE] on stderr); prints read-only JSON to stdout.
# Preserves check-pr-size.sh test exclusions and binary sentinel (ceiling+1 per binary non-test file).
# Usage: measure-pr-size.sh --base <40-char-sha> --head <40-char-sha> --pr <number> --author <login>
# Env fallbacks: PR_BASE_SHA, PR_HEAD_SHA, PR_NUMBER, PR_AUTHOR.
# JSON fields: author, base_sha, binary_non_test_files, ceiling, head_sha, measurement_ok,
# non_test_changed_lines, over_ceiling, pr_number, test_changed_lines.
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
exec python3 "$SCRIPT_DIR/pr_size.py" measure "$@"
