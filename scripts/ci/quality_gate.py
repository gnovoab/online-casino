#!/usr/bin/env python3
"""Aggregate CI quality gate (ai-task-board#458 trial).

  quality_gate.py junit DIR [GLOB]   fail on zero, failed, errored or skipped JUnit tests
  quality_gate.py gate               evaluate needed jobs, tracked scenarios and weakening changes

Runs from the PR checkout, so a PR can change it: it is evidence, not a tamper-proof control, until
the required check is protected outside this repository's PR content.
"""
import json, os, re, subprocess, sys, xml.etree.ElementTree as ET
from pathlib import Path
from pr_size import is_test_path

# Every job here must be in the gate's `needs` and must end in success; skipped and cancelled fail.
REQUIRED_JOBS = ("backend", "frontend", "preview-harness", "slot-engine", "security", "frontend-image")
# Jobs whose executed tests are counted from JUnit XML.
SUITES = ("backend", "frontend", "slot-engine")
# Jobs of this workflow deliberately left out; the self-test fails on a job in neither list.
EXCLUDED_JOBS = ("quality-gate", "pr-evidence", "pr-evidence-legacy", "pr-size-policy")
RISKS = ("high", "medium", "low")
METHODS = ("unit", "integration", "component", "e2e")
DISABLED = re.compile(r"@Disabled|@Ignore\b|\b(?:it|test|describe)\.(?:skip|skipIf|runIf|todo|only|fails)\b|\bx(?:it|describe)\(")
DECLARED = re.compile(r"@(?:Test|ParameterizedTest|RepeatedTest|Property)\b|^\s*(?:it|test)(?:\.each\b.*)?\(")
THRESHOLD = re.compile(r"minimum|[Tt]hreshold|exclude|ignoreFailures|--max-warnings|\b(?:lines|branches|functions|statements)\s*:")
CONFIG = re.compile(r"(?:\.gradle\.kts|vite\.config\.ts|eslint\.config\.js|package\.json|\.trivyignore|\.gitleaks\.toml)$|/config/")

def junit(directory, pattern="*.xml"):
    """Returns (counts, {(classname, name): passed}, problem or None)."""
    counts, cases = dict.fromkeys(("tests", "failures", "errors", "skipped"), 0), {}
    files = sorted(Path(directory).glob(pattern))
    if not files:
        return counts, cases, f"no JUnit XML files found in {directory}"
    for path in files:
        try:
            root = ET.parse(path).getroot()
        except (ET.ParseError, OSError) as exc:
            return counts, cases, f"cannot parse JUnit XML {path}: {exc}"
        for suite in root.iter("testsuite"):
            for key in counts:
                counts[key] += int(suite.get(key, "0"))
        for case in root.iter("testcase"):
            key = (case.get("classname", ""), case.get("name", ""))
            passed = not any(case.find(tag) is not None for tag in ("failure", "error", "skipped"))
            cases[key] = cases.get(key, True) and passed
    if counts["tests"] - counts["skipped"] <= 0:
        return counts, cases, f"JUnit evidence is vacuous: tests={counts['tests']} skipped={counts['skipped']}"
    if counts["failures"] or counts["errors"]:
        return counts, cases, f"JUnit evidence contains failing tests: failures={counts['failures']} errors={counts['errors']}"
    if counts["skipped"]:
        return counts, cases, f"JUnit evidence contains skipped tests: skipped={counts['skipped']}"
    return counts, cases, None

def parse_scenarios(text):
    """Tab-separated id, risk, method, test (`planned` or `<suite>:<classname>#<test name>`)."""
    rows, errors, seen = [], [], set()
    for number, line in enumerate(text.splitlines(), 1):
        if not line.strip() or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) != 4:
            errors.append(f"scenario line {number}: expected 4 tab-separated columns")
            continue
        sid, risk, method, ref = parts
        match = re.fullmatch(r"([a-z-]+):([^#]+)#(.+)", ref)
        if sid in seen or risk not in RISKS or method not in METHODS or not (ref == "planned" or (match and match[1] in SUITES)):
            errors.append(f"scenario line {number} ({sid}): duplicate ID or invalid risk, method or test reference")
        seen.add(sid)
        rows.append((sid, risk, method, None if ref == "planned" or not match else match.groups()))
    if not rows:
        errors.append("scenario list is empty")
    return rows, errors

