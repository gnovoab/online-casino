#!/usr/bin/env bash
# Lints every committed OpenAPI contract with the pinned Redocly CLI.
# Optional path arguments restrict the lint to specific specs (for local checks).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
REDOCLY_VERSION="2.95.1"
cd "$ROOT"
specs=("$@")
if [[ ${#specs[@]} -eq 0 ]]; then
  while IFS= read -r spec; do
    [[ -n "$spec" ]] && specs+=("$spec")
  done < <(git ls-files '*.yaml' '*.yml' | grep -E '(^|/)openapi[^/]*\.ya?ml$' | sort)
fi
[[ ${#specs[@]} -gt 0 ]] || { echo "ERROR: no OpenAPI specs found" >&2; exit 1; }
for spec in "${specs[@]}"; do
  [[ -f "$spec" ]] || { echo "ERROR: missing OpenAPI spec: $spec" >&2; exit 1; }
done
echo "Linting OpenAPI contracts with @redocly/cli@${REDOCLY_VERSION}: ${specs[*]}"
npx --yes "@redocly/cli@${REDOCLY_VERSION}" lint --config scripts/ci/redocly.yaml --format=stylish "${specs[@]}"
