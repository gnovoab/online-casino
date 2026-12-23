#!/usr/bin/env bash
# Offline self-tests for the exact-head reviewer verdict gate (verify-review-verdicts.sh).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SCRIPT="$ROOT/scripts/ci/verify-review-verdicts.sh"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
pass() { echo "PASS: $*"; }
fail() { echo "FAIL: $*" >&2; exit 1; }
repo="$tmp/repo"
git init -q -b main "$repo"
git -C "$repo" config user.email ci@example.invalid
git -C "$repo" config user.name ci
mkdir -p "$repo/casino/docs" "$repo/.github/workflows" "$repo/casino/frontend"
printf 'base\n' > "$repo/README.md"
printf 'base\n' > "$repo/casino/docs/base.md"
printf 'name: base\njobs:\n  a:\n    steps:\n      - run: echo a\n  b:\n    steps:\n      - run: echo b\n' > "$repo/.github/workflows/casino-ci.yml"
git -C "$repo" add -A && git -C "$repo" commit -qm base
base="$(git -C "$repo" rev-parse HEAD)"
branch_with_file() {
  local name="$1" path="$2" content="$3"
  git -C "$repo" checkout -qb "$name" "$base"
  mkdir -p "$(dirname "$repo/$path")"
  printf '%s\n' "$content" > "$repo/$path"
  git -C "$repo" add -A && git -C "$repo" commit -qm "$name"
  git -C "$repo" rev-parse HEAD
}
routine_head="$(branch_with_file routine casino/docs/note.md hello)"
wallet_head="$(branch_with_file wallet casino/backend/src/main/java/com/gnovoab/casino/wallet/WalletService.java 'class WalletService {}')"
sec_head="$(branch_with_file security_only casino/frontend/nginx/nginx.conf 'worker_processes 1;')"
deps_head="$(branch_with_file deps casino/frontend/package-lock.json '{}')"
both_head="$(branch_with_file both casino/backend/src/main/java/com/gnovoab/casino/shared/security/SecurityConfig.java 'class SecurityConfig {}')"
git -C "$repo" checkout -q main
write_comments() {
  local out="$1"; shift
  python3 - "$out" "$@" <<'PY'
import json, sys
out, specs = sys.argv[1], sys.argv[2:]
items = []
for i, spec in enumerate(specs):
    kind, login, body = spec.split("|", 2)
    items.append({"id": f"IC_{i}", "author": {"login": login, "type": kind},
                  "url": f"https://example.invalid/pull/80#issuecomment-{i}",
                  "createdAt": f"2026-12-23T00:00:{i:02d}Z", "body": body})
open(out, "w", encoding="utf-8").write(json.dumps(items))
PY
}
gate() {
  local head="$1" base_sha="$2" main_tip="$3" comments="$4" author="${5:-gnovoab}"
  (cd "$repo" && bash "$SCRIPT" --pr 80 --head "$head" --base "$base_sha" --main-tip "$main_tip" --author "$author" --owner gnovoab --comments "$comments")
}
expect_pass() {
  local name="$1" out; shift
  if ! out="$(gate "$@" 2>"$tmp/err")"; then fail "$name: gate failed: $(cat "$tmp/err") $out"; fi
  printf '%s' "$out" | python3 -c 'import json,sys; d=json.load(sys.stdin); raise SystemExit(0 if d.get("gate_result")=="PASS" and not d.get("reason_codes") else 1)' || fail "$name wrong PASS report: $out"
  pass "$name"
}
expect_fail() {
  local name="$1" code="$2" out; shift 2
  if out="$(gate "$@" 2>"$tmp/err")"; then fail "$name unexpectedly passed: $out"; fi
  printf '%s' "$out" | python3 -c 'import json,sys; d=json.load(sys.stdin); raise SystemExit(0 if d.get("gate_result")=="FAIL" and sys.argv[1] in d.get("reason_codes",[]) else 1)' "$code" || fail "$name missing $code: $out"
  pass "$name"
}
assert_report() {
  local name="$1" rpt="$2" expr="$3"
  printf '%s' "$rpt" | python3 -c 'import json,sys; d=json.load(sys.stdin); raise SystemExit(0 if eval(sys.argv[1], {"d": d, "len": len}) else 1)' "$expr" || fail "$name assertion failed: $rpt"
  pass "$name"
}
c="$tmp/comments.json"

