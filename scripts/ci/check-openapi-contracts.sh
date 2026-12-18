#!/usr/bin/env bash
# Lints committed OpenAPI contracts with integrity-pinned Redocly CLI; optional args restrict specs.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
REDOCLY_URL="https://registry.npmjs.org/@redocly/cli/-/cli-2.95.1.tgz"
REDOCLY_SHA512="X7xpC0rLHUrSwCXTN09gF03wQUaFfnp+oqu1RnKO2KI6rjz/EyX9tA1K8/Zj7gWzDbp1zgEp44CE0qyEClXE5w=="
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
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
curl -fsSL "$REDOCLY_URL" -o "$tmp/redocly.tgz"
node -e 'const c=require("crypto"),f=require("fs"),h=c.createHash("sha512").update(f.readFileSync(process.argv[1])).digest("base64");if(h!==process.argv[2]){console.error("integrity mismatch");process.exit(1)}' "$tmp/redocly.tgz" "$REDOCLY_SHA512"
tar -xzf "$tmp/redocly.tgz" -C "$tmp"
echo "Linting OpenAPI contracts with @redocly/cli@2.95.1: ${specs[*]}"
node "$tmp/package/bin/cli.js" lint --config scripts/ci/redocly.yaml --format=stylish "${specs[@]}"
