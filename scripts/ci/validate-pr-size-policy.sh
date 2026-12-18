#!/usr/bin/env bash
# Strict Stage 2 PR size policy, separate from mechanical report-only measurement.
# PASS iff trusted measurement succeeds and non-test lines <= 400, or over 400 with exactly one
# current-head, owner-authored OWNER-SIZE-EXCEPTION-AUTHORIZED record whose measured lines match
# trusted measurement and are <= its authorised maximum (record default ceiling must be 400).
# Legacy SIZE-EXCEPTION-APPROVED markers never authorise this policy.
# Read-only; never executes PR code. JSON fields: policy_result, reason_code, message,
# governance_model, measurement fields, exception (on PASS); exits 1 failure, 2 CLI misuse.
# Usage: validate-pr-size-policy.sh --base <sha> --head <sha> --pr <n> --author <login> --comments <json> [--owner <login>]
# Env fallbacks: PR_BASE_SHA, PR_HEAD_SHA, PR_NUMBER, PR_AUTHOR, PR_COMMENTS_FILE, SIZE_EXCEPTION_OWNER/GITHUB_REPOSITORY_OWNER.
#
# Owner exception record (exact block in a PR comment authored by the repository owner login;
# exactly one current-head record; stale-head records are ignored only when a unique current-head
# record exists, but any head change still requires a fresh authorization):
#   OWNER-SIZE-EXCEPTION-AUTHORIZED
#   pr=<PR number>
#   head-sha=<full 40-char lowercase sha; any push/amend/rebase invalidates>
#   measured-non-test-lines=<trusted non-test changed lines>
#   default-ceiling=400
#   authorized-max-lines=<explicit owner authorization, >= measured lines>
#   justification=<1-500 printable chars engineering justification>
#   decision-reference=https://github.com/<path-to-recorded-human-decision>
#   END-OWNER-SIZE-EXCEPTION-AUTHORIZED
# Operational guidance: marker tokens may appear only as exact record blocks in over-ceiling PR
# comments; automation must not quote them in prose. Lookalike comments containing marker tokens
# fail closed (EXCEPTION_RECORD_MALFORMED / UNTRUSTED_EXCEPTION_AUTHOR); hide or delete the
# offending comment (or edit out the token) and rerun; a valid owner record is still required.
# This is PROCEDURAL HUMAN GOVERNANCE, not technically independent human approval: a shared
# GitHub identity cannot distinguish the human owner from an agent using the owner account/token.
# Agents must not grant, infer, fabricate, or extend owner authorization.
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
exec python3 "$SCRIPT_DIR/pr_size.py" validate "$@"