write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $routine_head (reviewed)."
out="$(gate "$routine_head" "$base" "$base" "$c")"
assert_report "routine PR passes with exact-head Code Reviewer approval" "$out" 'd["gate_result"]=="PASS" and d["required_roles"]==["Code Reviewer"] and d["verdicts"]["Code Reviewer"]["state"]=="approved"'
assert_report "provenance limitation recorded (owner account is procedural, not independent proof)" "$out" 'd["provenance"]["independent_provenance"] is False and d["provenance"]["author_matches_pr_author"] is True and d["provenance"]["verdict_author_allowlist"]==["gnovoab"] and "not independent" in d["provenance"]["limitation"]'
assert_report "evidence metadata exact" "$out" 'd["verdicts"]["Code Reviewer"]["latest"]["author"]=="gnovoab" and d["verdicts"]["Code Reviewer"]["latest"]["comment_id"]=="IC_0" and d["verdicts"]["Code Reviewer"]["latest"]["verdict"]=="APPROVED" and d["verdicts"]["Code Reviewer"]["latest"]["sha"]=="'"$routine_head"'" and d["verdicts"]["Code Reviewer"]["latest"]["url"].startswith("https://example.invalid/") and d["verdicts"]["Code Reviewer"]["latest"]["author_matches_pr_author"] is True'
write_comments "$c"
expect_fail "missing Code Reviewer verdict fails closed" MISSING_CODE_REVIEWER_VERDICT "$routine_head" "$base" "$base" "$c"
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $base"
expect_fail "stale approval at another SHA fails" STALE_CODE_REVIEWER_APPROVAL "$routine_head" "$base" "$base" "$c"
write_comments "$c" "User|gnovoab|Code Reviewer: Request Changes @ $routine_head (fix)"
expect_fail "Request Changes at exact head fails" OPEN_REQUEST_CHANGES "$routine_head" "$base" "$base" "$c"
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $routine_head" "User|gnovoab|Code Reviewer: Request Changes @ $routine_head (regression)"
expect_fail "later Request Changes overrides approval" OPEN_REQUEST_CHANGES "$routine_head" "$base" "$base" "$c"
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $routine_head" "User|gnovoab|Principal Developer: Request Changes (H1) and Code Reviewer: Request Changes (B1)"
expect_fail "unscoped Request Changes fails closed" OPEN_REQUEST_CHANGES "$routine_head" "$base" "$base" "$c"
write_comments "$c" "User|gnovoab|Code Reviewer: Request Changes @ $base" "User|gnovoab|Code Reviewer: APPROVED @ $routine_head."
expect_pass "old Request Changes superseded by exact-head approval (trailing period accepted)" "$routine_head" "$base" "$base" "$c"
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ ${routine_head:0:12}"
expect_fail "short-SHA approval fails malformed" MALFORMED_CODE_REVIEWER_APPROVAL "$routine_head" "$base" "$base" "$c"
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED"
expect_fail "approval without SHA fails malformed" MALFORMED_CODE_REVIEWER_APPROVAL "$routine_head" "$base" "$base" "$c"
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $routine_head; Code Reviewer: Request Changes @ $routine_head"
expect_fail "conflicting verdicts in one comment fail" CONFLICTING_VERDICTS "$routine_head" "$base" "$base" "$c"
write_comments "$c" "User|mallory|Code Reviewer: APPROVED @ $routine_head"
expect_fail "non-owner verdict comment is ignored" MISSING_CODE_REVIEWER_VERDICT "$routine_head" "$base" "$base" "$c"
write_comments "$c" "Bot|gnovoab|Code Reviewer: APPROVED @ $routine_head"
expect_fail "bot verdict comment is ignored" MISSING_CODE_REVIEWER_VERDICT "$routine_head" "$base" "$base" "$c"
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $routine_head" "User|mallory|Code Reviewer: Request Changes @ $routine_head"
out="$(gate "$routine_head" "$base" "$base" "$c")"
assert_report "non-owner verdict-looking comment is recorded as ignored and cannot block" "$out" 'd["gate_result"]=="PASS" and len(d["ignored_verdict_comments"])==1 and d["ignored_verdict_comments"][0]["author"]=="mallory" and d["ignored_verdict_comments"][0]["reason"]=="untrusted_author"'