def check_scenarios(rows, results, not_run):
    """Returns ([(id, risk, test reference)] verified, {reason: [(id, risk)]}, errors)."""
    verified, unverified, errors = [], {}, []
    for sid, risk, _, ref in rows:
        if ref is None:
            unverified.setdefault("planned", []).append((sid, risk))
            continue
        suite, classname, name = ref
        if suite in not_run:
            unverified.setdefault(f"{suite} tests not run", []).append((sid, risk))
            continue
        hits = [ok for (cls, test), ok in results.get(suite, {}).items() if cls == classname and test == name]
        if hits and all(hits):
            verified.append((sid, risk, f"{suite}:{classname}#{name}"))
        else:
            errors.append(f"scenario {sid}: {'matched test did not pass' if hits else 'no matching test result'} ({suite}: {classname}#{name})")
            unverified.setdefault("missing or not passed", []).append((sid, risk))
    return verified, unverified, errors

def git(*args):
    return subprocess.check_output(["git", "-c", "core.quotePath=false", *args], text=True, errors="replace", stderr=subprocess.DEVNULL)

def reference(ref):
    return f"{ref[0]}:{ref[1]}#{ref[2]}" if ref else "planned"

def weakening(base, scenarios_path):
    """Heuristic, report-only findings for the diff base...HEAD."""
    # An empty base would make git compare HEAD with itself and report nothing.
    if not re.fullmatch(r"(?!0{40})[0-9a-f]{40}", base):
        return [f"NOT CHECKED: no usable base commit (`{base or 'empty'}`)"]
    try:
        status = [line.split("\t", 1) for line in git("diff", "--no-renames", "--name-status", f"{base}...HEAD").splitlines()]
        patch = git("diff", "--no-renames", "--unified=0", f"{base}...HEAD")
    except (subprocess.CalledProcessError, OSError):
        return [f"NOT CHECKED: cannot diff against base `{base}`"]
    found = [f"deleted test file: `{path}`" for kind, path in status if kind == "D" and is_test_path(path)]
    edits = [path for _, path in status if path.startswith((".github/", "scripts/ci/"))]
    if edits:
        found.append("CI definition or script edited: " + ", ".join(f"`{path}`" for path in edits))
    path, declared = "", {}
    for line in patch.splitlines():
        if line.startswith("diff --git "):
            path = line.rsplit(" b/", 1)[-1]
            continue
        if line[:1] not in "+-" or line.startswith(("+++ ", "--- ")):
            continue
        sign, body = line[0], line[1:]
        if is_test_path(path):
            declared[path] = declared.get(path, 0) + (1 if sign == "+" else -1) * bool(DECLARED.search(body))
            if sign == "+" and path.endswith((".java", ".ts", ".tsx")) and DISABLED.search(body):
                found.append(f"disabled or focused test added in `{path}`: `{body.strip()[:100]}`")
        elif CONFIG.search(path) and THRESHOLD.search(body):
            found.append(f"threshold or exclusion line in `{path}`: `{sign} {body.strip()[:100]}`")
    deleted = {p for kind, p in status if kind == "D"}
    found += [f"fewer test declarations in `{p}` ({n})" for p, n in declared.items() if n < 0 and p not in deleted]
    try:
        before = parse_scenarios(git("show", f"{base}:{scenarios_path}"))[0]
    except subprocess.CalledProcessError:
        return found  # the list does not exist on the base
    now = {row[0]: row for row in parse_scenarios(Path(scenarios_path).read_text())[0]}
    for sid, risk, method, ref in before:
        if sid not in now:
            found.append(f"scenario removed: {sid}")
            continue
        _, new_risk, new_method, new_ref = now[sid]
        if ref != new_ref:
            found.append(f"scenario remapped: {sid} `{reference(ref)}` -> `{reference(new_ref)}`")
        if method != new_method:
            found.append(f"scenario method changed: {sid} {method} -> {new_method}")
        if risk != new_risk:
            found.append(f"scenario risk changed: {sid} {risk} -> {new_risk}")
    return found

