#!/usr/bin/env bash
# Generates local-only RS256 service keys for the backend `local-wallet` profile (board #458).
# Idempotent: existing private keys are kept. Each service gets its own directory so that a game
# mounts only its own private key and casino mounts only public keys. Nothing is printed.
set -euo pipefail
umask 077
CASINO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="${1:-$CASINO_DIR/.preview/local-wallet-keys}"
mkdir -p "$OUT/casino" "$OUT/slot-engine" "$OUT/virtual-football"
# Private keys have no .pem suffix, so inside a work tree the directory itself must be ignored.
if git -C "$OUT" rev-parse --is-inside-work-tree >/dev/null 2>&1 &&
  ! git -C "$OUT" check-ignore -q "$OUT/virtual-football/key"; then
  echo "local-wallet-keys: output directory is inside a git work tree and not ignored" >&2
  exit 1
fi

generate() { # service, private key file, public key file
  local private="$OUT/$1/$2"
  if [ ! -s "$private" ]; then
    openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$private.tmp" 2>/dev/null
    mv "$private.tmp" "$private"
  fi
  openssl pkey -in "$private" -pubout -out "$OUT/casino/$3"
  chmod 644 "$OUT/casino/$3"
}

generate slot-engine SLOT_WALLET_SIGNING_PRIVATE_KEY_PEM LOCAL_WALLET_SLOT_ENGINE_PUBLIC_KEY_PEM
generate virtual-football FOOTBALL_SERVICE_JWT_PRIVATE_KEY \
  LOCAL_WALLET_VIRTUAL_FOOTBALL_PUBLIC_KEY_PEM
echo "local-wallet-keys: keys ready under $OUT"
