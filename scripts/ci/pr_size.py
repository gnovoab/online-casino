#!/usr/bin/env python3
"""Shared read-only implementation for Stage 2 PR size measurement and strict policy scripts.

Reads only git object data and caller-supplied comments JSON; never executes PR code or mutates
repository/PR/network state. Owner exception governance is procedural human governance: a shared
GitHub identity cannot distinguish the human owner from an agent using that account/token.
"""
import json, os, re, subprocess, sys
from pathlib import Path

CEILING = 400
GOVERNANCE = "procedural_owner_authorized_not_independent_human_approval"
START = "OWNER-SIZE-EXCEPTION-AUTHORIZED"
END = "END-OWNER-SIZE-EXCEPTION-AUTHORIZED"
REQUIRED_FIELDS = {"pr", "head-sha", "measured-non-test-lines", "default-ceiling",
                   "authorized-max-lines", "justification", "decision-reference"}
INT_FIELDS = ("pr", "measured-non-test-lines", "default-ceiling", "authorized-max-lines")
MEAS_KEYS = ("author", "base_sha", "binary_non_test_files", "ceiling", "head_sha",
             "non_test_changed_lines", "over_ceiling", "pr_number", "test_changed_lines")
SHA40 = re.compile(r"[0-9a-f]{40}")

class GateError(Exception):
    def __init__(self, code, message): self.code, self.message = code, message

def require(condition, code, message):
    if not condition: raise GateError(code, message)

def parse_options(argv):
    require(len(argv) % 2 == 0 and all(argv[i].startswith("--") for i in range(0, len(argv), 2)) and len(set(argv[::2])) == len(argv) // 2,
            "INVALID_ARGUMENT", "arguments must be unique --flag value pairs")
    return dict(zip(argv[::2], argv[1::2]))

def option(args, flag, env_name, default=""):
    if flag in args: return args[flag]
    return os.environ.get(env_name, default)

def is_test_path(path):
    parts = path.split("/")
    return "/src/test/" in "/" + path or "e2e" in parts[:-1] or bool(re.fullmatch(r".+\.(test|spec)\.[^/]+", parts[-1]))

def measure(base, head, pr_raw, author):
    base, head, pr_raw, author = (item.strip() for item in (base, head, pr_raw, author))
    require(SHA40.fullmatch(base), "INVALID_BASE_SHA", f"base SHA must be a full 40-char lowercase sha: {base!r}")
    require(SHA40.fullmatch(head), "INVALID_HEAD_SHA", f"head SHA must be a full 40-char lowercase sha: {head!r}")
    require(re.fullmatch(r"[1-9][0-9]*", pr_raw), "INVALID_PR_NUMBER", f"PR number must be a positive integer: {pr_raw!r}")
    require(len(author) <= 100 and re.fullmatch(r"\S+", author), "INVALID_AUTHOR", f"author must be a login without whitespace: {author!r}")
    try:
        numstat = subprocess.check_output(["git", "diff", "--numstat", f"{base}...{head}"], text=True, stderr=subprocess.PIPE)
    except subprocess.CalledProcessError:
        raise GateError("DIFF_FAILED", f"cannot compute git diff {base}...{head}")
    except OSError:
        raise GateError("GIT_UNAVAILABLE", "git executable is not available or could not be executed")
    except UnicodeError:
        raise GateError("DIFF_FAILED", f"cannot decode git diff output for {base}...{head}")
    non_test = test_lines = binary_non_test = 0
    for lineno, line in enumerate(numstat.splitlines(), 1):
        if not line:
            continue
        parts = line.split("\t")
        require(len(parts) == 3 and parts[2], "MALFORMED_NUMSTAT", f"line {lineno} is not <added>\\t<deleted>\\t<path>")
        added, deleted, path = parts
        binary = added == "-" or deleted == "-"
        if binary:
            require(added == "-" and deleted == "-", "MALFORMED_NUMSTAT", f"line {lineno} has a partial binary marker")
            lines = CEILING + 1
        else:
            require(re.fullmatch(r"[0-9]+", added) and re.fullmatch(r"[0-9]+", deleted), "MALFORMED_NUMSTAT", f"line {lineno} has non-integer line counts")
            lines = int(added) + int(deleted)
        if is_test_path(path):
            test_lines += 0 if binary else lines
            continue
        binary_non_test += int(binary)
        non_test += lines
    return {"author": author, "base_sha": base, "binary_non_test_files": binary_non_test, "ceiling": CEILING,
            "head_sha": head, "measurement_ok": True, "non_test_changed_lines": non_test,
            "over_ceiling": non_test > CEILING, "pr_number": int(pr_raw), "test_changed_lines": test_lines}

