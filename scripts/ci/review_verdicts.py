#!/usr/bin/env python3
"""Exact-head reviewer verdict gate for online-casino PRs (read-only, offline).
Checks the PR head SHA has required reviewer verdict comments per workflows/pr-review-loop.md (Code Reviewer
always; Principal Developer on Tier-2 paths or `Ready for Principal sign-off @ <sha>`; Security Reviewer on
security triggers). Never executes PR code or mutates GitHub; the workflow publishes this JSON as the
`review-verdicts` check run. Owner-account comments are procedural evidence, not independent proof.
"""
import json, os, re, subprocess, sys
from pathlib import Path
ROLES = ("Code Reviewer", "Principal Developer", "Security Reviewer")
ROLE_CODE = {"Code Reviewer": "CODE_REVIEWER", "Principal Developer": "PRINCIPAL_DEVELOPER", "Security Reviewer": "SECURITY_REVIEWER"}
SHA40 = re.compile(r"[0-9a-f]{40}")
TOKEN_RE = re.compile(r"(?<![A-Za-z0-9_])(Code Reviewer|Principal Developer|Security Reviewer)\s*:\s*(APPROVED|Request Changes)(?![A-Za-z])")
AT_SHA_RE = re.compile(r"\s*@\s*([0-9a-f]{40})(?![0-9a-fA-F])")
AT_RAW_RE = re.compile(r"\s*@\s*([^\s]+)")
READY_RE = re.compile(r"(?<![A-Za-z0-9_])Ready for Principal sign-off\s*@\s*([0-9a-f]{40})(?![0-9a-fA-F])")
MAX_CARRY_OVER_STEPS = 20
PROVENANCE_LIMITATION = "Verdict comments must be authored by the repository owner account. In this repository that account is also the PR author and coordinator verdict poster, so a matching comment is procedural evidence that an exact-head verdict was recorded, not independent cryptographic proof or attestation of reviewer identity. Bot and non-owner comments are ignored; missing, stale, malformed, conflicting or open Request Changes verdicts fail closed. Residual provenance/independence risk remains with the code owner."
LIMITATIONS = [
    "Path-based routing plus the `Ready for Principal sign-off @ <sha>` marker approximates workflows/pr-review-loop.md; semantic triggers (locking/concurrency, `[harmony]` without the marker) are not inferred.",
    "Verdict comments are owner-account issue comments: procedural evidence, not independent assurance or a cryptographic boundary.",
    "Carry-over applies only to verified clean merge commits of main into the approved head; Tier-2 overlap requires a fresh Principal approval. Branch protection and other checks are out of scope.",
]
# Routing policy (regex search per changed path); changes to enforcement are reviewed like the rest of CI.
TIER2_PATTERNS = [
    ("workflows", r"^\.github/workflows/"),
    ("dockerfile", r"(^|/)Dockerfile(\.[^/]+)?$"),
    ("ci_scripts", r"^scripts/ci/"),
    ("dependencies", r"(^|/)(build\.gradle(\.kts)?|settings\.gradle(\.kts)?|gradle\.lockfile|settings-gradle\.lockfile|libs\.versions\.toml|package\.json|package-lock\.json|pom\.xml|requirements[^/]*\.txt)$"),
    ("auth_or_security", r"^(casino|casino-games|virtual-sports)/.*/src/main/java/.*/(auth|security)/"),
    ("security_config", r"^(casino|casino-games|virtual-sports)/.*/src/main/java/.*/(SecurityConfig|AuthConfig|AuthProperties|WalletConfig|WalletProperties|WalletClientConfig|InternalSecurityProperties|OutboundHttpSecurity|ServiceJwtMinter|RateLimitProperties)\.java$"),
    ("wallet", r"^(casino|casino-games|virtual-sports)/.*/src/main/java/.*/wallet(client)?(/|$)"),
    ("compliance_player", r"^casino/backend/src/main/java/com/gnovoab/casino/player/(compliance|controller|service)/"),
    ("jpa_entity_or_repository", r"^(casino|casino-games|virtual-sports)/.*/src/main/java/.*/(domain|persistence|repository)/"),
    ("flyway_migration", r"^(casino|casino-games|virtual-sports)/.*/src/main/resources/db/migration/"),
    ("flyway_or_datasource_config", r"^(casino|casino-games|virtual-sports)/.*/src/main/java/.*/(Flyway[^/]*|JdbcConfig)\.java$"),
    ("application_config", r"^(casino|casino-games|virtual-sports)/.*/src/main/resources/application[^/]*\.(yml|yaml|properties)$"),
    ("frontend_auth_session", r"^casino/frontend/src/(auth/|api/client\.ts$|features/(auth|self-exclusion|responsible-gambling)/|features/slots/useSpin\.ts$)"),
    ("canvas_bridge_contract", r"^casino-games/slot-engine/design/bridge-contract\.md$"),
]
SECURITY_PATTERNS = [
    ("dependency_or_lockfile", r"(^|/)(build\.gradle(\.kts)?|settings\.gradle(\.kts)?|gradle\.lockfile|settings-gradle\.lockfile|libs\.versions\.toml|package\.json|package-lock\.json|pom\.xml|requirements[^/]*\.txt)$"),
    ("auth_or_security", r"^(casino|casino-games|virtual-sports)/.*/src/main/java/.*/(auth|security)/"),
    ("security_secrets_config", r"^(casino|casino-games|virtual-sports)/.*/src/main/(java/.*/(SecurityConfig|AuthConfig|AuthProperties|InternalSecurityProperties|OutboundHttpSecurity|ServiceJwtMinter|WalletClientConfig)\.java|resources/(application[^/]*\.(yml|yaml|properties)|.*\.(pem|key|p12|jks)))$"),
    ("secret_scan_or_env", r"(^|/)(\.env(\.[^/]+)?|\.gitleaks\.toml)$"),
    ("exposed_endpoint", r"^(casino|casino-games|virtual-sports)/.*/src/main/java/.*/(controller|web)/.*\.java$"),
    ("exposed_contract_or_edge", r"(^casino/.*openapi[^/]*\.ya?ml$|^(casino-games|virtual-sports)/.*openapi[^/]*\.ya?ml$|^casino/frontend/nginx/)"),
    ("outbound_client", r"^(casino|casino-games|virtual-sports)/.*/src/main/java/.*/[^/]*(Client|Fetcher)\.java$"),
    ("ci_or_supply_chain", r"(^\.github/workflows/|^scripts/ci/|(^|/)Dockerfile(\.[^/]+)?$)"),
]
TIER2_RE = [(label, re.compile(pattern)) for label, pattern in TIER2_PATTERNS]
SECURITY_RE = [(label, re.compile(pattern)) for label, pattern in SECURITY_PATTERNS]
class GateError(Exception):
    def __init__(self, code, message):
        super().__init__(message)
        self.code, self.message = code, message