write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $wallet_head"
expect_fail "Tier-2 wallet path requires Principal Developer" MISSING_PRINCIPAL_DEVELOPER_VERDICT "$wallet_head" "$base" "$base" "$c"
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $wallet_head" "User|gnovoab|Principal Developer: APPROVED @ $wallet_head (Tier 2; no findings)."
out="$(gate "$wallet_head" "$base" "$base" "$c")"
assert_report "Tier-2 wallet path passes with Code Reviewer + Principal" "$out" 'd["gate_result"]=="PASS" and d["required_roles"]==["Code Reviewer","Principal Developer"] and d["routing"]["tier2_required"] is True and d["routing"]["security_required"] is False and any(p["path"].endswith("WalletService.java") for p in d["routing"]["high_risk_paths"])'
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $sec_head"
expect_fail "security-only path requires Security Reviewer" MISSING_SECURITY_REVIEWER_VERDICT "$sec_head" "$base" "$base" "$c"
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $sec_head" "User|gnovoab|Security Reviewer: APPROVED @ $sec_head (advisory)."
out="$(gate "$sec_head" "$base" "$base" "$c")"
assert_report "security-only path passes with Code Reviewer + Security and no Principal" "$out" 'd["gate_result"]=="PASS" and d["required_roles"]==["Code Reviewer","Security Reviewer"] and d["routing"]["tier2_required"] is False and d["routing"]["security_required"] is True'
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $deps_head" "User|gnovoab|Principal Developer: APPROVED @ $deps_head" "User|gnovoab|Security Reviewer: APPROVED @ $deps_head (advisory)."
out="$(gate "$deps_head" "$base" "$base" "$c")"
assert_report "dependency lockfile requires and passes all three verdicts" "$out" 'd["gate_result"]=="PASS" and d["required_roles"]==["Code Reviewer","Principal Developer","Security Reviewer"]'
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $both_head" "User|gnovoab|Principal Developer: APPROVED @ $both_head"
expect_fail "security code path also requires Security Reviewer" MISSING_SECURITY_REVIEWER_VERDICT "$both_head" "$base" "$base" "$c"
write_comments "$c" "User|gnovoab|Reviewer verdicts at head $both_head (static reviews). Code Reviewer: APPROVED @ $both_head. Principal Developer: APPROVED @ $both_head. Security Reviewer: APPROVED @ $both_head (advisory). Non-blocking: x."
expect_pass "combined coordinator verdict summary parsed for all three roles" "$both_head" "$base" "$base" "$c"
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $routine_head" "User|gnovoab|Ready for Principal sign-off @ $routine_head"
expect_fail "Ready for Principal sign-off marker requires Principal verdict" MISSING_PRINCIPAL_DEVELOPER_VERDICT "$routine_head" "$base" "$base" "$c"
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $routine_head" "User|gnovoab|Ready for Principal sign-off @ $routine_head" "User|gnovoab|Principal Developer: APPROVED @ $routine_head"
expect_pass "Principal escalation marker satisfied by exact-head approval" "$routine_head" "$base" "$base" "$c"