def bad(cid, message, code="EXCEPTION_RECORD_MALFORMED"):
    raise GateError(code, f"comment {cid}: {message}")

def parse_blocks(body, login, utype, cid):
    blocks, legacy, lines, idx = [], False, body.splitlines(), 0
    while idx < len(lines):
        line = lines[idx].strip()
        if "SIZE-EXCEPTION-APPROVED" in line:
            legacy, idx = True, idx + 1
            continue
        require(not (START in line and line != START), "EXCEPTION_RECORD_MALFORMED", f"comment {cid}: malformed marker line")
        if line == START:
            fields, end_idx, closed = {}, idx + 1, False
            while end_idx < len(lines):
                text = lines[end_idx].strip()
                if END in text:
                    require(text == END, "EXCEPTION_RECORD_MALFORMED", f"comment {cid}: malformed end marker")
                    closed = True
                    break
                require(bool(text) and START not in text, "EXCEPTION_RECORD_MALFORMED", f"comment {cid}: blank or nested record line")
                require("=" in text, "EXCEPTION_RECORD_MALFORMED", f"comment {cid}: field is not key=value")
                key, value = (part.strip() for part in text.split("=", 1))
                require(bool(re.fullmatch(r"[a-z][a-z0-9-]*", key)) and key not in fields, "EXCEPTION_RECORD_MALFORMED", f"comment {cid}: malformed or duplicate field {key!r}")
                fields[key] = value
                end_idx += 1
            require(closed, "EXCEPTION_RECORD_MALFORMED", f"comment {cid}: unterminated record")
            blocks.append({"fields": fields, "login": login, "utype": utype, "comment_id": cid})
            idx = end_idx + 1
            continue
        require(END not in line, "EXCEPTION_RECORD_MALFORMED", f"comment {cid}: unmatched end marker")
        idx += 1
    return blocks, legacy

def normalize_block(block, owner):
    fields, login, utype, cid = block["fields"], block["login"], block["utype"], block["comment_id"]
    require(login and login == owner and utype.lower() != "bot" and not login.endswith("[bot]"), "UNTRUSTED_EXCEPTION_AUTHOR", f"comment {cid}: record must be authored by repository owner {owner!r}, not {login or 'unknown'!r}")
    if set(fields) != REQUIRED_FIELDS:
        missing = ",".join(sorted(REQUIRED_FIELDS - set(fields))) or "none"
        extra = ",".join(sorted(set(fields) - REQUIRED_FIELDS)) or "none"
        bad(cid, f"fields mismatch (missing={missing}; extra={extra})")
    for field in INT_FIELDS:
        require(re.fullmatch(r"[0-9]+", fields[field]), "EXCEPTION_INVALID_INTEGER", f"comment {cid}: {field} must be a non-negative integer")
    numbers = {key: int(fields[key]) for key in INT_FIELDS}
    require(min(numbers["pr"], numbers["default-ceiling"], numbers["authorized-max-lines"]) > 0, "EXCEPTION_INVALID_INTEGER", f"comment {cid}: pr, default-ceiling and authorized-max-lines must be positive")
    require(SHA40.fullmatch(fields["head-sha"]), "EXCEPTION_INVALID_HEAD_SHA", f"comment {cid}: head-sha must be a full 40-char lowercase sha")
    justification = fields["justification"]
    require(1 <= len(justification) <= 500 and not re.search(r"[\x00-\x1f\x7f]", justification), "EXCEPTION_JUSTIFICATION_INVALID", f"comment {cid}: justification must be 1-500 printable characters")
    decision = fields["decision-reference"]
    require(re.fullmatch(r"https://github\.com/\S+", decision) and len(decision) <= 500, "EXCEPTION_DECISION_REFERENCE_INVALID", f"comment {cid}: decision-reference must be a GitHub https URL")
    return {"author": login, "comment_id": cid, "decision_reference": decision, "default_ceiling": numbers["default-ceiling"],
            "head_sha": fields["head-sha"], "justification": justification, "measured_non_test_lines": numbers["measured-non-test-lines"],
            "pr": numbers["pr"], "authorized_max_lines": numbers["authorized-max-lines"]}