def require(condition, code, message):
    if not condition: raise GateError(code, message)
def parse_options(argv):
    require(len(argv) % 2 == 0 and all(argv[i].startswith("--") for i in range(0, len(argv), 2)) and len(set(argv[::2])) == len(argv) // 2,
            "INVALID_ARGUMENT", "arguments must be unique --flag value pairs")
    return dict(zip(argv[::2], argv[1::2]))
def option(args, flag, env_name, default=""):
    return args[flag] if flag in args else os.environ.get(env_name, default)
def matches(path, patterns):
    return [label for label, rx in patterns if rx.search(path)]
def git(*args):
    try:
        proc = subprocess.run(["git", *args], text=True, capture_output=True)
    except OSError:
        raise GateError("GIT_UNAVAILABLE", "git executable is unavailable")
    except UnicodeError:
        raise GateError("DIFF_FAILED", "git output is not valid UTF-8")
    if proc.returncode != 0:
        raise GateError("DIFF_FAILED", f"git {' '.join(args)} failed: {proc.stderr.strip()[:200]}")
    return proc.stdout
def require_sha(label, value):
    value = (value or "").strip(); require(bool(SHA40.fullmatch(value)), f"INVALID_{label}", f"{label.lower()} must be a full 40-char lowercase sha: {value!r}")
    return value
def require_login(label, value):
    value = (value or "").strip(); require(bool(value) and len(value) <= 100 and re.fullmatch(r"\S+", value), f"INVALID_{label}", f"{label.lower()} must be a non-empty login without whitespace: {value!r}")
    return value