python3 - "$c" "$routine_head" <<'PY'
import json, sys
body = f"Code Reviewer: APPROVED @ {sys.argv[2]}"
json.dump({"comments": [{"id": 12345, "user": {"login": "gnovoab", "type": "User"},
                         "html_url": "https://github.com/x/y/pull/80#issuecomment-12345",
                         "created_at": "2026-12-23T00:00:00Z", "body": body}]}, open(sys.argv[1], "w"))
PY
expect_pass "wrapped REST-shaped comments JSON accepted" "$routine_head" "$base" "$base" "$c"
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $routine_head"
expect_fail "missing comments file fails closed" COMMENTS_EVIDENCE_MISSING "$routine_head" "$base" "$base" "$tmp/absent.json"
printf '{bad' > "$tmp/bad.json"
expect_fail "malformed comments JSON fails closed" COMMENTS_JSON_INVALID "$routine_head" "$base" "$base" "$tmp/bad.json"
printf '{"comments":"wrong"}' > "$tmp/bad.json"
expect_fail "wrong comments JSON shape fails closed" COMMENTS_JSON_INVALID "$routine_head" "$base" "$base" "$tmp/bad.json"
expect_fail "invalid head SHA fails closed" INVALID_HEAD_SHA "short" "$base" "$base" "$c"
expect_fail "invalid base SHA fails closed" INVALID_BASE_SHA "$routine_head" "short" "$base" "$c"
expect_fail "diff failure fails closed" DIFF_FAILED "$routine_head" "0000000000000000000000000000000000000000" "$base" "$c"
rc=0; (cd "$repo" && bash "$SCRIPT" --pr >/dev/null 2>&1) || rc=$?
[[ "$rc" -eq 2 ]] || fail "CLI misuse expected exit 2, got $rc"; pass "CLI misuse exits 2"
rc=0; (cd "$repo" && bash "$SCRIPT" --pr 80 --head "$routine_head" --base "$base" --main-tip "$base" --author gnovoab --owner gnovoab --comments "$c" --bogus x >/dev/null 2>&1) || rc=$?
[[ "$rc" -eq 2 ]] || fail "unknown option expected exit 2, got $rc"; pass "unknown option exits 2"

# --- documented clean-merge carry-over to a new head ---
git -C "$repo" checkout -qb carry "$base"
printf 'carry\n' > "$repo/casino/docs/carry.md"
git -C "$repo" add -A && git -C "$repo" commit -qm carry
h1="$(git -C "$repo" rev-parse HEAD)"
git -C "$repo" checkout -q main
printf 'main1\n' > "$repo/casino/docs/main1.md"
git -C "$repo" add -A && git -C "$repo" commit -qm main1
m1="$(git -C "$repo" rev-parse HEAD)"
git -C "$repo" checkout -q carry && git -C "$repo" merge --no-edit -m "Merge main into carry" main >/dev/null
h2="$(git -C "$repo" rev-parse HEAD)"
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $h1"
out="$(gate "$h2" "$m1" "$m1" "$c")"
assert_report "clean merge of main carries over Code Reviewer approval" "$out" 'd["gate_result"]=="PASS" and d["verdicts"]["Code Reviewer"]["state"]=="approved_via_carry_over" and d["verdicts"]["Code Reviewer"]["carry_over"]["from_sha"]=="'"$h1"'" and len(d["verdicts"]["Code Reviewer"]["carry_over"]["steps"])==1'
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $h1"
expect_fail "carry-over requires merged main to be an ancestor of main tip" STALE_CODE_REVIEWER_APPROVAL "$h2" "$base" "$base" "$c"
git -C "$repo" checkout -q main
printf 'main2\n' > "$repo/casino/docs/main2.md"
git -C "$repo" add -A && git -C "$repo" commit -qm main2
m2="$(git -C "$repo" rev-parse HEAD)"
git -C "$repo" checkout -q carry && git -C "$repo" merge --no-edit -m "Merge main again" main >/dev/null
h3="$(git -C "$repo" rev-parse HEAD)"
out="$(gate "$h3" "$m2" "$m2" "$c")"
assert_report "multi-step clean-merge chain carries over approval" "$out" 'd["gate_result"]=="PASS" and d["verdicts"]["Code Reviewer"]["state"]=="approved_via_carry_over" and len(d["verdicts"]["Code Reviewer"]["carry_over"]["steps"])==2'
git -C "$repo" checkout -qb dirty "$base"
printf 'dirty\n' > "$repo/casino/docs/dirty.md"
git -C "$repo" add -A && git -C "$repo" commit -qm dirty
dh1="$(git -C "$repo" rev-parse HEAD)"
git -C "$repo" checkout -q main
printf 'main3\n' > "$repo/casino/docs/main3.md"
git -C "$repo" add -A && git -C "$repo" commit -qm main3
m3="$(git -C "$repo" rev-parse HEAD)"
git -C "$repo" checkout -q dirty && git -C "$repo" merge --no-edit -m "Merge main into dirty" main >/dev/null
printf 'edited-beyond-merge\n' > "$repo/casino/docs/dirty.md"
git -C "$repo" add -A && git -C "$repo" commit -q --amend --no-edit
dh2="$(git -C "$repo" rev-parse HEAD)"
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $dh1"
expect_fail "edits beyond the merge commit break carry-over" STALE_CODE_REVIEWER_APPROVAL "$dh2" "$m3" "$m3" "$c"

