#!/usr/bin/env bash
# Tests for the casino frontend image (ai-task-board#269/#270).
#   frontend-image.test.sh static            config assertions on the repo files (no docker)
#   frontend-image.test.sh guard             05-casino-guard.sh logic in a temp dir (no docker)
#   frontend-image.test.sh container IMAGE   container-level tests (needs docker, openssl, curl)
# NOT wired into CI yet (that is step S1b, a separate PR); until it is, run it by hand.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FE="$(cd "$HERE/../../frontend" && pwd)"
TPL="$FE/nginx/casino.conf.template"
SNIP="$FE/nginx/security-headers.conf"
GUARD="$FE/nginx/05-casino-guard.sh"
FILTER='^(BACKEND_HOST|CASINO_ALLOWED_ORIGIN|NGINX_LOCAL_RESOLVERS)$'
PASS=0
FAILS=0
ok() { PASS=$((PASS + 1)); printf 'ok   %s\n' "$1"; }
bad() { FAILS=$((FAILS + 1)); printf 'FAIL %s\n' "$1" >&2; }
check() { local name="$1"; shift; if "$@" >/dev/null 2>&1; then ok "$name"; else bad "$name"; fi; }
refute() { local name="$1"; shift; if "$@" >/dev/null 2>&1; then bad "$name"; else ok "$name"; fi; }
has() { grep -Eq -- "$1" "$2"; }

test_static() {
  local d
  for d in 'proxy_ssl_verify on;' 'proxy_ssl_verify_depth 3;' 'proxy_ssl_trusted_certificate /etc/ssl/certs/ca-certificates.crt;' \
    'proxy_ssl_name \$backend_host;' 'proxy_ssl_server_name on;' 'proxy_ssl_protocols TLSv1.2 TLSv1.3;' 'proxy_set_header Host \$backend_host;' \
    'proxy_pass \$upstream;' 'resolver \$\{NGINX_LOCAL_RESOLVERS\}' 'set \$upstream https://\$backend_host;'; do
    check "template has: $d" has "$d" "$TPL"
  done
  refute "proxy_pass has no URI part" has 'proxy_pass [^;]*\$[a-z_]+/' "$TPL"
  refute "template never hides backend Cache-Control" has 'proxy_hide_header +Cache-Control' "$TPL"
  refute "headers snippet never sets Cache-Control" has '^[[:space:]]*add_header[[:space:]]+Cache-Control' "$SNIP"
  refute "no proxy_cache" has 'proxy_cache ' "$TPL"
  check "X-Forwarded-For dropped" has 'proxy_set_header X-Forwarded-For "";' "$TPL"
  check "X-Real-IP dropped" has 'proxy_set_header X-Real-IP "";' "$TPL"
  local locs incs
  locs="$(grep -cE '^[[:space:]]*location ' "$TPL")"
  incs="$(grep -cE 'include /etc/nginx/snippets/security-headers.conf;' "$TPL")"
  [ "$incs" -eq $((locs + 1)) ] && ok "snippet included in the server and all $locs locations" || bad "snippet include count $incs vs $locs locations"
  local h
  for h in "default-src 'self'" "connect-src 'self'" "object-src 'none'" "base-uri 'none'" "frame-ancestors 'none'" "form-action 'self'" \
    'Cross-Origin-Opener-Policy "same-origin"' 'X-Content-Type-Options "nosniff"' 'Referrer-Policy "no-referrer"' 'X-Robots-Tag "noindex, nofollow, noarchive"'; do
    check "snippet has: $h" has "$h" "$SNIP"
  done
  refute "CSP has no unsafe-inline or wildcard" has "unsafe-inline|unsafe-eval|\*" "$SNIP"
  refute "HSTS has no preload or includeSubDomains" has 'Strict-Transport-Security.*(preload|includeSubDomains)' "$SNIP"
  [ "$(grep -c ' always;' "$SNIP")" = "$(grep -c '^add_header' "$SNIP")" ] && ok "every snippet header uses always" || bad "snippet header without always"
  check "Dockerfile: base images pinned by digest" test "$(grep -cE '^FROM .*@sha256:[0-9a-f]{64}' "$FE/Dockerfile")" = 2
  check "Dockerfile: guard COPY --chmod=0555 under 05-" has 'COPY --chmod=0555 nginx/05-casino-guard.sh /docker-entrypoint.d/05-casino-guard.sh' "$FE/Dockerfile"
  check "Dockerfile: filter equals the exact variable list" has 'NGINX_ENVSUBST_FILTER="\^\(BACKEND_HOST\|CASINO_ALLOWED_ORIGIN\|NGINX_LOCAL_RESOLVERS\)\\\$"' "$FE/Dockerfile"
  check "Dockerfile: non-root user and port 8080" bash -c "grep -q '^USER 101' '$FE/Dockerfile' && grep -q '^EXPOSE 8080' '$FE/Dockerfile'"
  check "Dockerfile: OCI revision and source labels" bash -c "grep -q 'org.opencontainers.image.revision' '$FE/Dockerfile' && grep -q 'org.opencontainers.image.source' '$FE/Dockerfile'"
  check "guard has set -eu" has '^set -eu$' "$GUARD"
}