def author_of(item):
    raw = item.get("author"); user = item.get("user") if isinstance(item.get("user"), dict) else {}
    login = raw if isinstance(raw, str) else (raw.get("login") if isinstance(raw, dict) else user.get("login"))
    typ = (raw.get("type") or raw.get("__typename")) if isinstance(raw, dict) else (user.get("type") if not isinstance(raw, str) else None)
    login = str(login).strip() if login else ""
    return login, str(typ).strip() if typ else ("Bot" if login.endswith("[bot]") else "User")
def load_comments(path):
    require(bool(path), "COMMENTS_EVIDENCE_MISSING", "PR comments JSON evidence path is required; fail-closed")
    file = Path(path)
    require(file.is_file(), "COMMENTS_EVIDENCE_MISSING", f"PR comments evidence file is missing: {path}; fail-closed")
    try:
        raw = json.loads(file.read_text(encoding="utf-8"))
    except (OSError, UnicodeError, json.JSONDecodeError) as exc:
        raise GateError("COMMENTS_JSON_INVALID", f"cannot parse PR comments JSON: {exc}")
    items = raw.get("comments") if isinstance(raw, dict) else raw
    require(isinstance(items, list), "COMMENTS_JSON_INVALID", "unexpected PR comments JSON shape")
    out = []
    for index, item in enumerate(items):
        require(isinstance(item, dict) and isinstance(item.get("body", ""), str), "COMMENTS_JSON_INVALID", f"comment entry {index} has invalid shape")
        login, typ = author_of(item)
        out.append({"index": index, "id": str(item.get("id") or item.get("url") or item.get("html_url") or f"entry-{index}"),
                    "url": item.get("url") or item.get("html_url") or "", "created_at": item.get("createdAt") or item.get("created_at") or "",
                    "author": login, "author_type": typ, "body": item.get("body", "")})
    return out
def parse_comment(comment, head, owner, pr_author):
    login, typ, body = comment["author"], comment["author_type"], comment["body"]
    found = list(TOKEN_RE.finditer(body))
    ready = [m.group(1) for m in READY_RE.finditer(body)]
    if not found and not ready:
        return [], [], False
    meta = {"comment_id": comment["id"], "author": login, "author_type": typ, "url": comment["url"],
            "created_at": comment["created_at"], "author_matches_pr_author": login == pr_author}
    is_bot = typ.lower() == "bot" or login.endswith("[bot]")
    if login.lower() != owner.lower() or is_bot:
        reason = "bot_author" if is_bot else "untrusted_author"
        return [], [{**meta, "role": m.group(1), "verdict": m.group(2), "reason": reason} for m in found], False
    per_role = {}
    for i, m in enumerate(found):
        tail = body[m.end(): found[i + 1].start() if i + 1 < len(found) else len(body)]
        sha_match, raw_match = AT_SHA_RE.match(tail), AT_RAW_RE.match(tail)
        sha, sha_raw = (sha_match.group(1), None) if sha_match else (None, raw_match.group(1) if raw_match else None)
        per_role.setdefault(m.group(1), []).append((m.group(2), sha, sha_raw))
    events = []
    for role, verdicts in per_role.items():
        unique = list(dict.fromkeys(verdicts))
        if len(unique) > 1:
            events.append({**meta, "role": role, "verdict": "CONFLICTING", "sha": None, "sha_raw": None, "kind": "conflicting_verdicts"})
            continue
        verdict, sha, sha_raw = unique[0]
        if verdict == "APPROVED":
            kind = "approved" if sha == head else ("stale_approval" if sha else "malformed_approval")
        else:
            kind = "request_changes" if sha == head else ("stale_request_changes" if sha else "request_changes_unscoped")
        events.append({**meta, "role": role, "verdict": verdict, "sha": sha, "sha_raw": sha_raw, "kind": kind})
    return events, [], any(sha == head for sha in ready)
def safe_is_ancestor(ancestor, descendant):
    return subprocess.run(["git", "merge-base", "--is-ancestor", ancestor, descendant], capture_output=True, text=True).returncode == 0
def merge_parents(commit):
    proc = subprocess.run(["git", "rev-list", "--parents", "-n", "1", commit], capture_output=True, text=True)
    parts = proc.stdout.split()
    return (parts[1], parts[2]) if proc.returncode == 0 and len(parts) == 3 else None
