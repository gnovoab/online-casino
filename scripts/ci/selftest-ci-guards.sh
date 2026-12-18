#!/usr/bin/env bash
# Local positive/negative verification for the online-casino CI assurance guard scripts.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
CI="$ROOT/scripts/ci"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
pass() { echo "PASS: $*"; }
fail() { echo "FAIL: $*" >&2; exit 1; }
expect_fail() { local name="$1"; shift; if "$@" >/dev/null 2>&1; then fail "$name unexpectedly passed"; fi; pass "$name"; }
repo="$tmp/repo"
git init -q "$repo"
git -C "$repo" config user.email ci@example.invalid
git -C "$repo" config user.name ci
printf 'base\n' > "$repo/README.md"
mkdir -p "$repo/casino-games/slot-engine/backend"; printf 'keep\n' > "$repo/casino-games/slot-engine/backend/keep.txt"
git -C "$repo" add .
git -C "$repo" commit -qm base
base="$(git -C "$repo" rev-parse HEAD)"
git -C "$repo" checkout -qb rename_out "$base"
git -C "$repo" mv casino-games/slot-engine/backend/keep.txt moved.txt; git -C "$repo" commit -qm rename_out
branch_commit() {
  local name="$1"; shift
  git -C "$repo" checkout -qb "$name" "$base"
  for item in "$@"; do mkdir -p "$(dirname "$repo/${item%%:*}")"; printf '%s\n' "${item#*:}" > "$repo/${item%%:*}"; done
  git -C "$repo" add .
  git -C "$repo" commit -qm "$name"
  git -C "$repo" rev-parse HEAD
}
branch_commit slot "casino-games/slot-engine/backend/app.txt:slot" >/dev/null
branch_commit unicode_slot "casino-games/slot-engine/ü/app.txt:slot" >/dev/null
branch_commit unrelated "notes.md:docs" >/dev/null
branch_commit small "prod.py:one" >/dev/null
git -C "$repo" checkout -qb over "$base"
seq 1 401 > "$repo/prod.txt"
git -C "$repo" add prod.txt; git -C "$repo" commit -qm over
over_head="$(git -C "$repo" rev-parse HEAD)"
git -C "$repo" checkout -qb testonly "$base"
mkdir -p "$repo/pkg/src/test/java" "$repo/web/e2e"
seq 1 500 > "$repo/pkg/src/test/java/T.java"
printf 'x\n' > "$repo/web/app.test.ts"; printf 'y\n' > "$repo/prod.ts"
git -C "$repo" add .; git -C "$repo" commit -qm testonly
testonly_head="$(git -C "$repo" rev-parse HEAD)"
git -C "$repo" checkout -qb binary "$base" && printf '\0' > "$repo/blob.bin" && git -C "$repo" add blob.bin && git -C "$repo" commit -qm binary
binary_head="$(git -C "$repo" rev-parse HEAD)"
git -C "$repo" checkout -qb prodfalse "$base"
mkdir -p "$repo/src/latest.test"; seq 1 401 > "$repo/src/latest.test/prod.java"; git -C "$repo" add .; git -C "$repo" commit -qm prodfalse
prod_head="$(git -C "$repo" rev-parse HEAD)"
slot_check() { (cd "$repo" && EVENT_NAME="$1" PR_BASE_SHA="$2" bash "$CI/detect-slot-engine-changes.sh"); }
git -C "$repo" checkout -q slot
out="$(slot_check pull_request "$base")"; [[ "$out" == *"required: true (slot_engine_paths_changed)"* ]] || fail "slot PR: $out"; pass "slot path change runs full checks"
git -C "$repo" checkout -q unicode_slot
out="$(slot_check pull_request "$base")"; [[ "$out" == *"required: true (slot_engine_paths_changed)"* ]] || fail "non-ASCII slot PR: $out"; pass "non-ASCII slot path runs full checks"
git -C "$repo" checkout -q rename_out
out="$(slot_check pull_request "$base")"; [[ "$out" == *"required: true (slot_engine_paths_changed)"* ]] || fail "rename out slot PR: $out"; pass "slot file renamed out runs full checks"
git -C "$repo" checkout -q unrelated
out="$(slot_check pull_request "$base")"; [[ "$out" == *"required: false (no_slot_engine_paths_changed)"* ]] || fail "unrelated PR: $out"; pass "unrelated PR skips slot checks deterministically"
out="$(slot_check push "")"; [[ "$out" == *"required: true (fail_safe_non_pr_or_unresolved_diff)"* ]] || fail "push main: $out"; pass "push main runs full checks fail-safe"
out="$(cd "$tmp" && EVENT_NAME=pull_request PR_BASE_SHA="$base" bash "$CI/detect-slot-engine-changes.sh")"; [[ "$out" == *"required: true (fail_safe_non_pr_or_unresolved_diff)"* ]] || fail "missing diff: $out"; pass "missing base/diff runs full checks fail-safe"
size_cmd() { (cd "$repo" && bash "$CI/check-pr-size.sh" --base "$base" --head "$1" --author "$2" --comments "$3" --approvers gnovoab); }
git -C "$repo" checkout -q small
size_cmd "$(git -C "$repo" rev-parse HEAD)" dev "" >/dev/null && pass "under/at-ceiling PR passes size gate"
git -C "$repo" checkout -q "$base"
size_cmd "$base" dev "" >/dev/null && pass "empty/absent diff passes size gate"
git -C "$repo" checkout -q testonly
size_cmd "$testonly_head" dev "" >/dev/null && pass "test-only changes excluded from size accounting"
git -C "$repo" checkout -q over
expect_fail "over-ceiling without marker" size_cmd "$over_head" dev ""
printf '[{"id":1,"author":{"login":"gnovoab"},"body":"SIZE-EXCEPTION-APPROVED head-sha=%s"}]' "$over_head" > "$tmp/valid.json"
size_cmd "$over_head" dev "$tmp/valid.json" >/dev/null && pass "over-ceiling with valid non-author code-owner marker"
printf '[{"id":2,"author":{"login":"dev"},"body":"SIZE-EXCEPTION-APPROVED head-sha=%s"}]' "$over_head" > "$tmp/self.json"
expect_fail "PR author self-approval marker" size_cmd "$over_head" dev "$tmp/self.json"
printf '[{"id":3,"author":{"login":"mallory"},"body":"SIZE-EXCEPTION-APPROVED head-sha=%s"}]' "$over_head" > "$tmp/unauth.json"
expect_fail "unauthorized marker author" size_cmd "$over_head" dev "$tmp/unauth.json"
printf '[{"id":4,"author":{"login":"gnovoab"},"body":"SIZE-EXCEPTION-APPROVED head-sha=%s"}]' "0000000000000000000000000000000000000000" > "$tmp/stale.json"
expect_fail "stale head SHA marker" size_cmd "$over_head" dev "$tmp/stale.json"
printf '[{"id":5,"author":{"login":"gnovoab","type":"Bot"},"body":"SIZE-EXCEPTION-APPROVED head-sha=%s"}]' "$over_head" > "$tmp/bot.json"
expect_fail "bot marker author" size_cmd "$over_head" dev "$tmp/bot.json"
expect_fail "over-ceiling with missing comments evidence" size_cmd "$over_head" dev "$tmp/absent.json"
git -C "$repo" checkout -q binary
expect_fail "binary non-test file requires exception" size_cmd "$binary_head" dev ""
git -C "$repo" checkout -q prodfalse
expect_fail "production .test. path is not excluded" size_cmd "$prod_head" dev ""
build="$tmp/evidence"
mkdir -p "$build/test-results/test" "$build/reports/jacoco/test"
junit() { printf '<testsuite tests="%s" failures="%s" errors="0" skipped="%s"/>\n' "$1" "$2" "$3" > "$build/test-results/test/TEST-demo.xml"; }
jacoco() { printf '<report><package name="%s"><counter type="LINE" missed="0" covered="%s"/></package></report>\n' "$1" "$2" > "$build/reports/jacoco/test/jacocoTestReport.xml"; }
evidence_cmd() { bash "$CI/verify-test-evidence.sh" --build-dir "$build" --package-prefix "$1"; }
junit 2 0 0; jacoco com/example/app 10
evidence_cmd com.example.app >/dev/null && pass "valid JUnit and JaCoCo evidence passes"
junit 0 0 0; expect_fail "zero-test evidence" evidence_cmd com.example.app
junit 2 0 1; expect_fail "skipped-test evidence" evidence_cmd com.example.app
junit 2 1 0; expect_fail "failed-test evidence" evidence_cmd com.example.app
junit 2 0 0; expect_fail "missing JaCoCo package scope" evidence_cmd com.example.missing
rm -f "$build/reports/jacoco/test/jacocoTestReport.xml"; expect_fail "missing JaCoCo report" evidence_cmd com.example.app
expect_fail "missing OpenAPI spec fails validation" bash "$CI/check-openapi-contracts.sh" "$tmp/missing-openapi.yaml"
echo "All CI guard self-tests passed."