guard_run() { # env assignments as args; returns the guard exit code
  local t="$1"; shift
  env -i PATH="$PATH" CASINO_INDEX_SRC="$t/index.html" CASINO_RUNTIME_DIR="$t/web" NGINX_ENVSUBST_OUTPUT_DIR="$t/conf" CASINO_NGINX_TMP="$t/tmp" \
    NGINX_ENVSUBST_FILTER="$FILTER" BACKEND_HOST=api-uat.onrender.com CASINO_ALLOWED_ORIGIN=https://web-uat.onrender.com "$@" sh "$GUARD" >"$t/out" 2>&1
}

test_guard() {
  local t m='<meta name="casino-environment" content="" />'
  t="$(mktemp -d "${TMPDIR:-/tmp}/casino-t.XXXXXX")"; trap 'rm -rf "$t"' RETURN
  printf '<html>\n<head>\n%s\n<title>x</title>\n</head>\n</html>\n' "$m" > "$t/index.html"
  check "guard: empty marker passes and copies verbatim" guard_run "$t"
  check "guard: empty copy identical" cmp "$t/index.html" "$t/web/index.html"
  check "guard: uat passes" guard_run "$t" CASINO_ENVIRONMENT=uat
  check "guard: uat copy has marker once" test "$(grep -oF 'content="uat" />' "$t/web/index.html" | wc -l | tr -d ' ')" = 1
  check "guard: uat copy differs only in the marker line" test "$(diff "$t/index.html" "$t/web/index.html" | grep -c '^>')" = 1
  check "guard: logs only the marker value" bash -c "grep -q 'marker=uat' '$t/out' && ! grep -q 'onrender' '$t/out'"
  local v
  for v in "" evil.com -a.onrender.com a-.onrender.com a.onrender.com.evil.com A.onrender.com 'a.onrender.com;x' $'a.onrender.com\nb.onrender.com' a.b.onrender.com ' a.onrender.com'; do
    refute "guard: rejects BACKEND_HOST=$(printf %q "$v")" guard_run "$t" "BACKEND_HOST=$v"
  done
  check "guard: accepts single-char label" guard_run "$t" BACKEND_HOST=a.onrender.com
  for v in prod UAT " uat" "uat " $'uat\nuat'; do refute "guard: rejects CASINO_ENVIRONMENT=$(printf %q "$v")" guard_run "$t" "CASINO_ENVIRONMENT=$v"; done
  for v in "" http://x.onrender.com https://x.onrender.com/path 'https://x";y' https://x.onrender.com/; do
    refute "guard: rejects CASINO_ALLOWED_ORIGIN=$(printf %q "$v")" guard_run "$t" "CASINO_ALLOWED_ORIGIN=$v"
  done
  refute "guard: rejects a changed NGINX_ENVSUBST_FILTER" guard_run "$t" 'NGINX_ENVSUBST_FILTER=^.*$'
  printf '<html>\n</html>\n' > "$t/index.html"
  refute "guard: marker count 0 fails" guard_run "$t"
  printf '%s\n%s\n' "$m" "$m" > "$t/index.html"
  refute "guard: marker count 2 fails" guard_run "$t"
  printf '%s\n<meta name="casino-environment" content="x" />\n' "$m" > "$t/index.html"
  refute "guard: a second marker element fails" guard_run "$t"
}

# ---- container tests -------------------------------------------------------------------------
IMG="" NET="" WORK="" PORT="" STUBBASE=""
RUNFLAGS=(--read-only --tmpfs /tmp --tmpfs /var/cache/nginx --cap-drop ALL --security-opt no-new-privileges)
cleanup() { [ -n "$NET" ] && { docker ps -aq --filter "label=casino-test=$$" | xargs -r docker rm -f >/dev/null 2>&1 || true; docker network rm "$NET" >/dev/null 2>&1 || true; }; [ -n "$WORK" ] && rm -rf "$WORK"; return 0; }

