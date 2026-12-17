#!/usr/bin/env bash
# Validates the Slice 1 AsyncAPI contract and enforces BACKWARD_TRANSITIVE schema
# compatibility in CI by diffing the PR's asyncapi.yaml against the base ref.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ASYNCAPI_FILE="$ROOT/asyncapi.yaml"
ASYNCAPI_CLI_VERSION="6.3.1"

if ! grep -q '^  x-schema-compatibility: BACKWARD_TRANSITIVE$' "$ASYNCAPI_FILE"; then
  echo "asyncapi.yaml must declare x-schema-compatibility: BACKWARD_TRANSITIVE" >&2
  exit 1
fi

npx --yes "@asyncapi/cli@${ASYNCAPI_CLI_VERSION}" validate "$ASYNCAPI_FILE"

BASE_REF="${ASYNCAPI_BASE_REF:-}"
if [[ -n "$BASE_REF" ]] && git -C "$ROOT" rev-parse --verify "$BASE_REF^{commit}" >/dev/null 2>&1; then
  BASE_FILE="$(mktemp)"
  if git -C "$ROOT" show "$BASE_REF:virtual-sports/football/asyncapi.yaml" >"$BASE_FILE" 2>/dev/null; then
    echo "Checking BACKWARD_TRANSITIVE compatibility against $BASE_REF"
    # The CLI exits non-zero when it detects breaking changes.
    npx --yes "@asyncapi/cli@${ASYNCAPI_CLI_VERSION}" diff "$BASE_FILE" "$ASYNCAPI_FILE"
  else
    echo "No base asyncapi.yaml at $BASE_REF (first introduction); skipping diff."
  fi
  rm -f "$BASE_FILE"
else
  echo "No valid ASYNCAPI_BASE_REF commit (${BASE_REF:-unset}); skipped differential diff."
fi