def gate():
    env = os.environ
    needs = json.loads(env["NEEDS_JSON"])
    scenarios_path = env.get("SCENARIOS", "casino/quality/scenarios.tsv")
    slot_required = env.get("SLOT_REQUIRED") != "false"  # anything but an explicit false is required
    errors = []
    for job in REQUIRED_JOBS:
        result = needs.get(job, {}).get("result", "absent from needs")
        if result != "success":
            errors.append(f"job {job}: {result}")
    results, table, not_run = {}, [], set() if slot_required else {"slot-engine"}
    for suite in SUITES:
        if suite in not_run:
            table.append(f"| {suite} | NOT RUN (no slot-engine paths changed) |")
            continue
        directory = Path(env["RESULTS_DIR"]) / suite
        gradle = directory / "test-results" / "test"  # layout of the Gradle report artifacts
        counts, results[suite], problem = junit(gradle if gradle.is_dir() else directory)
        if problem:
            errors.append(f"suite {suite}: {problem}")
        table.append(f"| {suite} | {counts['tests'] - counts['skipped']} in results, {counts['failures'] + counts['errors']} failed, {counts['skipped']} skipped |")
    rows, problems = parse_scenarios(Path(scenarios_path).read_text())
    verified, unverified, missing = check_scenarios(rows, results, not_run)
    errors += problems + missing
    out = [f"## Quality gate: {'FAIL' if errors else 'PASS'}"] + [f"- {error}" for error in errors]
    table.append("\nGradle may restore test results from its build cache (`FROM-CACHE`): counted, but not re-run in this job.")
    out += ["", "| Suite | Tests |", "| --- | --- |", *table, "", f"### Scenarios: {len(verified)} of {len(rows)} verified"]
    out.append("Verified means a named automated test passed; it does not show the test proves the whole scenario.")
    out += [f"- {sid} ({risk}): `{ref}`" for sid, risk, ref in verified]
    for reason, items in unverified.items():
        out.append(f"\n**Not verified ({reason}): {len(items)}**")
        out += [f"- {risk}: {', '.join(i for i, r in items if r == risk)}" for risk in RISKS if any(r == risk for _, r in items)]
    out += ["", "### Not covered by this gate",
            "- preview-harness, frontend-image, security: job result only, no test count",
            f"- {', '.join(job for job in EXCLUDED_JOBS if job != 'quality-gate')}: not required or read by this gate",
            "- football-ci and casino-preview-lifecycle workflows: not aggregated here"]
    findings = weakening(env.get("BASE_SHA", ""), scenarios_path)
    out += ["", "### Weakening changes (heuristic, for the reviewer; does not fail the gate)"]
    out += [f"- {item}" for item in findings] or ["- none detected"]
    out.append("\nCannot detect: weakened or removed assertions, early returns or assumptions, mocks that replace real "
               "behaviour, test filters or setup outside the listed config files, or branch protection changes.")
    out += ["", "A PR can edit this workflow and script. Until they are protected outside the PR, review such edits by hand."]
    report = "\n".join(out) + "\n"
    print(report)
    if env.get("GITHUB_STEP_SUMMARY"):
        with open(env["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as handle:
            handle.write(report)
    return 1 if errors else 0

def main(argv):
    if argv[:1] == ["gate"] and len(argv) == 1:
        return gate()
    if argv[:1] == ["junit"] and len(argv) in (2, 3):
        counts, _, problem = junit(*argv[1:])
        if problem:
            print(f"ERROR: {problem}", file=sys.stderr)
            return 1
        print(f"JUnit evidence PASS: tests={counts['tests']} skipped=0 failures=0 errors=0")
        return 0
    print("usage: quality_gate.py gate | junit DIR [GLOB]", file=sys.stderr)
    return 2

if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
