#!/usr/bin/env bash
# Decides whether the real preview lifecycle must run. Deny-list: a PR skips only when every changed
# path is known not to reach the preview; unknown paths, pushes and unresolvable diffs run.
set -euo pipefail
event_name="${EVENT_NAME:-${GITHUB_EVENT_NAME:-}}"
base_sha="${PR_BASE_SHA:-}"
changed=true
reason="fail_safe_non_pr_or_unresolved_diff"
if [[ "$event_name" == "pull_request" && -n "$base_sha" ]]; then
  tmp="$(mktemp)"
  if git -c core.quotePath=false diff --no-renames --name-only -z "$base_sha"...HEAD > "$tmp" 2>/dev/null; then
    changed=false
    reason="only_paths_unrelated_to_preview"
    while IFS= read -r -d '' path; do
      # Markdown skips only in documentation locations: the root, casino/ itself, specs and design.
      if [[ "$path" =~ ^(casino/((specs|design)/)?)?[^/]+\.md$ ]]; then continue; fi
      case "$path" in
        casino-games/*|virtual-sports/*|casino/docs/*) ;;
        .github/workflows/football-ci.yml|.github/workflows/uat-*.yml) ;;
        *) changed=true; reason="preview_or_unknown_paths_changed"; break ;;
      esac
    done < "$tmp"
  fi
  rm -f "$tmp"
fi
if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
  printf 'changed=%s\nreason=%s\n' "$changed" "$reason" >> "$GITHUB_OUTPUT"
fi
printf 'preview lifecycle required: %s (%s)\n' "$changed" "$reason"