def clean_merge_chain(head, approved, main_tip):
    """Return clean main-only merge steps from head back to approved, else None."""
    steps, cur = [], head
    for _ in range(MAX_CARRY_OVER_STEPS):
        if cur == approved:
            return steps
        pair = merge_parents(cur)
        if pair is None:
            return None
        previous, merged = pair
        if previous == merged or not safe_is_ancestor(merged, main_tip):
            return None
        try:
            proc = subprocess.run(["git", "merge-tree", "--write-tree", previous, merged], capture_output=True, text=True)
            first = proc.stdout.splitlines()[0].strip() if proc.stdout.splitlines() else ""
            if proc.returncode != 0 or first != git("rev-parse", "--verify", f"{cur}^{{tree}}").strip():
                return None
            base = git("merge-base", previous, merged).strip()
            main_paths = set(filter(None, git("diff", "--no-renames", "--name-only", base, merged).splitlines()))
            branch_paths = set(filter(None, git("diff", "--no-renames", "--name-only", base, previous).splitlines()))
        except (GateError, OSError, UnicodeError):
            return None
        overlap = sorted(p for p in (main_paths & branch_paths) if matches(p, TIER2_RE))
        steps.append({"head": cur, "previous": previous, "merged_main": merged, "tier2_overlap_paths": overlap})
        cur = previous
    return None
def apply_carry_over(role, entry, head, main_tip):
    if entry["state"] != "stale_approval" or not entry.get("latest"):
        return
    approved = entry["latest"]["sha"]
    steps = clean_merge_chain(head, approved, main_tip)
    if steps is None:
        entry["carry_over"] = {"eligible": False, "reason_code": "NOT_A_CLEAN_MERGE_OF_MAIN", "from_sha": approved}
        return
    overlap = sorted({p for step in steps for p in step["tier2_overlap_paths"]})
    if role == "Principal Developer" and overlap:
        entry["carry_over"] = {"eligible": False, "reason_code": "TIER2_DELTA_CHECK_REQUIRED", "from_sha": approved, "overlap_paths": overlap, "steps": steps}
        return
    entry["state"] = "approved_via_carry_over"
    entry["carry_over"] = {"eligible": True, "applied": True, "from_sha": approved, "steps": steps}
def public_event(ev):
    return {key: ev[key] for key in ("role", "verdict", "sha", "sha_raw", "comment_id", "author", "author_type", "author_matches_pr_author", "url", "created_at")}
