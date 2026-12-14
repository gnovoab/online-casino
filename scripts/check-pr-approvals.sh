#!/usr/bin/env bash
# Read-only approval-freshness CLI for open pull requests.
# Checks whether SHA-bound approval comments match the current PR head SHA:
#   - Code Reviewer: APPROVED @ <full head SHA> (all PRs)
#   - Principal Developer: APPROVED @ <full head SHA> (Tier-2 PRs: high-risk paths or labels)
#
# Advisory by default (exits 0). Pass --strict to exit non-zero when any PR is STALE or MISSING.
# Read-only: never posts comments, approves, merges, or prints tokens.
# Run the MAIN copy of this script before merging, not the PR branch's copy:
#   git show origin/main:scripts/check-pr-approvals.sh | bash -s -- --strict <PR_NUMBER>
# (bash -s reads from stdin; the script then needs no file on disk.)

set -euo pipefail

usage() {
  cat <<'EOF'
Usage: scripts/check-pr-approvals.sh [options] [PR_NUMBER]

Checks open pull requests (or a single PR) for fresh SHA-bound reviewer approvals.

Options:
  --repo <owner/repo>  Target GitHub repository (defaults to current git repo)
  --strict             Exit non-zero if any checked PR is STALE or MISSING
  -h, --help           Show this help message

Statuses:
  PASS     Approval comment matches the current full head SHA
  STALE    Approval comment exists only for an older SHA
  MISSING  No approval comment found
  N/A      Tier-2 Principal Developer approval not required for this PR
EOF
}

REPO=""
STRICT=0
PR_NUMBER=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    -h|--help)
      usage
      exit 0
      ;;
    --repo)
      if [[ $# -lt 2 ]]; then
        echo "Error: --repo requires a value (owner/repo)." >&2
        exit 1
      fi
      REPO="$2"
      shift 2
      ;;
    --strict)
      STRICT=1
      shift
      ;;
    -*)
      echo "Error: unknown option '$1'." >&2
      usage >&2
      exit 1
      ;;
    *)
      if [[ -n "$PR_NUMBER" ]]; then
        echo "Error: unexpected extra argument '$1'." >&2
        usage >&2
        exit 1
      fi
      if [[ ! "$1" =~ ^[0-9]+$ ]]; then
        echo "Error: PR_NUMBER must be numeric (got '$1')." >&2
        exit 1
      fi
      PR_NUMBER="$1"
      shift
      ;;
  esac
done

fail_or_advise() {
  local msg="$1"
  printf '%s\n' "$msg" >&2
  if [[ "$STRICT" -eq 1 ]]; then
    exit 1
  fi
  exit 0
}

if ! command -v gh >/dev/null 2>&1; then
  fail_or_advise "Advisory: GitHub CLI ('gh') is not installed or not on PATH; skipping PR approval check."
fi

if ! gh auth status >/dev/null 2>&1; then
  fail_or_advise "Advisory: GitHub CLI is unauthenticated or GitHub is unreachable; skipping PR approval check."
fi

# Build repo flag array safely for bash 3.2+ with set -u
GH_REPO_ARGS=()
if [[ -n "$REPO" ]]; then
  GH_REPO_ARGS=(-R "$REPO")
fi