fe_start() { # name, then env/docker args; sets PORT; waits for /healthz
  local name="$1"; shift
  docker run -d --name "$name" --label "casino-test=$$" --network "$NET" -p 127.0.0.1::8080 "${RUNFLAGS[@]}" "$@" "$IMG" >/dev/null
  PORT="$(docker port "$name" 8080/tcp | head -1 | sed 's/.*://')"
  local i
  for i in $(seq 1 40); do curl -fsS "http://127.0.0.1:$PORT/healthz" >/dev/null 2>&1 && return 0; sleep 0.5; done
  docker logs "$name" >&2 || true; return 1
}
req() { curl -sS -i --max-time 20 "$@"; } # prints headers and body
hdr_count() { printf '%s' "$1" | tr -d '\r' | grep -ciE "^$2:" || true; }
hdr_val() { printf '%s' "$1" | tr -d '\r' | grep -iE "^$2:" | head -1 | cut -d' ' -f2-; }

assert_headers() { # label, response
  local label="$1" r="$2" h
  for h in Content-Security-Policy Strict-Transport-Security X-Content-Type-Options Referrer-Policy Cross-Origin-Opener-Policy Permissions-Policy X-Robots-Tag; do
    [ "$(hdr_count "$r" "$h")" = 1 ] && ok "$label: exactly one $h" || bad "$label: $h count is $(hdr_count "$r" "$h")"
  done
  hdr_val "$r" Server | grep -qE 'nginx/[0-9]' && bad "$label: Server leaks version" || ok "$label: no server version"
  hdr_val "$r" Content-Security-Policy | grep -q "stub" && bad "$label: backend CSP leaked" || ok "$label: CSP is ours"
}

