#!/usr/bin/env bash
# Enforces the canonical non-test PR size ceiling (~400 changed lines) using
# git diff --numstat base...HEAD. An over-ceiling PR needs a head-SHA-bound
# approval comment from a non-author code owner:
#   SIZE-EXCEPTION-APPROVED head-sha=<40-char-full-sha>
# Markers are read only from authenticated PR comments (never the PR body).
set -euo pipefail
exec python3 - "$@" <<'PY'
import json, os, re, subprocess, sys
from pathlib import Path
args = dict(zip(sys.argv[1::2], sys.argv[2::2]))
base = args.get("--base", os.environ.get("PR_BASE_SHA", ""))
head = args.get("--head", os.environ.get("PR_HEAD_SHA", "")) or subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
author = args.get("--author", os.environ.get("PR_AUTHOR", ""))
ceiling = int(args.get("--ceiling", os.environ.get("PR_SIZE_CEILING", "400")))
comments_file = args.get("--comments", os.environ.get("PR_COMMENTS_FILE", ""))
approvers = {a.lower() for a in re.split(r"[,\s]+", args.get("--approvers", os.environ.get("SIZE_EXCEPTION_APPROVERS", os.environ.get("GITHUB_REPOSITORY_OWNER", "gnovoab")))) if a}
def fail(message):
    print(f"ERROR: {message}", file=sys.stderr)
    raise SystemExit(1)
if not base:
    fail("PR_BASE_SHA/--base is required")
if not re.fullmatch(r"[0-9a-f]{40}", head):
    fail(f"head SHA must be a full 40-char sha: {head!r}")
try:
    numstat = subprocess.check_output(["git", "diff", "--numstat", f"{base}...HEAD"], text=True)
except subprocess.CalledProcessError:
    fail(f"cannot compute diff from {base}")
def is_test(path):
    return "/src/test/" in path or path.startswith("src/test/") or ".test." in path or ".spec." in path or path.startswith("e2e/") or "/e2e/" in path
total = 0
for line in numstat.splitlines():
    added, deleted, path = line.split("\t", 2)
    if not is_test(path) and added != "-" and deleted != "-":
        total += int(added) + int(deleted)
print(f"Non-test PR diff: {total} changed lines (ceiling {ceiling})")
if total <= ceiling:
    print("PR size gate PASS")
    raise SystemExit(0)
if not author:
    fail("PR_AUTHOR is required to enforce non-author approval")
if not comments_file or not Path(comments_file).is_file():
    fail("PR comments file is missing; cannot verify an over-ceiling exception marker (fail-closed)")
try:
    raw = json.loads(Path(comments_file).read_text(encoding="utf-8"))
except Exception as exc:
    fail(f"cannot parse PR comments JSON: {exc}")
comments = raw.get("comments", []) if isinstance(raw, dict) else raw
if not isinstance(comments, list):
    fail("unexpected PR comments JSON shape")
marker = re.compile(r"SIZE-EXCEPTION-APPROVED\s+head-sha=([0-9a-f]{40})")
valid, invalid = [], []
for comment in comments:
    if not isinstance(comment, dict):
        continue
    shas = marker.findall(comment.get("body") or "")
    if not shas:
        continue
    login = ((comment.get("author") or comment.get("user") or {}).get("login") or "").lower()
    user_type = (comment.get("user") or {}).get("type") or ""
    cid = comment.get("id") or comment.get("url") or "unknown"
    for sha in shas:
        if sha != head:
            print(f"exception marker audit: id={cid} author={login or 'unknown'} sha={sha} result=ignored_stale_head")
            continue
        reasons = []
        if login not in approvers:
            reasons.append("author_not_allowed_code_owner")
        if login and login == author.lower():
            reasons.append("pr_author_cannot_self_approve")
        if user_type == "Bot" or login.endswith("[bot]"):
            reasons.append("bot_account_not_allowed")
        if reasons:
            invalid.append((cid, login, reasons))
            print(f"exception marker audit: id={cid} author={login or 'unknown'} sha={sha} result=invalid:{','.join(reasons)}")
        else:
            valid.append((cid, login))
            print(f"exception marker audit: id={cid} author={login} sha={sha} result=valid")
if invalid:
    fail(f"invalid head-SHA-bound exception marker(s) for head {head}")
if not valid:
    fail(f"non-test diff {total} exceeds ceiling {ceiling} and no valid exception marker for head {head} was found; a non-author code owner must comment: SIZE-EXCEPTION-APPROVED head-sha={head}")
print(f"PR size gate PASS with code-owner exception ({len(valid)} valid marker(s), {total} lines, ceiling {ceiling})")
PY
