#!/usr/bin/env bash
# Decides whether slot-engine validation must run for the current event.
# Pull requests skip only when a resolvable diff is limited to unrelated paths.
# Push events, missing base SHAs, and unresolvable diffs fail safe by running full checks.
set -euo pipefail

event_name="${EVENT_NAME:-${GITHUB_EVENT_NAME:-}}"
base_sha="${PR_BASE_SHA:-}"
changed=true
reason="fail_safe_non_pr_or_unresolved_diff"

if [[ "$event_name" == "pull_request" && -n "$base_sha" ]]; then
  if changed_files="$(git diff --name-only "$base_sha"...HEAD 2>/dev/null)"; then
    if printf '%s\n' "$changed_files" | grep -Eq '^(casino-games/slot-engine/|\.github/workflows/casino-ci\.yml$|scripts/ci/)'; then
      changed=true
      reason="slot_engine_paths_changed"
    else
      changed=false
      reason="no_slot_engine_paths_changed"
    fi
  fi
fi

if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
  printf 'changed=%s\nreason=%s\n' "$changed" "$reason" >> "$GITHUB_OUTPUT"
fi
printf 'slot-engine checks required: %s (%s)\n' "$changed" "$reason"
