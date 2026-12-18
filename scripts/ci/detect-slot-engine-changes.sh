#!/usr/bin/env bash
# Decides whether slot-engine validation must run for the current event.
# PRs skip only for a resolvable diff limited to unrelated paths; pushes/missing diffs fail safe.
set -euo pipefail
event_name="${EVENT_NAME:-${GITHUB_EVENT_NAME:-}}"
base_sha="${PR_BASE_SHA:-}"
changed=true
reason="fail_safe_non_pr_or_unresolved_diff"
if [[ "$event_name" == "pull_request" && -n "$base_sha" ]]; then
  tmp="$(mktemp)"
  if git -c core.quotePath=false diff --no-renames --name-only -z "$base_sha"...HEAD > "$tmp" 2>/dev/null; then
    changed=false
    reason="no_slot_engine_paths_changed"
    while IFS= read -r -d '' path; do
      case "$path" in
        casino-games/slot-engine/*|.github/workflows/casino-ci.yml|scripts/ci/*) changed=true; reason="slot_engine_paths_changed"; break ;;
        "") changed=true; reason="fail_safe_unreadable_path"; break ;;
      esac
    done < "$tmp"
  fi
  rm -f "$tmp"
fi
if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
  printf 'changed=%s\nreason=%s\n' "$changed" "$reason" >> "$GITHUB_OUTPUT"
fi
printf 'slot-engine checks required: %s (%s)\n' "$changed" "$reason"