def evaluate_blocks(blocks, legacy, head, meas, owner):
    if not blocks:
        if legacy:
            raise GateError("LEGACY_EXCEPTION_MARKER_NOT_ACCEPTED", "legacy SIZE-EXCEPTION-APPROVED marker does not authorise pr-size-policy")
        raise GateError("OWNER_EXCEPTION_REQUIRED", "over-ceiling PR requires an OWNER-SIZE-EXCEPTION-AUTHORIZED record from the repository owner")
    normalized = [normalize_block(block, owner) for block in blocks]
    current = [block for block in normalized if block["head_sha"] == head]
    require(current, "STALE_EXCEPTION_HEAD_SHA", f"exception record does not bind current head {head}")
    require(len(current) == 1, "EXCEPTION_RECORD_DUPLICATE_OR_CONFLICTING", "multiple owner exception records target the current head")
    exc = current[0]
    require(exc["pr"] == meas["pr_number"], "EXCEPTION_PR_MISMATCH", f"exception pr {exc['pr']} does not match PR {meas['pr_number']}")
    require(exc["measured_non_test_lines"] == meas["non_test_changed_lines"], "EXCEPTION_MEASURED_LINES_MISMATCH", f"exception measured lines {exc['measured_non_test_lines']} do not match trusted measurement {meas['non_test_changed_lines']}")
    require(exc["default_ceiling"] == meas["ceiling"], "EXCEPTION_DEFAULT_CEILING_MISMATCH", f"exception default ceiling {exc['default_ceiling']} does not match {meas['ceiling']}")
    require(exc["authorized_max_lines"] >= meas["non_test_changed_lines"], "EXCEPTION_AUTHORIZED_MAX_EXCEEDED", f"measured lines {meas['non_test_changed_lines']} exceed authorised maximum {exc['authorized_max_lines']}")
    return exc

def base_result(meas, code, message, status="FAIL"):
    out = {"governance_model": GOVERNANCE, "policy_result": status, "reason_code": code, "message": message}
    if isinstance(meas, dict): out.update({key: meas[key] for key in MEAS_KEYS if key in meas})
    return out

def finish(result):
    print(json.dumps(result, indent=2, sort_keys=True))
    return 0 if result["policy_result"] == "PASS" else 1

def cli_measure(argv):
    try:
        args = parse_options(argv)
        unknown = sorted(set(args) - {"--base", "--head", "--pr", "--author"})
        require(not unknown, "INVALID_ARGUMENT", f"unknown option(s): {','.join(unknown)}")
        report = measure(option(args, "--base", "PR_BASE_SHA"), option(args, "--head", "PR_HEAD_SHA"),
                         option(args, "--pr", "PR_NUMBER"), option(args, "--author", "PR_AUTHOR"))
        print(json.dumps(report, indent=2, sort_keys=True))
        return 0
    except GateError as exc:
        print(f"ERROR[{exc.code}]: {exc.message}", file=sys.stderr)
        return 1
    except Exception as exc:
        print(f"ERROR[INTERNAL_ERROR]: unexpected measurement failure: {exc}", file=sys.stderr)
        return 1