# Fetch PR data as tab-delimited summary lines via gh's built-in --jq:
#   number \t headRefOid \t tier2_flag \t cr_status \t pd_status
#
# Tier-2 applies to:
#   - PRs labeled "tier-2", "principal", or "high-risk"
#   - PRs touching a high-risk path (migrations, auth/session/refresh, compliance, wallet/ledger,
#     locking, persistence, resilience/cache/rate-limit config, CI workflows, scripts, Dockerfiles,
#     and application config). The path list lives in the is_tier2 jq definition below and must
#     stay in sync with workflows/pr-review-loop.md.
JQ_PROGRAM='
def is_tier2:
  ((.labels // []) | map(.name | ascii_downcase) | any(test("tier-2|principal|high-risk")))
  or
  ((.files // []) | map(.path) | any(
    # Build, CI, container, and approval tooling
    test("(^|/)build\\.gradle(\\.kts)?$|(^|/)settings\\.gradle(\\.kts)?$|(^|/)libs\\.versions\\.toml$")
    or test("^\\.github/workflows/")
    or test("^scripts/")
    or test("(^|/)dockerfile[^/]*$|\\.dockerfile$"; "i")
    # Config that carries secrets, OIDC, pool, or resilience settings
    or test("(^|/)application[^/]*\\.(ya?ml|properties)$|(^|/)\\.env")
    # Domain entities and the player/wallet domain model
    or test("(^|/)(player|wallet)/domain/.*\\.java$")
    # Frontend auth client carrying cookie-bearing requests
    or test("(^|/)frontend/src/api/client\\.ts$")
    # High-risk domain and infrastructure areas (keep in sync with workflows/pr-review-loop.md)
    or test("db/migration/|\\.sql$"; "i")
    or test("auth|session|refresh|token|access-?status|self-?exclusion|compliance|wallet|ledger|registration|idempot|lock|persistence|entity|repository|resilience|cache|rate-?limit|fixed-?window|flyway|datasource|hikari|secret|gamstop|jwt|oidc|security|canvas-?bridge|transaction"; "i")
  ));

def trusted_association:
  (.authorAssociation // "") | IN("OWNER", "MEMBER", "COLLABORATOR");

def role_status($role; $sha):
  # Only maintainer-authored comments count. The verdict must be its own line, and text inside
  # fenced code blocks is ignored. The LATEST verdict for the role wins, so a later
  # "Request Changes" revokes an earlier approval on the same SHA.
  # Normalize CRLF/CR line endings (GitHub web UI comments) so whole-line matching works.
  ((.comments // []) | sort_by(.createdAt) | map(select(trusted_association))
    | map((.body // "") | gsub("\r\n?"; "\n") | gsub("(?s)```.*?```"; ""))) as $bodies
  | ($role + ": APPROVED @ " + $sha) as $exact
  | [ $bodies[]
      | if test("(^|\n)[ \t]*" + $role + ": Request Changes[ \t]*(\n|$)") then "MISSING"
        elif test("(^|\n)[ \t]*" + $exact + "[ \t]*(\n|$)") then "PASS"
        elif test("(^|\n)[ \t]*" + $role + ": APPROVED @ [0-9a-fA-F]{7,40}[ \t]*(\n|$)") then "STALE"
        else empty end
    ]
  | if length == 0 then "MISSING" else last end;

(if type == "array" then . else [.] end)[]
| .headRefOid as $sha
| is_tier2 as $t2
| role_status("Code Reviewer"; $sha) as $cr
| (if $t2 then role_status("Principal Developer"; $sha) else "N/A" end) as $pd
| [(.number | tostring), $sha, (if $t2 then "T2" else "T1" end), $cr, $pd]
| @tsv
'

RAW_ROWS=""
if [[ -n "$PR_NUMBER" ]]; then
  if ! RAW_ROWS="$(gh pr view "$PR_NUMBER" ${GH_REPO_ARGS[@]+"${GH_REPO_ARGS[@]}"} \
    --json number,headRefOid,labels,files,comments \
    --jq "$JQ_PROGRAM" 2>/dev/null)"; then
    fail_or_advise "Advisory: unable to query PR #$PR_NUMBER via gh; skipping PR approval check."
  fi
else
  if ! RAW_ROWS="$(gh pr list ${GH_REPO_ARGS[@]+"${GH_REPO_ARGS[@]}"} --state open \
    --json number,headRefOid,labels,files,comments \
    --jq "$JQ_PROGRAM" 2>/dev/null)"; then
    fail_or_advise "Advisory: unable to list open PRs via gh; skipping PR approval check."
  fi
fi

if [[ -z "$RAW_ROWS" ]]; then
  printf '  (no open PRs)\n'
  exit 0
fi

printf '  %-7s %-9s %-5s %-14s %-14s %-8s\n' "PR" "HEAD" "TIER" "CODE REVIEWER" "PRINCIPAL DEV" "OVERALL"
printf '  %-7s %-9s %-5s %-14s %-14s %-8s\n' "-------" "---------" "-----" "--------------" "--------------" "--------"

FAILURES=0
while IFS=$'\t' read -r num sha tier cr pd; do
  [[ -z "$num" ]] && continue
  short_sha="${sha:0:7}"

  overall="PASS"
  if [[ "$cr" == "MISSING" || "$pd" == "MISSING" ]]; then
    overall="MISSING"
    FAILURES=$((FAILURES + 1))
  elif [[ "$cr" == "STALE" || "$pd" == "STALE" ]]; then
    overall="STALE"
    FAILURES=$((FAILURES + 1))
  fi

  printf '  %-7s %-9s %-5s %-14s %-14s %-8s\n' "#$num" "$short_sha" "$tier" "$cr" "$pd" "$overall"
done <<< "$RAW_ROWS"

if [[ "$STRICT" -eq 1 && "$FAILURES" -gt 0 ]]; then
  exit 1
fi

exit 0