def evaluate(args):
    pr_raw = option(args, "--pr", "PR_NUMBER").strip()
    require(bool(re.fullmatch(r"[1-9][0-9]*", pr_raw)), "INVALID_PR_NUMBER", f"PR number must be a positive integer: {pr_raw!r}")
    head = require_sha("HEAD_SHA", option(args, "--head", "PR_HEAD_SHA"))
    base = require_sha("BASE_SHA", option(args, "--base", "PR_BASE_SHA"))
    main_tip = require_sha("MAIN_TIP", option(args, "--main-tip", "PR_MAIN_TIP") or base)
    author = require_login("AUTHOR", option(args, "--author", "PR_AUTHOR"))
    owner = require_login("OWNER", option(args, "--owner", "VERDICT_AUTHOR") or os.environ.get("GITHUB_REPOSITORY_OWNER", ""))
    comments = load_comments(option(args, "--comments", "PR_COMMENTS_FILE").strip())
    try:
        changed = sorted({line for line in git("diff", "--no-renames", "--name-only", f"{base}...{head}").splitlines() if line})
    except GateError as exc:
        raise GateError("DIFF_FAILED", f"cannot compute PR diff {base}...{head}: {exc.message}")
    tier2_matches = [(path, labels) for path in changed if (labels := matches(path, TIER2_RE))]
    security_matches = [(path, labels) for path in changed if (labels := matches(path, SECURITY_RE))]
    all_events, ignored, escalation = [], [], False
    for comment in comments:
        events, ignored_events, escalated = parse_comment(comment, head, owner, author)
        all_events.extend(events); ignored.extend(ignored_events); escalation = escalation or escalated
    verdicts = {}
    for role in ROLES:
        role_events = [event for event in all_events if event["role"] == role]
        verdicts[role] = {"state": role_events[-1]["kind"] if role_events else "missing", "latest": role_events[-1] if role_events else None}
        apply_carry_over(role, verdicts[role], head, main_tip)
    required = ["Code Reviewer"] + (["Principal Developer"] if tier2_matches or escalation else []) + (["Security Reviewer"] if security_matches else [])
    reasons = []
    if any(verdicts[role]["state"] in ("request_changes", "request_changes_unscoped") for role in ROLES):
        reasons.append("OPEN_REQUEST_CHANGES")
    if any(verdicts[role]["state"] == "conflicting_verdicts" for role in ROLES):
        reasons.append("CONFLICTING_VERDICTS")
    for role in required:
        state, code, entry = verdicts[role]["state"], ROLE_CODE[role], verdicts[role]
        if state in ("approved", "approved_via_carry_over"):
            continue
        if state == "malformed_approval":
            reasons.append(f"MALFORMED_{code}_APPROVAL")
        elif state == "stale_approval":
            if (entry.get("carry_over") or {}).get("reason_code") == "TIER2_DELTA_CHECK_REQUIRED":
                reasons.append("PRINCIPAL_DELTA_CHECK_REQUIRED")
            else:
                reasons.append(f"STALE_{code}_APPROVAL")
        elif state == "stale_request_changes":
            reasons.append(f"MISSING_CURRENT_{code}_VERDICT")
        elif state not in ("request_changes", "request_changes_unscoped", "conflicting_verdicts"):
            reasons.append(f"MISSING_{code}_VERDICT")
    reasons = list(dict.fromkeys(reasons))
    out_verdicts = {}
    for role in ROLES:
        entry = verdicts[role]
        latest = entry["latest"]
        out_verdicts[role] = {"state": entry["state"], "required": role in required,
                              "latest": None if latest is None else public_event(latest), "carry_over": entry.get("carry_over")}
    return {
        "gate_result": "PASS" if not reasons else "FAIL",
        "reason_codes": reasons,
        "message": "required exact-head reviewer verdicts satisfied" if not reasons else "reviewer verdict gate failed: " + ", ".join(reasons),
        "pr_number": int(pr_raw), "head_sha": head, "base_sha": base, "main_tip": main_tip, "author": author, "required_roles": required,
        "routing": {"tier2_required": "Principal Developer" in required, "tier2_path_matched": bool(tier2_matches),
                    "tier2_escalation_marker_at_head": escalation, "security_required": "Security Reviewer" in required,
                    "high_risk_paths": [{"path": path, "categories": labels} for path, labels in tier2_matches],
                    "security_paths": [{"path": path, "categories": labels} for path, labels in security_matches]},
        "verdicts": out_verdicts,
        "evidence": [public_event(event) for event in all_events],
        "ignored_verdict_comments": ignored,
        "provenance": {"verdict_author_allowlist": [owner], "owner_account_only": True, "author_matches_pr_author": owner.lower() == author.lower(),
                       "independent_provenance": False, "basis": "owner_account_shared_identity_procedural_evidence", "limitation": PROVENANCE_LIMITATION},
        "limitations": LIMITATIONS,
    }
def cli_verify(argv):
    try:
        args = parse_options(argv)
        unknown = sorted(set(args) - {"--pr", "--head", "--base", "--main-tip", "--author", "--comments", "--owner"})
        require(not unknown, "INVALID_ARGUMENT", f"unknown option(s): {','.join(unknown)}")
    except GateError as exc:
        print(f"ERROR[{exc.code}]: {exc.message}", file=sys.stderr)
        return 2
    try:
        report = evaluate(args)
        print(json.dumps(report, indent=2, sort_keys=True))
        return 0 if report["gate_result"] == "PASS" else 1
    except GateError as exc:
        print(json.dumps({"gate_result": "FAIL", "reason_codes": [exc.code], "message": exc.message}, indent=2, sort_keys=True))
        print(f"ERROR[{exc.code}]: {exc.message}", file=sys.stderr)
        return 1
    except Exception as exc:
        print(json.dumps({"gate_result": "FAIL", "reason_codes": ["INTERNAL_ERROR"], "message": f"unexpected failure: {exc}"}, indent=2, sort_keys=True))
        print(f"ERROR[INTERNAL_ERROR]: unexpected failure: {exc}", file=sys.stderr)
        return 2
if __name__ == "__main__":
    if len(sys.argv) < 2 or sys.argv[1] != "verify":
        print("ERROR[INVALID_ARGUMENT]: expected subcommand verify", file=sys.stderr)
        raise SystemExit(2)
    raise SystemExit(cli_verify(sys.argv[2:]))