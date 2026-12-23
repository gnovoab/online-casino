#!/usr/bin/env bash
# Exact-head reviewer verdict gate (read-only, offline; see review_verdicts.py).
# Verifies required reviewer verdict comments bind the exact PR head SHA. Procedural brake
# only: owner-account comments are not independent cryptography/assurance. Never executes PR code.
# Usage: verify-review-verdicts.sh --pr <n> --head <sha> --base <sha> [--main-tip <sha>]
#        --author <login> --comments <json> [--owner <login>]
# Env fallbacks: PR_NUMBER, PR_HEAD_SHA, PR_BASE_SHA, PR_MAIN_TIP, PR_AUTHOR, PR_COMMENTS_FILE,
# VERDICT_AUTHOR (or GITHUB_REPOSITORY_OWNER). JSON report on stdout; exits 0 PASS, 1 FAIL, 2 misuse.
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
exec python3 "$SCRIPT_DIR/review_verdicts.py" verify "$@"
