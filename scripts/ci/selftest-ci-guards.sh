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
preview_check() { (cd "$repo" && git checkout -q "$1" && EVENT_NAME=pull_request PR_BASE_SHA="$base" bash "$CI/detect-preview-changes.sh"); }
out="$(preview_check slot)"; [[ "$out" == *"required: false"* ]] || fail "slot-only preview scope: $out"; pass "slot-only change skips preview lifecycle"
out="$(preview_check small)"; [[ "$out" == *"required: true (preview_or_unknown_paths_changed)"* ]] || fail "unknown path preview scope: $out"; pass "unknown path runs preview lifecycle"
preview_scope() { (cd "$repo" && git checkout -q "$1" && EVENT_NAME="$2" PR_BASE_SHA="$3" bash "$CI/detect-preview-changes.sh"); }
expect_scope() { local name="$1" want="$2" out; shift 2; out="$(preview_scope "$@")"; [[ "$out" == *"required: $want"* ]] || fail "$name: $out"; pass "$name"; }
expect_scope "push runs preview lifecycle" true slot push ""
expect_scope "missing base runs preview lifecycle" true slot pull_request ""
expect_scope "unresolvable base runs preview lifecycle" true slot pull_request 0000000000000000000000000000000000000000
expect_scope "non-ASCII unrelated path skips preview lifecycle" false unicode_slot pull_request "$base"
branch_commit unicode_preview "casino/frontend/ü.ts:x" >/dev/null
expect_scope "non-ASCII preview path runs preview lifecycle" true unicode_preview pull_request "$base"
branch_commit root_docs "casino/notes.md:x" "casino/specs/a.md:x" >/dev/null
expect_scope "documentation markdown skips preview lifecycle" false root_docs pull_request "$base"
branch_commit nested_md "casino/frontend/src/content.md:x" >/dev/null
expect_scope "markdown inside sources runs preview lifecycle" true nested_md pull_request "$base"
preview_base="$(branch_commit preview_base "casino/scripts/tool.sh:x")"
git -C "$repo" checkout -qb preview_rename_out "$preview_base"
git -C "$repo" mv casino/scripts/tool.sh casino-games/tool.sh; git -C "$repo" commit -qm preview_rename_out
expect_scope "rename out of preview path runs preview lifecycle" true preview_rename_out pull_request "$preview_base"
# Preview CI helpers: redaction, failure log tails, leak scan, seed version and fail-closed checks.
. "$CI/preview-ci-lib.sh"
lib="$tmp/lib"; mkdir -p "$lib/preview/logs" "$lib/preview/state" "$lib/bin"
token="$(printf 'eyJ%s.eyJ%s.%s' header claims signature)" # assembled: no token literal in the repository
printf 'PREVIEW_DB_PASSWORD=selftest-secret\n' >"$lib/preview/state/preview.env"
: >"$lib/secrets"; collect_secrets "$lib/secrets" "$lib/preview/state/preview.env" "$lib/absent.env"
printf 'compile error selftest-secret %s\n' "$token" >"$lib/preview/logs/build-backend.log"
out="$(print_log_tails "$lib/secrets" "$lib" 5)"
[[ "$out" == *"compile error [redacted] [redacted]"* && "$out" != *selftest-secret* && "$out" != *eyJ* ]] || fail "log tails: $out"
pass "failure log tails are printed redacted"
expect_fail "leak scan rejects a secret" logs_are_clean "$lib/secrets" "$lib/preview/logs"
printf '%s\n' "$token" >"$lib/preview/logs/build-backend.log"
expect_fail "leak scan rejects a token" logs_are_clean "$lib/secrets" "$lib/preview/logs"
expect_fail "leak scan fails when it cannot read" logs_are_clean "$lib/secrets" "$lib/absent"
echo clean >"$lib/preview/logs/build-backend.log"
logs_are_clean "$lib/secrets" "$lib/preview/logs" || fail "clean logs rejected"; pass "leak scan accepts clean logs"
for bad in unseeded invalid unknown ""; do
  printf '[preview] dataset version: %s\n' "$bad" >"$lib/out"
  expect_fail "seed version '$bad' rejected" seeded_version "$lib/out"