def cli_validate(argv):
    try:
        args = parse_options(argv)
        unknown = sorted(set(args) - {"--base", "--head", "--pr", "--author", "--comments", "--owner"})
        require(not unknown, "INVALID_ARGUMENT", f"unknown option(s): {','.join(unknown)}")
    except GateError as exc:
        print(f"ERROR[{exc.code}]: {exc.message}", file=sys.stderr)
        return 2
    base, head = option(args, "--base", "PR_BASE_SHA"), option(args, "--head", "PR_HEAD_SHA")
    pr_raw, author = option(args, "--pr", "PR_NUMBER"), option(args, "--author", "PR_AUTHOR")
    comments_path = option(args, "--comments", "PR_COMMENTS_FILE").strip()
    owner = option(args, "--owner", "SIZE_EXCEPTION_OWNER").strip() or os.environ.get("GITHUB_REPOSITORY_OWNER", "gnovoab").strip()
    owner = owner.lower()
    try:
        meas = measure(base, head, pr_raw, author)
    except Exception as exc:
        code = exc.code if isinstance(exc, GateError) else "INTERNAL_ERROR"
        out = base_result(None, "MEASUREMENT_FAILED", f"trusted measurement failed ({code})")
        out["measurement_reason_code"] = code
        return finish(out)
    if not meas["over_ceiling"]:
        return finish(base_result(meas, "WITHIN_CEILING", f"non-test diff {meas['non_test_changed_lines']} within ceiling {meas['ceiling']}", "PASS"))
    if not comments_path or not Path(comments_path).is_file():
        return finish(base_result(meas, "COMMENTS_EVIDENCE_MISSING", "over-ceiling PR requires PR comments JSON evidence; fail-closed"))
    try:
        raw = json.loads(Path(comments_path).read_text(encoding="utf-8"))
        comments = raw.get("comments") if isinstance(raw, dict) else raw
        require(isinstance(comments, list), "COMMENTS_JSON_INVALID", "unexpected PR comments JSON shape")
        blocks, legacy_seen = [], False
        for index, comment in enumerate(comments):
            require(isinstance(comment, dict) and isinstance(comment.get("body", ""), str), "COMMENTS_JSON_INVALID", f"comment entry {index} has invalid shape")
            author_obj = comment.get("author") if isinstance(comment.get("author"), dict) else comment.get("user")
            author_obj = author_obj if isinstance(author_obj, dict) else {}
            login = str(author_obj.get("login") or "").strip().lower()
            cid = str(comment.get("id") or comment.get("url") or f"entry-{index}")
            parsed, legacy = parse_blocks(comment.get("body", ""), login, str(author_obj.get("type") or "").strip(), cid)
            blocks.extend(parsed)
            legacy_seen = legacy_seen or legacy
        exc = evaluate_blocks(blocks, legacy_seen, meas["head_sha"], meas, owner)
    except GateError as err:
        return finish(base_result(meas, err.code, err.message))
    except Exception as err:
        return finish(base_result(meas, "COMMENTS_JSON_INVALID", f"cannot parse PR comments JSON: {err}"))
    out = base_result(meas, "OWNER_EXCEPTION_AUTHORIZED",
                      f"owner-authorised exception: measured {meas['non_test_changed_lines']} <= authorised max {exc['authorized_max_lines']} for head {head} (procedural human governance, not independent human approval)", "PASS")
    out["exception"] = exc
    return finish(out)

if __name__ == "__main__":
    if len(sys.argv) < 2 or sys.argv[1] not in {"measure", "validate"}:
        print("ERROR[INVALID_ARGUMENT]: expected subcommand measure|validate", file=sys.stderr)
        raise SystemExit(2)
    raise SystemExit(cli_measure(sys.argv[2:]) if sys.argv[1] == "measure" else cli_validate(sys.argv[2:]))