test_container() {
  IMG="$1"; WORK="$(mktemp -d "${TMPDIR:-/tmp}/casino-t.XXXXXX")"; NET="casino-t-$$"; trap cleanup EXIT
  docker network create "$NET" >/dev/null
  local me="https://web-uat.onrender.com" host="stub-uat.onrender.com" r
  # --- image facts
  check "image: non-root user 101" test "$(docker image inspect -f '{{.Config.User}}' "$IMG")" = 101
  check "image: exposes only 8080" test "$(docker image inspect -f '{{json .Config.ExposedPorts}}' "$IMG")" = '{"8080/tcp":{}}'
  check "image: OCI revision and source labels" bash -c "docker image inspect -f '{{index .Config.Labels \"org.opencontainers.image.revision\"}} {{index .Config.Labels \"org.opencontainers.image.source\"}}' '$IMG' | grep -qE '^[A-Za-z0-9._-]+ https://github.com/'"
  check "image: CA bundle exists and is non-empty" docker run --rm --entrypoint sh "$IMG" -c 'test -s /etc/ssl/certs/ca-certificates.crt'
  check "image: no sourcemaps" docker run --rm --entrypoint sh "$IMG" -c 'test -z "$(find /usr/share/nginx/html -name "*.map")"'
  check "image: web root has no index.html" docker run --rm --entrypoint sh "$IMG" -c '! test -e /usr/share/nginx/html/index.html'
  check "image: guard is executable and root-owned" docker run --rm --entrypoint sh "$IMG" -c 'test -x /docker-entrypoint.d/05-casino-guard.sh && test "$(stat -c %u /docker-entrypoint.d/05-casino-guard.sh)" = 0'
  check "image: no key material or tokens" docker run --rm --entrypoint sh "$IMG" -c '! grep -rIlE "BEGIN [A-Z ]*PRIVATE KEY|ghp_[A-Za-z0-9]{20}|AKIA[0-9A-Z]{16}" /usr/share/nginx/html /etc/nginx /opt/casino /docker-entrypoint.d'
  check "image: build-info is git sha and run id only" bash -c "docker run --rm --entrypoint cat '$IMG' /usr/share/nginx/html/build-info.json | grep -qE '^\{\"gitSha\":\"[A-Za-z0-9._-]+\",\"releaseRunId\":\"[A-Za-z0-9._-]+\"\}\$'"
  # --- fail closed: bad config exits non-zero and nginx never listens (N1)
  local n=0 spec
  while IFS= read -r spec; do
    n=$((n + 1))
    local out rc=0
    out="$(docker run --rm --name "casino-bad-$$-$n" --label "casino-test=$$" "${RUNFLAGS[@]}" -e BACKEND_HOST=$host -e CASINO_ALLOWED_ORIGIN=$me $spec "$IMG" 2>&1)" || rc=$?
    if [ "$rc" != 0 ] && grep -q 'casino-guard: ERROR' <<<"$out" && ! grep -q 'start worker process' <<<"$out"; then ok "fail-closed: $spec"; else bad "fail-closed: $spec (rc=$rc)"; fi
  done <<'SPECS'
-e BACKEND_HOST=evil.com
-e BACKEND_HOST=-a.onrender.com
-e BACKEND_HOST=a-.onrender.com
-e BACKEND_HOST=a.onrender.com.evil.com
-e BACKEND_HOST=
-e CASINO_ENVIRONMENT=prod
-e CASINO_ENVIRONMENT=UAT
-e CASINO_ALLOWED_ORIGIN=http://x.onrender.com
-e NGINX_ENVSUBST_FILTER=^.*$
SPECS
  # --- stub backend: the pinned nginx itself, TLS cert for the allowlisted-looking host
  STUBBASE="$(sed -n 's/^FROM \(nginx[^ ]*\).*/\1/p' "$FE/Dockerfile" | head -1)"
  openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj "/CN=casino-test-ca" -keyout "$WORK/ca.key" -out "$WORK/ca.pem" >/dev/null 2>&1
  openssl req -newkey rsa:2048 -nodes -subj "/CN=$host" -keyout "$WORK/s.key" -out "$WORK/s.csr" >/dev/null 2>&1
  printf 'subjectAltName=DNS:%s\n' "$host" > "$WORK/san.ext"
  openssl x509 -req -in "$WORK/s.csr" -CA "$WORK/ca.pem" -CAkey "$WORK/ca.key" -CAcreateserial -days 1 -extfile "$WORK/san.ext" -out "$WORK/s.crt" >/dev/null 2>&1
  cat > "$WORK/stub.conf" <<'CONF'
server {
  listen 443 ssl;
  ssl_certificate /certs/s.crt;
  ssl_certificate_key /certs/s.key;
  location / {
    add_header X-Stub-Seen "xff=[$http_x_forwarded_for] xri=[$http_x_real_ip] host=[$host] origin=[$http_origin]" always;
    add_header Cache-Control "no-store" always;
    add_header Content-Security-Policy "stub" always;
    add_header Server "stub" always;
    return 200 "stub\n";
  }
}
CONF
  chmod 0644 "$WORK"/*; chmod 0755 "$WORK"
  docker run -d --name "casino-stub-$$" --label "casino-test=$$" --network "$NET" --network-alias "$host" \
    -v "$WORK/stub.conf:/etc/nginx/conf.d/default.conf:ro" -v "$WORK:/certs:ro" "$STUBBASE" >/dev/null
  sleep 2
  local ca=(-v "$WORK/ca.pem:/etc/ssl/certs/ca-certificates.crt:ro")
  # --- marker on, SPA fallback, headers, proxy, XFF (trust store replaced by the test CA)
  fe_start casino-on-$$ -e BACKEND_HOST=$host -e CASINO_ALLOWED_ORIGIN=$me -e CASINO_ENVIRONMENT=uat "${ca[@]}" || { bad "start marker-on container"; return; }
  local p; for p in / /index.html /lobby /lobby/deep/link; do
    r="$(req "http://127.0.0.1:$PORT$p")"
    [ "$(grep -oF 'content="uat" />' <<<"$r" | wc -l | tr -d ' ')" = 1 ] && ok "marker on: $p serves uat once" || bad "marker on: $p"
    assert_headers "GET $p" "$r"
    hdr_val "$r" Cache-Control | grep -q '^no-cache$' && ok "GET $p: no-cache" || bad "GET $p cache-control"
  done
  check "marker on: runtime copy differs only in the marker line" test "$(docker exec casino-on-$$ sh -c 'diff /opt/casino/index.html /tmp/casino-web/index.html | grep -c "^>"')" = 1
  check "no inline script in the served index.html" bash -c "! curl -fsS http://127.0.0.1:$PORT/ | grep -E '<script[^>]*>' | grep -vqE '<script [^>]*src='"
  r="$(req "http://127.0.0.1:$PORT/assets/nope.js")"
  grep -q ' 404 ' <<<"$(head -1 <<<"$r")" && ok "404 status" || bad "404 status"; assert_headers "404" "$r"
  local asset; asset="$(curl -fsS "http://127.0.0.1:$PORT/" | grep -oE '/assets/[^"]+\.js' | head -1)"
  r="$(req "http://127.0.0.1:$PORT$asset")"
  hdr_val "$r" Cache-Control | grep -q 'immutable' && ok "assets: immutable" || bad "assets cache-control"; assert_headers "asset" "$r"
  r="$(req "http://127.0.0.1:$PORT/build-info.json")"; assert_headers "build-info" "$r"
  r="$(req "http://127.0.0.1:$PORT/v1/ping" -H 'X-Forwarded-For: 6.6.6.6' -H 'X-Real-IP: 7.7.7.7' -H "Origin: $me")"
  head -1 <<<"$r" | grep -q ' 200 ' && ok "proxy: 200 from the stub over verified TLS" || bad "proxy 200"
  assert_headers "proxy /v1/" "$r"
  grep -q "xff=\[\] xri=\[\] host=\[$host\] origin=\[$me\]" <<<"$r" && ok "proxy: forged XFF and X-Real-IP dropped, Host is the backend host, exact Origin forwarded" || bad "proxy forwarding: $(hdr_val "$r" X-Stub-Seen)"
  hdr_val "$r" Cache-Control | grep -q '^no-store$' && ok "proxy: backend Cache-Control passes through" || bad "proxy cache-control stripped"
  r="$(req "http://127.0.0.1:$PORT/v1/ping" -H 'Origin: https://evil.example')"
  head -1 <<<"$r" | grep -q ' 403 ' && ! grep -q 'X-Stub-Seen' <<<"$r" && ok "foreign Origin refused at the edge" || bad "foreign Origin"
  r="$(req "http://127.0.0.1:$PORT/healthz")"
  grep -q 'X-Stub-Seen' <<<"$r" && bad "healthz reached the backend" || ok "healthz is local and never proxied"; assert_headers "healthz" "$r"
  check "oversized /v1/ body is refused" bash -c "head -c 20000 /dev/zero | curl -s -o /dev/null -w '%{http_code}' -X POST --data-binary @- http://127.0.0.1:$PORT/v1/x | grep -q 413"
  local cfg; cfg="$(docker exec casino-on-$$ nginx -T 2>/dev/null)"
  grep -qE '^\s*resolver [0-9\[]' <<<"$cfg" && ok "resolver rendered with an address" || bad "resolver not rendered"
  grep -q '\${' <<<"$(docker exec casino-on-$$ cat /tmp/casino-nginx/casino.conf)" && bad "unreplaced \${} in rendered config" || ok "rendered config fully substituted"
  ! docker logs casino-on-$$ 2>&1 | grep -qE "$host|$me|PATH=" && ok "logs contain no hostnames, origins or env dumps" || bad "logs leak config"
  # --- marker off (unset), read-only flags already applied
  fe_start casino-off-$$ -e BACKEND_HOST=$host -e CASINO_ALLOWED_ORIGIN=$me "${ca[@]}" || { bad "start marker-off container"; return; }
  for p in / /lobby; do
    r="$(req "http://127.0.0.1:$PORT$p")"
    grep -qF '<meta name="casino-environment" content="" />' <<<"$r" && ! grep -q 'content="uat"' <<<"$r" && ok "marker off: $p keeps the empty marker" || bad "marker off: $p"
  done
  check "marker off: runtime copy identical to the built one" docker exec casino-off-$$ cmp /opt/casino/index.html /tmp/casino-web/index.html
  # --- 502 through the real error_page location (unresolvable host) and TLS verification (system CA bundle)
  fe_start casino-502-$$ -e BACKEND_HOST=$host -e CASINO_ALLOWED_ORIGIN=$me || { bad "start system-CA container"; return; }
  r="$(req "http://127.0.0.1:$PORT/v1/ping")"
  head -1 <<<"$r" | grep -q ' 502 ' && grep -q 'Upstream unavailable' <<<"$r" && ok "502 via error_page when the certificate is not trusted (verify on)" || bad "verify-on / 502"
  assert_headers "502" "$r"
  printf '\n%s passed, %s failed\n' "$PASS" "$FAILS"
}

case "${1:-}" in
  static) test_static ;;
  guard) test_guard ;;
  container) [ -n "${2:-}" ] || { echo "usage: $0 container IMAGE" >&2; exit 2; }; test_container "$2" ;;
  *) echo "usage: $0 static | guard | container IMAGE" >&2; exit 2 ;;
esac
[ "$1" = container ] || printf '\n%s passed, %s failed\n' "$PASS" "$FAILS"
[ "$FAILS" -eq 0 ]
