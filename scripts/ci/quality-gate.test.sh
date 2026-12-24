#!/usr/bin/env bash
# Positive and negative checks of the aggregate quality gate (scripts/ci/quality_gate.py).
set -euo pipefail
CI="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
jobs=(backend frontend preview-harness slot-engine security frontend-image)
needs() { # needs [job result]...; "absent" removes the job
  python3 -c 'import json,sys; j=dict.fromkeys(sys.argv[1].split(),"success"); j.update(zip(sys.argv[2::2],sys.argv[3::2])); print(json.dumps({k:{"result":v} for k,v in j.items() if v!="absent"}))' "${jobs[*]}" "$@"
}
suite() { # suite NAME TESTS SKIPPED [case body]
  mkdir -p "$tmp/results/$1"
  printf '<testsuites><testsuite tests="%s" failures="0" errors="0" skipped="%s"><testcase classname="C" name="t">%s</testcase></testsuite></testsuites>\n' "$2" "$3" "${4:-}" >"$tmp/results/$1/r.xml"
}
reset() { rm -rf "$tmp/results"; for s in backend frontend slot-engine; do suite "$s" 1 0; done; printf 'S-1\thigh\tintegration\tbackend:C#t\nS-2\tlow\tunit\tplanned\n' >"$tmp/scenarios.tsv"; }
run() { # run PASS|FAIL "name" "expected text" [NEEDS_JSON] [SLOT_REQUIRED]
  local out rc=0
  out="$(cd "$tmp" && NEEDS_JSON="${4:-$(needs)}" SLOT_REQUIRED="${5:-true}" SCENARIOS="$tmp/scenarios.tsv" RESULTS_DIR="$tmp/results" BASE_SHA="" GITHUB_STEP_SUMMARY="" python3 -B "$CI/quality_gate.py" gate 2>&1)" || rc=$?
  [[ "$out" == *"Quality gate: $1"* && "$out" == *"$3"* ]] || fail "$2: $out"
  [[ "$1" == PASS && $rc -eq 0 || "$1" == FAIL && $rc -eq 1 ]] || fail "$2: exit $rc"
  echo "PASS: $2"
}
reset; run PASS "all jobs and suites green; planned is not passed" "1 of 2 verified"
for result in failure cancelled skipped absent; do
  run FAIL "job $result fails the gate" "job slot-engine: " "$(needs slot-engine "$result")"
done
suite backend 0 0; run FAIL "zero tests fail the gate" "vacuous"
reset; suite frontend 1 1; run FAIL "all-skipped suite fails the gate" "vacuous"
reset; rm -rf "$tmp/results/slot-engine"
run FAIL "required slot suite without results fails" "suite slot-engine: no JUnit XML" "" true
run FAIL "unknown slot scope is treated as required" "suite slot-engine" "" unknown
run PASS "unrequired slot suite is reported as not run" "NOT RUN" "" false
printf 'S-3\thigh\te2e\tslot-engine:C#t\n' >>"$tmp/scenarios.tsv"
run PASS "scenario of a suite not run is not verified" "slot-engine tests not run" "" false
reset; printf 'S-4\thigh\tunit\tbackend:C#gone\n' >>"$tmp/scenarios.tsv"; run FAIL "missing scenario test fails the gate" "S-4: no matching test result"
reset; suite backend 1 0 '<failure/>'; run FAIL "failed scenario test fails the gate" "S-1: matched test did not pass"
reset; : >"$tmp/scenarios.tsv"; run FAIL "empty scenario list fails the gate" "scenario list is empty"
# Weakening report on a real diff.
repo="$tmp/repo"; git init -q "$repo"; cd "$repo"
git config user.email ci@example.invalid; git config user.name ci
mkdir -p a/src/test/java .github/workflows
printf '@Test\nvoid a() {}\n' >a/src/test/java/GoneTest.java
printf '@Test\nvoid b() {}\n' >a/src/test/java/KeptTest.java
printf 'minimum = "0.85"\n' >a/build.gradle.kts
printf 'S-1\thigh\tunit\tbackend:C#t\nS-2\thigh\tunit\tbackend:C#t\n' >s.tsv
git add .; git commit -qm base; base="$(git rev-parse HEAD)"
rm a/src/test/java/GoneTest.java
printf '@Disabled\nvoid b() {}\n' >a/src/test/java/KeptTest.java
printf 'minimum = "0.10"\n' >a/build.gradle.kts
printf 'on: push\n' >.github/workflows/x.yml
printf 'S-1\thigh\tunit\tplanned\nS-2\tlow\te2e\tbackend:C#other\n' >s.tsv
git add .; git commit -qm weaken
weak() { PYTHONPATH="$CI" python3 -B -c 'import sys,quality_gate as q; print("\n".join(q.weakening(sys.argv[1],"s.tsv")))' "$1"; }
out="$(weak "$base")"
for want in 'deleted test file' 'disabled or focused' 'fewer test declarations' '+ minimum = "0.10"' 'CI definition or script edited' 'scenario remapped: S-1 `backend:C#t` -> `planned`' \
  'scenario remapped: S-2 `backend:C#t` -> `backend:C#other`' 'scenario method changed: S-2 unit -> e2e' 'scenario risk changed: S-2 high -> low'; do
  [[ "$out" == *"$want"* ]] || fail "weakening report misses '$want': $out"
done
echo "PASS: weakening changes are listed"
for bad in "" 0000000000000000000000000000000000000000; do
  [[ "$(weak "$bad")" == "NOT CHECKED"* ]] || fail "base '$bad' must be NOT CHECKED"
done
echo "PASS: empty or zero base is NOT CHECKED"
PYTHONPATH="$CI" python3 -B - "$CI/../../.github/workflows/casino-ci.yml" <<'PY' || fail "workflow jobs differ from the gate's lists"
import re, sys, quality_gate as q
jobs = open(sys.argv[1]).read().split("\njobs:\n", 1)[1]
declared = set(re.findall(r"^  ([A-Za-z0-9_-]+):\s*$", jobs, re.M))
needs = re.search(r"^  quality-gate:\n(?:    .*\n)*?    needs: \[(.*)\]$", jobs, re.M)[1]
assert declared == set(q.REQUIRED_JOBS) | set(q.EXCLUDED_JOBS), declared ^ (set(q.REQUIRED_JOBS) | set(q.EXCLUDED_JOBS))
assert not set(q.REQUIRED_JOBS) & set(q.EXCLUDED_JOBS)
assert {item.strip() for item in needs.split(",")} == set(q.REQUIRED_JOBS), needs
PY
echo "PASS: every workflow job is required or explicitly excluded"