# --- Principal delta check required when main and PR both touch a Tier-2 path ---
git -C "$repo" checkout -qb overlap main
printf '# branch-change\n' >> "$repo/.github/workflows/casino-ci.yml"
git -C "$repo" add -A && git -C "$repo" commit -qm overlap
oh1="$(git -C "$repo" rev-parse HEAD)"
git -C "$repo" checkout -q main
python3 - "$repo/.github/workflows/casino-ci.yml" <<'PY'
import sys
path = sys.argv[1]
text = open(path, encoding="utf-8").read().replace("name: base", "name: base-main", 1)
open(path, "w", encoding="utf-8").write(text)
PY
git -C "$repo" add -A && git -C "$repo" commit -qm main-workflow
om="$(git -C "$repo" rev-parse HEAD)"
git -C "$repo" checkout -q overlap && git -C "$repo" merge --no-edit -m "Merge main into overlap" main >/dev/null
oh2="$(git -C "$repo" rev-parse HEAD)"
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $oh1" "User|gnovoab|Principal Developer: APPROVED @ $oh1" "User|gnovoab|Security Reviewer: APPROVED @ $oh1 (advisory)."
out="$(gate "$oh2" "$om" "$om" "$c" 2>/dev/null || true)"
printf '%s' "$out" | python3 -c 'import json,sys; d=json.load(sys.stdin); raise SystemExit(0 if d.get("gate_result")=="FAIL" and "PRINCIPAL_DELTA_CHECK_REQUIRED" in d.get("reason_codes",[]) and d["verdicts"]["Code Reviewer"]["state"]=="approved_via_carry_over" and d["verdicts"]["Security Reviewer"]["state"]=="approved_via_carry_over" else 1)' || fail "Tier-2 overlap must require Principal delta check: $out"
pass "Tier-2 overlap blocks Principal carry-over while Code/Security carry over"
write_comments "$c" "User|gnovoab|Code Reviewer: APPROVED @ $oh1" "User|gnovoab|Principal Developer: APPROVED @ $oh1" "User|gnovoab|Security Reviewer: APPROVED @ $oh1 (advisory)." "User|gnovoab|Principal Developer: APPROVED @ $oh2 (carry-over delta check, no findings)."
out="$(gate "$oh2" "$om" "$om" "$c")"
assert_report "fresh Principal approval at new head satisfies Tier-2 delta check" "$out" 'd["gate_result"]=="PASS" and d["required_roles"]==["Code Reviewer","Principal Developer","Security Reviewer"] and d["verdicts"]["Principal Developer"]["state"]=="approved" and d["routing"]["tier2_required"] is True and d["routing"]["security_required"] is True'
echo "All reviewer verdict gate self-tests passed."