done
printf '[preview] dataset version: preview-demo-v1\n' >"$lib/out"
[[ "$(seeded_version "$lib/out")" == preview-demo-v1 ]] || fail "real seed version"; pass "real seed version accepted"
printf '#!/usr/bin/env bash\nexit 1\n' >"$lib/bin/docker"; chmod +x "$lib/bin/docker"
PATH="$lib/bin:$PATH" expect_fail "docker error is not read as absent" docker_absent x ps
printf '#!/usr/bin/env bash\necho x\n' >"$lib/bin/docker"
PATH="$lib/bin:$PATH" expect_fail "listed docker resource is present" docker_absent x ps
PATH="$lib/bin:$PATH" docker_absent y ps || fail "absent docker resource"; pass "unlisted docker resource is absent"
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
# --- Stage 2 PR size measurement/report and strict policy (governed solo-owner exception) ---
measure_cmd() { (cd "$repo" && bash "$CI/measure-pr-size.sh" "$@"); }
policy_cmd() { (cd "$repo" && bash "$CI/validate-pr-size-policy.sh" --owner gnovoab "$@"); }
expect_measure_fail() {
  local name="$1" code="$2" err; shift 2
  if err="$(measure_cmd "$@" 2>&1 >/dev/null)"; then fail "$name unexpectedly passed"; fi
  [[ "$err" == *"ERROR[$code]"* ]] || fail "$name wrong code: $err"
  pass "$name"
}
expect_policy_result() {
  local name="$1" expected="$2" code="$3" out; shift 3
  if [[ "$expected" == PASS ]]; then out="$(policy_cmd "$@" 2>/dev/null)" || fail "$name failed: $out"
  elif out="$(policy_cmd "$@" 2>/dev/null)"; then fail "$name unexpectedly passed"; fi
  python3 -c 'import json,sys; d=json.loads(sys.argv[3]); raise SystemExit(0 if d.get("policy_result")==sys.argv[1] and d.get("reason_code")==sys.argv[2] else 1)' "$expected" "$code" "$out" || fail "$name exact JSON result mismatch: $out"
  pass "$name"
}
expect_policy_pass() { expect_policy_result "$1" PASS "$2" "${@:3}"; }
expect_policy_fail() { expect_policy_result "$1" FAIL "$2" "${@:3}"; }
decision_url="https://github.com/gnovoab/ai-task-board/issues/146#issuecomment-7842289434"
record_body() {
  printf 'OWNER-SIZE-EXCEPTION-AUTHORIZED\npr=%s\nhead-sha=%s\nmeasured-non-test-lines=%s\ndefault-ceiling=400\nauthorized-max-lines=%s\njustification=atomic schema and lock ordering change\ndecision-reference=%s\nEND-OWNER-SIZE-EXCEPTION-AUTHORIZED\n' "$3" "$2" "$4" "$5" "$decision_url" > "$1"
}
comments_json() {
  python3 - "$@" <<'PY'
import json, sys
out, items = sys.argv[1], []
for i, spec in enumerate(sys.argv[2:]):
    kind, login, body = spec.split("|", 2)
    items.append({"id": 42 + i, "author": {"login": login, "type": kind}, "body": open(body, encoding="utf-8").read()})
open(out, "w", encoding="utf-8").write(json.dumps(items))
PY
}
small_head="$(git -C "$repo" rev-parse small)"
out="$(measure_cmd --base "$base" --head "$small_head" --pr 80 --author dev)" || fail "measure small: $out"
[[ "$out" == *'"over_ceiling": false'* && "$out" == *'"non_test_changed_lines": 1'* && "$out" == *'"ceiling": 400'* ]] || fail "small report: $out"
pass "measurement reports within-ceiling PR fields and exits 0"
out="$(measure_cmd --base "$base" --head "$testonly_head" --pr 80 --author dev)" || fail "measure testonly: $out"
[[ "$out" == *'"non_test_changed_lines": 1'* && "$out" == *'"test_changed_lines": 501'* ]] || fail "testonly report: $out"
pass "measurement preserves test exclusion and reports test lines"
out="$(measure_cmd --base "$base" --head "$over_head" --pr 80 --author dev)" || fail "over measurement must exit 0: $out"
[[ "$out" == *'"over_ceiling": true'* && "$out" == *'"non_test_changed_lines": 401'* ]] || fail "over report: $out"
pass "over-ceiling mechanical report succeeds with over_ceiling=true"
out="$(measure_cmd --base "$base" --head "$binary_head" --pr 80 --author dev)" || fail "binary measurement: $out"
[[ "$out" == *'"binary_non_test_files": 1'* && "$out" == *'"non_test_changed_lines": 401'* ]] || fail "binary report: $out"
pass "binary non-test sentinel semantics preserved"
out="$(measure_cmd --base "$base" --head "$prod_head" --pr 80 --author dev)" || fail "prodfalse measurement: $out"
[[ "$out" == *'"non_test_changed_lines": 401'* ]] || fail "production .test. path report: $out"
pass "production .test. path still counted as non-test"
rename_head="$(git -C "$repo" rev-parse rename_out)"
out="$(measure_cmd --base "$base" --head "$rename_head" --pr 80 --author dev)" || fail "rename measurement: $out"
[[ "$out" == *'"non_test_changed_lines": 0'* && "$out" == *'"over_ceiling": false'* ]] || fail "rename report: $out"
pass "rename accounting preserved"
expect_measure_fail "measurement rejects short base SHA" INVALID_BASE_SHA --base "${base:0:39}" --head "$over_head" --pr 80 --author dev
expect_measure_fail "measurement rejects invalid head SHA" INVALID_HEAD_SHA --base "$base" --head "abc" --pr 80 --author dev
expect_measure_fail "measurement rejects invalid PR number" INVALID_PR_NUMBER --base "$base" --head "$over_head" --pr 0 --author dev
expect_measure_fail "measurement fails closed when diff is unavailable" DIFF_FAILED --base "$base" --head "0000000000000000000000000000000000000000" --pr 80 --author dev
fakebin="$tmp/fakebin"; mkdir -p "$fakebin"
printf '#!/usr/bin/env bash\nprintf "1\\tnot-a-number\\tprod.txt\\n"\n' > "$fakebin/git"; chmod +x "$fakebin/git"
err="$(cd "$repo" && PATH="$fakebin:$PATH" bash "$CI/measure-pr-size.sh" --base "$base" --head "$over_head" --pr 80 --author dev 2>&1 >/dev/null || true)"
[[ "$err" == *"ERROR[MALFORMED_NUMSTAT]"* ]] || fail "malformed numstat: $err"
pass "malformed numstat fails closed"
printf '#!/usr/bin/env bash\nexit 2\n' > "$fakebin/git"
err="$(cd "$repo" && PATH="$fakebin:$PATH" bash "$CI/measure-pr-size.sh" --base "$base" --head "$over_head" --pr 80 --author dev 2>&1 >/dev/null || true)"
[[ "$err" == *"ERROR[DIFF_FAILED]"* ]] || fail "git tooling failure: $err"
pass "git tooling failure fails closed"
printf '#!/usr/bin/env bash\nprintf "\\377\\376\\n"\n' > "$fakebin/git"
err="$(cd "$repo" && PATH="$fakebin:$PATH" bash "$CI/measure-pr-size.sh" --base "$base" --head "$over_head" --pr 80 --author dev 2>&1 >/dev/null || true)"
[[ "$err" == *"ERROR[DIFF_FAILED]"* ]] || fail "non-UTF8 git output: $err"
pass "non-UTF8 git output fails closed as DIFF_FAILED"
err="$(python3 -B -c 'import importlib.util,sys; s=importlib.util.spec_from_file_location("p",sys.argv[1]); m=importlib.util.module_from_spec(s); s.loader.exec_module(m); m.measure=lambda *a: (_ for _ in ()).throw(RuntimeError("boom")); raise SystemExit(m.cli_measure(["--base","x","--head","y","--pr","1","--author","a"]))' "$CI/pr_size.py" 2>&1 >/dev/null || true)"
[[ "$err" == *"ERROR[INTERNAL_ERROR]"* ]] || fail "unexpected cli_measure exception: $err"; pass "unexpected cli_measure exception maps to ERROR[INTERNAL_ERROR]"
out="$(python3 -B -c 'import importlib.util,sys; s=importlib.util.spec_from_file_location("p",sys.argv[1]); m=importlib.util.module_from_spec(s); s.loader.exec_module(m); m.measure=lambda *a: (_ for _ in ()).throw(RuntimeError("boom")); raise SystemExit(m.cli_validate(["--base","x","--head","y","--pr","1","--author","a"]))' "$CI/pr_size.py" 2>/dev/null || true)"
python3 -c 'import json,sys; d=json.loads(sys.argv[1]); raise SystemExit(0 if d.get("policy_result")=="FAIL" and d.get("reason_code")=="MEASUREMENT_FAILED" and d.get("measurement_reason_code")=="INTERNAL_ERROR" else 1)' "$out" || fail "unexpected cli_validate measure exception: $out"; pass "unexpected cli_validate measurement exception maps to MEASUREMENT_FAILED JSON"
expect_policy_pass "policy passes within ceiling without comments evidence" WITHIN_CEILING --base "$base" --head "$small_head" --pr 80 --author dev
expect_policy_fail "over-ceiling without comments evidence fails" COMMENTS_EVIDENCE_MISSING --base "$base" --head "$over_head" --pr 80 --author dev --comments "$tmp/missing-comments.json"
printf '[]' > "$tmp/empty-comments.json"
expect_policy_fail "over-ceiling with no owner record fails" OWNER_EXCEPTION_REQUIRED --base "$base" --head "$over_head" --pr 80 --author dev --comments "$tmp/empty-comments.json"
record_body "$tmp/body-valid.txt" "$over_head" 80 401 420
comments_json "$tmp/comments.json" "User|gnovoab|$tmp/body-valid.txt"
expect_policy_pass "valid owner-authored record authorises current head" OWNER_EXCEPTION_AUTHORIZED --base "$base" --head "$over_head" --pr 80 --author dev --comments "$tmp/comments.json"
expect_policy_pass "solo owner-authored PR uses governed owner exception" OWNER_EXCEPTION_AUTHORIZED --base "$base" --head "$over_head" --pr 80 --author gnovoab --comments "$tmp/comments.json"
for spec in "SIZE_EXCEPTION_OWNER=gnovoab" "GITHUB_REPOSITORY_OWNER=gnovoab"; do
  out="$(cd "$repo" && env -u SIZE_EXCEPTION_OWNER -u GITHUB_REPOSITORY_OWNER "$spec" bash "$CI/validate-pr-size-policy.sh" --base "$base" --head "$over_head" --pr 80 --author dev --comments "$tmp/comments.json" 2>/dev/null)" || fail "owner env fallback $spec failed: $out"
  python3 -c 'import json,sys; d=json.loads(sys.argv[1]); raise SystemExit(0 if d.get("policy_result")=="PASS" and d.get("reason_code")=="OWNER_EXCEPTION_AUTHORIZED" else 1)' "$out" || fail "owner env fallback $spec exact JSON mismatch: $out"
  pass "owner env fallback $spec passes"
