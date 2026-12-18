#!/usr/bin/env bash
# Verifies post-check evidence from a Gradle build:
# - JUnit XML exists, has tests > 0, and has no failures, errors, or skipped tests.
# - JaCoCo XML exists and measures lines for every requested production package scope.
set -euo pipefail
build_dir="" test_results_dir="" jacoco_report="" prefixes=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --build-dir) build_dir="$2"; shift 2 ;;
    --test-results-dir) test_results_dir="$2"; shift 2 ;;
    --jacoco-report) jacoco_report="$2"; shift 2 ;;
    --package-prefix) prefixes+=("$2"); shift 2 ;;
    *) echo "Unknown argument: $1" >&2; exit 2 ;;
  esac
done
if [[ -z "$build_dir" || ${#prefixes[@]} -eq 0 ]]; then
  echo "ERROR: --build-dir and at least one --package-prefix are required" >&2
  exit 2
fi
exec python3 - "${test_results_dir:-$build_dir/test-results/test}" "${jacoco_report:-$build_dir/reports/jacoco/test/jacocoTestReport.xml}" "${prefixes[@]}" <<'PY'
import glob, sys, xml.etree.ElementTree as ET
from pathlib import Path
tr, jacoco, *prefixes = sys.argv[1:]
def fail(message):
    print(f"ERROR: {message}", file=sys.stderr)
    raise SystemExit(1)
files = sorted(glob.glob(str(Path(tr) / "TEST-*.xml")))
if not files:
    fail(f"no JUnit XML files found in {tr}")
counts = dict.fromkeys(("tests", "failures", "errors", "skipped"), 0)
for path in files:
    try:
        root = ET.parse(path).getroot()
    except Exception as exc:
        fail(f"cannot parse JUnit XML {path}: {exc}")
    for key in counts:
        counts[key] += int(root.attrib.get(key, "0"))
if counts["tests"] <= 0:
    fail(f"JUnit evidence is vacuous: tests={counts['tests']}")
if counts["failures"] or counts["errors"]:
    fail(f"JUnit evidence contains failing tests: failures={counts['failures']} errors={counts['errors']}")
if counts["skipped"]:
    fail(f"JUnit evidence contains skipped tests: skipped={counts['skipped']}")
print(f"JUnit evidence PASS: files={len(files)} tests={counts['tests']} skipped=0 failures=0 errors=0")
if not Path(jacoco).is_file():
    fail(f"JaCoCo XML report missing: {jacoco}")
try:
    root = ET.parse(jacoco).getroot()
except Exception as exc:
    fail(f"cannot parse JaCoCo XML {jacoco}: {exc}")
lines = {}
for pkg in root.findall(".//package"):
    name = pkg.attrib.get("name", "").replace("/", ".")
    total = sum(int(c.attrib.get("missed", "0")) + int(c.attrib.get("covered", "0")) for c in pkg.findall("counter") if c.attrib.get("type") == "LINE")
    lines[name] = lines.get(name, 0) + total
if not lines:
    fail("JaCoCo report contains no packages")
for prefix in prefixes:
    matched = [name for name in lines if name == prefix or name.startswith(prefix + ".")]
    if not matched or sum(lines[name] for name in matched) <= 0:
        fail(f"JaCoCo report measures no lines for required package scope {prefix}")
print(f"JaCoCo evidence PASS: packages={len(lines)} scopes={','.join(prefixes)}")
PY
