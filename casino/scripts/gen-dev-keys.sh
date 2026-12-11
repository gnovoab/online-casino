#!/usr/bin/env bash
set -euo pipefail
mkdir -p .dev-keys
openssl genpkey -algorithm RSA -out .dev-keys/private.pem -pkeyopt rsa_keygen_bits:2048
openssl rsa -pubout -in .dev-keys/private.pem -out .dev-keys/public.pem
chmod 600 .dev-keys/private.pem
echo "Generated local RS256 dev keypair in .dev-keys/ (gitignored)."