done
python3 -c 'import json,sys; b=open(sys.argv[3],encoding="utf-8").read(); open(sys.argv[1],"w",encoding="utf-8").write(json.dumps({"comments":[{"id":99,"user":{"login":sys.argv[2],"type":"User"},"body":b}]}))' "$tmp/comments-rest.json" gnovoab "$tmp/body-valid.txt"
expect_policy_pass "wrapped REST comments JSON with user author passes" OWNER_EXCEPTION_AUTHORIZED --base "$base" --head "$over_head" --pr 80 --author dev --comments "$tmp/comments-rest.json"
rc=0; policy_cmd --base >/dev/null 2>&1 || rc=$?
[[ "$rc" -eq 2 ]] || fail "policy CLI misuse expected exit 2, got $rc"; pass "policy CLI misuse exits 2"
record_body "$tmp/body-stale.txt" "$prod_head" 80 401 420
comments_json "$tmp/comments-stale.json" "User|gnovoab|$tmp/body-stale.txt"
expect_policy_fail "record for different head SHA fails as stale" STALE_EXCEPTION_HEAD_SHA --base "$base" --head "$over_head" --pr 80 --author dev --comments "$tmp/comments-stale.json"
comments_json "$tmp/comments-fresh.json" "User|gnovoab|$tmp/body-stale.txt" "User|gnovoab|$tmp/body-valid.txt"
expect_policy_pass "fresh current-head record required after head change and passes" OWNER_EXCEPTION_AUTHORIZED --base "$base" --head "$over_head" --pr 80 --author dev --comments "$tmp/comments-fresh.json"
printf 'SIZE-EXCEPTION-APPROVED head-sha=%s\n' "$over_head" > "$tmp/body-legacy.txt"
comments_json "$tmp/comments-legacy.json" "User|gnovoab|$tmp/body-legacy.txt"
expect_policy_fail "legacy marker cannot bypass strict policy" LEGACY_EXCEPTION_MARKER_NOT_ACCEPTED --base "$base" --head "$over_head" --pr 80 --author dev --comments "$tmp/comments-legacy.json"
expect_policy_fail "policy fails closed on measurement error" MEASUREMENT_FAILED --base "$base" --head "short" --pr 80 --author dev --comments "$tmp/comments.json"
expect_record_fail() { local name="$1" code="$2" body="$3"; comments_json "$tmp/comments-bad.json" "User|gnovoab|$body"; expect_policy_fail "$name" "$code" --base "$base" --head "$over_head" --pr 80 --author dev --comments "$tmp/comments-bad.json"; }
mutate_record() { sed "$1" "$tmp/body-valid.txt" > "$tmp/body-bad.txt"; }
mutate_record '/^decision-reference=/d'; expect_record_fail "missing record field fails" EXCEPTION_RECORD_MALFORMED "$tmp/body-bad.txt"
mutate_record '/^pr=80$/p'; expect_record_fail "duplicate record field fails" EXCEPTION_RECORD_MALFORMED "$tmp/body-bad.txt"
mutate_record 's/^OWNER-SIZE-EXCEPTION-AUTHORIZED$/OWNER-SIZE-EXCEPTION-AUTHORIZED typo/'; expect_record_fail "malformed record marker fails" EXCEPTION_RECORD_MALFORMED "$tmp/body-bad.txt"
mutate_record 's/^pr=80$/pr 80/'; expect_record_fail "malformed record field format fails" EXCEPTION_RECORD_MALFORMED "$tmp/body-bad.txt"
record_body "$tmp/body-bad.txt" "$over_head" 80 -1 420; expect_record_fail "negative line count fails" EXCEPTION_INVALID_INTEGER "$tmp/body-bad.txt"
record_body "$tmp/body-bad.txt" "$over_head" abc 401 420; expect_record_fail "non-integer PR fails" EXCEPTION_INVALID_INTEGER "$tmp/body-bad.txt"
record_body "$tmp/body-bad.txt" not-a-full-sha 80 401 420; expect_record_fail "malformed record head SHA fails" EXCEPTION_INVALID_HEAD_SHA "$tmp/body-bad.txt"
mutate_record 's/^justification=.*/justification=/'; expect_record_fail "empty justification fails" EXCEPTION_JUSTIFICATION_INVALID "$tmp/body-bad.txt"
mutate_record 's#^decision-reference=.*#decision-reference=not-a-url#'; expect_record_fail "malformed decision reference fails" EXCEPTION_DECISION_REFERENCE_INVALID "$tmp/body-bad.txt"
mutate_record 's/^default-ceiling=400$/default-ceiling=500/'; expect_record_fail "wrong default ceiling fails" EXCEPTION_DEFAULT_CEILING_MISMATCH "$tmp/body-bad.txt"
record_body "$tmp/body-bad.txt" "$over_head" 81 401 420; expect_record_fail "wrong PR number fails" EXCEPTION_PR_MISMATCH "$tmp/body-bad.txt"
record_body "$tmp/body-bad.txt" "$over_head" 80 400 420; expect_record_fail "mismatched measured lines fails" EXCEPTION_MEASURED_LINES_MISMATCH "$tmp/body-bad.txt"
record_body "$tmp/body-bad.txt" "$over_head" 80 401 400; expect_record_fail "measured above authorised maximum fails" EXCEPTION_AUTHORIZED_MAX_EXCEEDED "$tmp/body-bad.txt"
comments_json "$tmp/comments-bad.json" "User|mallory|$tmp/body-valid.txt"
expect_policy_fail "untrusted record author fails" UNTRUSTED_EXCEPTION_AUTHOR --base "$base" --head "$over_head" --pr 80 --author dev --comments "$tmp/comments-bad.json"
comments_json "$tmp/comments-bad.json" "Bot|gnovoab|$tmp/body-valid.txt"
expect_policy_fail "bot record author fails" UNTRUSTED_EXCEPTION_AUTHOR --base "$base" --head "$over_head" --pr 80 --author dev --comments "$tmp/comments-bad.json"
comments_json "$tmp/comments-bad.json" "User|gnovoab|$tmp/body-valid.txt" "User|gnovoab|$tmp/body-valid.txt"
expect_policy_fail "duplicate current-head records fail closed" EXCEPTION_RECORD_DUPLICATE_OR_CONFLICTING --base "$base" --head "$over_head" --pr 80 --author dev --comments "$tmp/comments-bad.json"
record_body "$tmp/body-valid-conflict.txt" "$over_head" 80 401 430
comments_json "$tmp/comments-bad.json" "User|gnovoab|$tmp/body-valid.txt" "User|gnovoab|$tmp/body-valid-conflict.txt"
expect_policy_fail "conflicting current-head records fail closed" EXCEPTION_RECORD_DUPLICATE_OR_CONFLICTING --base "$base" --head "$over_head" --pr 80 --author dev --comments "$tmp/comments-bad.json"
printf '{bad json' > "$tmp/bad-comments.json"
expect_policy_fail "malformed comments JSON fails closed" COMMENTS_JSON_INVALID --base "$base" --head "$over_head" --pr 80 --author dev --comments "$tmp/bad-comments.json"
printf '{"comments":"wrong-shape"}' > "$tmp/shape-comments.json"
expect_policy_fail "malformed comments JSON shape fails closed" COMMENTS_JSON_INVALID --base "$base" --head "$over_head" --pr 80 --author dev --comments "$tmp/shape-comments.json"
bash "$CI/quality-gate.test.sh"
echo "All CI guard self-tests passed."
