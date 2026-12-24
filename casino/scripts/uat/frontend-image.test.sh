#!/usr/bin/env bash
# Tests for the casino frontend image (ai-task-board#269/#270).
#   frontend-image.test.sh static            config assertions on the repo files (no docker)
#   frontend-image.test.sh guard             05-casino-guard.sh and 25-casino-verify.sh logic in a temp dir (no docker)
#   frontend-image.test.sh container IMAGE   container-level tests (needs docker, openssl, curl)
# Runs in CI in the frontend-image job of .github/workflows/casino-ci.yml (static, guard, then container).
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FE="$(cd "$HERE/../../frontend" && pwd)"
TPL="$FE/nginx/casino.conf.template"
SNIP="$FE/nginx/security-headers.conf"
FPROXY="$FE/nginx/football-proxy.conf"
GUARD="$FE/nginx/05-casino-guard.sh"
VERIFY="$FE/nginx/25-casino-verify.sh"
# Owner decision pending: the Origin rule is built for ALL methods. If the owner narrows it to
# unsafe methods, flip these two values (foreign Origin on GET/HEAD/OPTIONS then reaches the stub).
FOREIGN_SAFE_STATUS=403
FOREIGN_SAFE_REACHED=no
FILTER='^(BACKEND_HOST|FOOTBALL_BACKEND_HOST|CASINO_ALLOWED_ORIGIN|NGINX_LOCAL_RESOLVERS)$'
PASS=0
FAILS=0
ok() { PASS=$((PASS + 1)); printf 'ok   %s\n' "$1"; }
bad() { FAILS=$((FAILS + 1)); printf 'FAIL %s\n' "$1" >&2; }
check() { local name="$1"; shift; if "$@" >/dev/null 2>&1; then ok "$name"; else bad "$name"; fi; }
refute() { local name="$1"; shift; if "$@" >/dev/null 2>&1; then bad "$name"; else ok "$name"; fi; }
has() { grep -Eq -- "$1" "$2"; }
fails_with() { # name, message pattern, command...: must exit non-zero AND print the specific message (no vacuous pass)
  local name="$1" pat="$2" out; shift 2
  if out="$("$@" 2>&1)"; then bad "$name (unexpectedly passed)"; elif grep -q -- "$pat" <<<"$out"; then ok "$name"; else bad "$name (failed without: $pat)"; fi
}
# Tripwire (owner request): the test-only flag must never reach a deploy configuration file. Scans
# yaml/yml/json/toml, *.env*, Procfile, *.conf, *.template, *.sh and every Dockerfile (non-comment lines) under ROOT.
# Exempt: the test directory casino/scripts/uat, a docker-entrypoint.d directory, and the two guard scripts themselves
# (casino/frontend/nginx/05-casino-guard.sh and 25-casino-verify.sh). .github is scanned (it holds no flag).
# Returns 0 if a leak is found (the leaking files go to stderr).
leak_scan() {
  local root="$1" f hits="" body
  while IFS= read -r f; do
    if [[ "$f" == */Dockerfile* ]]; then body="$(grep -v '^[[:space:]]*#' "$f" || true)"; else body="$(cat "$f")"; fi
    if grep -q 'CASINO_GUARD_TEST' <<<"$body"; then hits="$hits$f"$'\n'; fi
  done < <(scan_files "$root")
  [ -z "$hits" ] || { printf '%s' "$hits" >&2; return 0; }
  return 1
}
scan_files() {
  find "$1" \( -name node_modules -o -name .git -o -name dist -o -name build -o -name .gradle \) -prune -o -type f \
    \( -name '*.yaml' -o -name '*.yml' -o -name '*.json' -o -name '*.toml' -o -name '*.env*' -o -name Procfile -o -name 'Dockerfile*' \
       -o -name '*.conf' -o -name '*.template' -o -name '*.sh' \) -print \
    | grep -vE '/casino/scripts/uat/|/docker-entrypoint\.d/|/casino/frontend/nginx/(05-casino-guard|25-casino-verify)\.sh$' || true
}
# A log capture is clean only if it is non-empty and matches no leak pattern (capture first: no pipe, so no SIGPIPE under pipefail).
log_clean() { local text="$1" pat="$2"; [ -n "$text" ] && ! grep -qE "$pat" <<<"$text"; }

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
  local BE="$FE/../backend"
  check "backend Dockerfile: exactly 2 external FROMs, both pinned image:tag@sha256" bash -c "[ \"\$(grep -cE '^FROM ' '$BE/Dockerfile')\" = 4 ] && [ \"\$(grep -cE '^FROM [a-z0-9./-]+:[A-Za-z0-9._-]+@sha256:[0-9a-f]{64} AS ' '$BE/Dockerfile')\" = 2 ]"
  check "backend gradle wrapper: distributionSha256Sum is set" has '^distributionSha256Sum=[0-9a-f]{64}$' "$BE/gradle/wrapper/gradle-wrapper.properties"
  check "Dockerfile: guard COPY --chmod=0555 under 05-" has 'COPY --chmod=0555 nginx/05-casino-guard.sh /docker-entrypoint.d/05-casino-guard.sh' "$FE/Dockerfile"
  check "Dockerfile: filter equals the exact variable list" has 'NGINX_ENVSUBST_FILTER="\^\(BACKEND_HOST\|FOOTBALL_BACKEND_HOST\|CASINO_ALLOWED_ORIGIN\|NGINX_LOCAL_RESOLVERS\)\\\$"' "$FE/Dockerfile"
  check "Dockerfile: football host defaults empty so the shared image starts in every environment" has '^[[:space:]]*FOOTBALL_BACKEND_HOST="" \\$' "$FE/Dockerfile"
  check "Dockerfile: football proxy snippet copied 0444 into snippets" has 'COPY --chmod=0444 nginx/football-proxy\.conf /etc/nginx/snippets/football-proxy\.conf' "$FE/Dockerfile"
  check "Dockerfile: non-root user and port 8080" bash -c "grep -q '^USER 101' '$FE/Dockerfile' && grep -q '^EXPOSE 8080' '$FE/Dockerfile'"
  check "Dockerfile: OCI revision and source labels" bash -c "grep -q 'org.opencontainers.image.revision' '$FE/Dockerfile' && grep -q 'org.opencontainers.image.source' '$FE/Dockerfile'"
  check "guard has set -eu" has '^set -eu$' "$GUARD"
  check "verify has set -eu" has '^set -eu$' "$VERIFY"
  check "Dockerfile: verify COPY --chmod=0555 under 25-" has 'COPY --chmod=0555 nginx/25-casino-verify.sh /docker-entrypoint.d/25-casino-verify.sh' "$FE/Dockerfile"
  refute "assets Cache-Control has no always (a 404 is never cached)" has 'immutable" always' "$TPL"
  refute "log_format never uses \$request_uri or \$uri" bash -c "grep -E '^[[:space:]]*log_format' '$FE/nginx/nginx.conf' | grep -qE 'request_uri|\\\$uri'"
  check "log_format logs the query-free path variable" bash -c "grep -E '^[[:space:]]*log_format' '$FE/nginx/nginx.conf' | grep -qF '\$request_method \$casino_log_path'"
  check "casino_log_path map cuts the query string off \$request_uri" has 'map \$request_uri \$casino_log_path \{ "~\^\(\?<casino_req_path>\[\^\?\]\*\)" \$casino_req_path; \}' "$FE/nginx/nginx.conf"
  local fh
  for fh in X-Forwarded-Port X-Forwarded-Prefix X-Forwarded-Ssl X-Forwarded-Host X-Forwarded-Proto X-Forwarded-Server X-Forwarded-By X-Forwarded-User Forwarded By X-Original-URL X-Original-URI X-Original-Host X-Original-Proto X-Original-For X-Original-Remote-Addr; do check "/v1/ clears $fh" has "proxy_set_header $fh \"\";" "$TPL"; done
  refute "/v1/ keeps cookies and Set-Cookie for auth refresh" has 'proxy_hide_header +Set-Cookie' "$TPL"
  check "guard pins the template dir and suffix" bash -c "grep -q 'NGINX_ENVSUBST_TEMPLATE_DIR' '$GUARD' && grep -q 'NGINX_ENVSUBST_TEMPLATE_SUFFIX' '$GUARD'"
  check "guard removes a stale rendered casino.conf" has 'rm -f "\$CONF_DIR/casino.conf"' "$GUARD"
  check "Dockerfile: marker count is whitespace-trimmed" has "dist/index.html \| wc -l \| tr -d ' '" "$FE/Dockerfile"
  local lt; lt="$(mktemp -d "${TMPDIR:-/tmp}/casino-t.XXXXXX")"
  mkdir -p "$lt/casino/scripts/uat" "$lt/casino/frontend"
  printf 'env:\n  CASINO_GUARD_TEST: 1\n' > "$lt/render.yaml"
  check "tripwire detects the flag in a yaml deploy file" leak_scan "$lt"
  rm -f "$lt/render.yaml"; printf 'ENV CASINO_GUARD_TEST=1\n' > "$lt/casino/frontend/Dockerfile"
  check "tripwire detects the flag in a Dockerfile" leak_scan "$lt"
  rm -f "$lt/casino/frontend/Dockerfile"
  local ext
  for ext in a.toml a.env a.env.example a.conf a.template a.sh .github/workflows/w.yml; do
    mkdir -p "$lt/$(dirname "$ext")"; printf 'X=CASINO_GUARD_TEST\n' > "$lt/$ext"
    check "tripwire detects the flag in $ext" leak_scan "$lt"
    rm -f "$lt/$ext"
  done
  printf 'CASINO_GUARD_TEST=1\n' > "$lt/casino/scripts/uat/x.yaml"
  refute "tripwire exempts casino/scripts/uat" leak_scan "$lt"
  printf 'CASINO_GUARD_TEST=1\n' > "$lt/casino/scripts/uat/y.sh"
  refute "tripwire exempts shell scripts under casino/scripts/uat" leak_scan "$lt"
  mkdir -p "$lt/casino/frontend/nginx"; printf 'CASINO_GUARD_TEST=1\n' > "$lt/casino/frontend/nginx/05-casino-guard.sh"
  refute "tripwire exempts the guard script itself" leak_scan "$lt"
  printf 'CASINO_GUARD_TEST=1\n' > "$lt/casino/frontend/nginx/casino.conf.template"
  check "tripwire does not exempt other nginx files" leak_scan "$lt"
  rm -rf "$lt"
  refute "CASINO_GUARD_TEST appears in no deploy configuration file or Dockerfile (tripwire)" leak_scan "$FE/../.."
  local nscan pat t; nscan="$(scan_files "$FE/../.." | wc -l | tr -d ' ')"
  [ "$nscan" -gt 0 ] && ok "tripwire scanned $nscan files (non-empty scan set)" || bad "tripwire scan set is empty"
  for pat in toml env conf template sh; do
    t="$(scan_files "$FE/../.." | grep -cE "\\.$pat\$|\\.$pat\\." || true)"
    printf 'info tripwire scanned %s files of type %s\n' "$t" "$pat"
  done
  check "log check passes a clean non-empty log" log_clean "listening on 8080" 'a.onrender.com|PATH='
  refute "log check fails when a leak line is injected" log_clean $'listening\nupstream a.onrender.com refused' 'a.onrender.com|PATH='
  refute "log check fails on an empty capture" log_clean "" 'a.onrender.com|PATH='
  # Every COPY destination directory must be created with an explicit mkdir -m 0755 or already exist in the base image.
  local cd base_dirs=" /etc/nginx /usr/share/nginx/html /docker-entrypoint.d " cdirs req
  cdirs="$(sed -n 's/^COPY .*[[:space:]]\(\/[^[:space:]]*\)$/\1/p' "$FE/Dockerfile" | awk '/\/$/ { sub(/\/$/, ""); print; next } { sub(/\/[^\/]*$/, ""); print }' | LC_ALL=C sort -u | grep -v '^$' || true)"
  for req in /opt/casino /etc/nginx/templates /etc/nginx/snippets; do
    grep -qxF "$req" <<<"$cdirs" && ok "Dockerfile: COPY destination set contains $req" || bad "Dockerfile: COPY destination set lacks $req (extraction failed or Dockerfile changed)"
  done
  while IFS= read -r cd; do
    case "$base_dirs" in *" $cd "*) ok "Dockerfile: COPY dir $cd exists in the base image" ;;
      *) grep -qE "^RUN mkdir -p -m 0755( .*)? $cd( |\$)" "$FE/Dockerfile" && ok "Dockerfile: COPY dir $cd is created with mkdir -m 0755" || bad "Dockerfile: COPY dir $cd is neither in the base image nor created with mkdir -p -m 0755" ;;
    esac
  done <<<"$cdirs"
  [ "$(grep -c '^COPY --from=build /out/web/ /usr/share/nginx/html/' "$FE/Dockerfile")" = 1 ] && ok "Dockerfile: web root COPY target is the base-image directory" || bad "Dockerfile: web root COPY changed"
  check "Dockerfile: dist copied with dotfiles" has 'cp -a dist/\. /out/web/' "$FE/Dockerfile"
  local i
  for i in '\.env\*' '\.git' 'Dockerfile' 'test-results' 'playwright-report'; do check ".dockerignore has $i" has "^$i\$" "$FE/.dockerignore"; done
  refute ".dockerignore must not exclude nginx (COPY needs it)" has '^nginx' "$FE/.dockerignore"
  for i in 'proxy_connect_timeout 5s;' 'proxy_read_timeout 120s;' 'proxy_next_upstream_tries 2;' 'proxy_next_upstream_timeout 130s;'; do check "template has: $i" has "$i" "$TPL"; done
  for i in 'client_header_timeout 10s;' 'client_body_timeout 10s;' 'send_timeout 30s;'; do check "nginx.conf has: $i" has "$i" "$FE/nginx/nginx.conf"; done
  # --- Football same-origin proxy and internal edge deny (ai-task-board#439, #435; ADR-008 s2/s5)
  check "template sets the football backend host from FOOTBALL_BACKEND_HOST" has '^[[:space:]]*set \$football_backend_host "\$\{FOOTBALL_BACKEND_HOST\}";$' "$TPL"
  check "template has exact /v1/matches location" has '^[[:space:]]*location = /v1/matches \{' "$TPL"
  check "template has exact /v1/bets location" has '^[[:space:]]*location = /v1/bets \{' "$TPL"
  check "template has ^~ /v1/bets/ prefix location" has '^[[:space:]]*location \^~ /v1/bets/ \{' "$TPL"
  refute "template has no /v1/matches/ prefix (Engine paths stay on /v1/)" has '^[[:space:]]*location [^ ]*[[:space:]]*/v1/matches/' "$TPL"
  refute "template never proxies /v1/matches/active to football" has 'proxy_pass [^;]*football[^;]*/v1/matches' "$TPL"
  [ "$(grep -cF 'include /etc/nginx/snippets/football-proxy.conf;' "$TPL")" = 3 ] && ok "template includes the football proxy in exactly the three football locations" || bad "football snippet include count is not 3"
  local floc
  for floc in '/v1/matches' '/v1/bets' '/v1/bets/'; do
    awk -v pat="$floc" '
      $0 ~ "^[[:space:]]*location " && index($0, pat) { inloc=1; body=""; next }
      inloc && /^[[:space:]]*}[[:space:]]*$/ { if (body ~ /football-proxy\.conf/ && body ~ /security-headers\.conf/) found=1; inloc=0 }
      inloc { body = body $0 "\n" }
      END { exit (found ? 0 : 1) }' "$TPL" \
      && ok "location $floc includes football-proxy and security-headers" || bad "location $floc is missing an include"
  done
  local fd
  for fd in 'if \(\$casino_origin_ok = 0\) \{ return 403; \}' 'if \(\$football_backend_host != "football-uat-sportsbook\.onrender\.com"\) \{ return 502; \}' 'client_max_body_size 16k;' 'set \$football_upstream https://\$football_backend_host;' 'proxy_pass \$football_upstream;' 'proxy_set_header Host \$football_backend_host;' 'proxy_set_header Cookie "";' 'proxy_ssl_verify on;' 'proxy_ssl_verify_depth 3;' 'proxy_ssl_name \$football_backend_host;' 'proxy_ssl_server_name on;' 'proxy_ssl_trusted_certificate /etc/ssl/certs/ca-certificates.crt;' 'proxy_ssl_protocols TLSv1.2 TLSv1.3;' 'proxy_read_timeout 120s;' 'proxy_next_upstream_timeout 130s;' 'proxy_set_header X-Forwarded-For "";' 'proxy_set_header X-Real-IP "";' 'proxy_set_header Forwarded "";' 'proxy_set_header X-Forwarded-Host "";' 'proxy_set_header X-Forwarded-Proto "";' 'proxy_set_header X-Forwarded-Port "";' 'proxy_set_header X-Forwarded-Prefix "";' 'proxy_set_header X-Forwarded-Ssl "";' 'proxy_set_header X-Forwarded-Server "";' 'proxy_set_header X-Forwarded-By "";' 'proxy_set_header X-Forwarded-User "";' 'proxy_set_header By "";' 'proxy_set_header X-Original-URL "";' 'proxy_set_header X-Original-URI "";' 'proxy_set_header X-Original-Host "";' 'proxy_set_header X-Original-Proto "";' 'proxy_set_header X-Original-For "";' 'proxy_set_header X-Original-Remote-Addr "";' 'proxy_hide_header Content-Security-Policy;' 'proxy_hide_header Strict-Transport-Security;' 'proxy_hide_header X-Content-Type-Options;' 'proxy_hide_header Referrer-Policy;' 'proxy_hide_header Cross-Origin-Opener-Policy;' 'proxy_hide_header Permissions-Policy;' 'proxy_hide_header X-Robots-Tag;' 'proxy_hide_header Set-Cookie;'; do
    check "football proxy has: $fd" has "$fd" "$FPROXY"
  done
  refute "football proxy never hides backend Cache-Control" has 'proxy_hide_header +Cache-Control' "$FPROXY"
  refute "football proxy keeps Authorization forwardable" has 'proxy_set_header Authorization' "$FPROXY"
  refute "football proxy keeps Idempotency-Key forwardable" has 'proxy_set_header Idempotency-Key' "$FPROXY"
  refute "football proxy_pass has no URI part" has 'proxy_pass [^;]*\$[a-z_]+/' "$FPROXY"
  refute "football proxy has no proxy_cache" has 'proxy_cache ' "$FPROXY"
  refute "football proxy adds no CORS header" has 'add_header[[:space:]]+Access-Control' "$FPROXY"
  refute "template/snippet add no CORS header" bash -c "grep -E 'add_header[[:space:]]+Access-Control' '$TPL' '$SNIP' '$FPROXY'"
  check "template has exact /v1/internal deny returning 404" bash -c "awk '/^[[:space:]]*location = \\/v1\\/internal \\{/{f=1;next} f&&/^[[:space:]]*}/{exit} f{print}' '$TPL' | grep -q 'return 404;'"
  check "template has ^~ /v1/internal/ deny returning 404" bash -c "awk '/^[[:space:]]*location \\^~ \\/v1\\/internal\\/ \\{/{f=1;next} f&&/^[[:space:]]*}/{exit} f{print}' '$TPL' | grep -q 'return 404;'"
  check "template rejects path parameters on the normalized URI at server level" has 'if \(\$uri ~\* ";|%\(25\)\*3b"\) \{ return 404; \}' "$TPL"
  local pl fl
  pl="$(grep -nF 'if ($uri ~* ";|%(25)*3b") { return 404; }' "$TPL" | head -1 | cut -d: -f1)"
  fl="$(grep -nE '^[[:space:]]*location ' "$TPL" | head -1 | cut -d: -f1)"
  [ -n "$pl" ] && [ -n "$fl" ] && [ "$pl" -lt "$fl" ] && ok "path-parameter rejection appears before the first location" || bad "path-parameter rejection is not server-level before locations"
  check "template comments no longer claim service-JWT protects the direct path" bash -c "! grep -q 'service-JWT authentication' '$TPL'"
  check "README documents internal services disabled/deny-all initially" has 'internal-services\.enabled=false' "$FE/nginx/README.md"
  check "README documents empty football host is allowed in every environment" has 'optional in every environment' "$FE/nginx/README.md"
  check "README documents the exact pinned Sportsbook host" has 'football-uat-sportsbook\.onrender\.com' "$FE/nginx/README.md"
  check "README documents wrong non-empty host fails closed at startup" has 'fails closed at container start' "$FE/nginx/README.md"
  check "guard rejects any non-pinned non-empty FOOTBALL_BACKEND_HOST" has 'FOOTBALL_BACKEND_HOST is not the pinned Football Sportsbook host' "$GUARD"
  check "guard pins the exact Sportsbook host value" has 'football-uat-sportsbook\.onrender\.com' "$GUARD"
  refute "guard no longer requires FOOTBALL_BACKEND_HOST in uat" has 'FOOTBALL_BACKEND_HOST is required when CASINO_ENVIRONMENT is uat' "$GUARD"
  check "verify pins the exact football host or empty" has 'football-uat-sportsbook\\\.onrender\\\.com' "$VERIFY"
  refute "verify no longer conditions on CASINO_ENVIRONMENT" has 'CASINO_ENVIRONMENT' "$VERIFY"
}

guard_run() { # env assignments as args; returns the guard exit code
  local t="$1"; shift
  env -i PATH="$PATH" CASINO_GUARD_TEST=1 NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1 CASINO_INDEX_SRC="$t/index.html" CASINO_RUNTIME_DIR="$t/web" NGINX_ENVSUBST_OUTPUT_DIR="$t/conf" CASINO_NGINX_TMP="$t/tmp" \
    NGINX_ENVSUBST_FILTER="$FILTER" BACKEND_HOST=api-uat.onrender.com CASINO_ALLOWED_ORIGIN=https://web-uat.onrender.com "$@" sh "$GUARD" >"$t/out" 2>&1
}

test_guard() {
  local t m='<meta name="casino-environment" content="" />'
  t="$(mktemp -d "${TMPDIR:-/tmp}/casino-t.XXXXXX")"; trap 'rm -rf "$t"' RETURN
  printf '<html>\n<head>\n%s\n<title>x</title>\n</head>\n</html>\n' "$m" > "$t/index.html"
  check "guard: empty marker passes and copies verbatim" guard_run "$t"
  check "guard: empty copy identical" cmp "$t/index.html" "$t/web/index.html"
  check "guard: uat passes" guard_run "$t" CASINO_ENVIRONMENT=uat FOOTBALL_BACKEND_HOST=football-uat-sportsbook.onrender.com
  check "guard: uat copy has marker once" test "$(grep -oF 'content="uat" />' "$t/web/index.html" | wc -l | tr -d ' ')" = 1
  check "guard: uat copy differs only in the marker line" bash -c "sed 's|content=\"uat\" />|content=\"\" />|' '$t/web/index.html' | cmp -s - '$t/index.html'"
  check "guard: no scratch files left behind" bash -c "! ls '$t/web' | grep -qE 'tmp|verify'"
  chmod 0444 "$t/web/index.html"; : > "$t/web/index.html.tmp"; chmod 0444 "$t/web/index.html.tmp"
  check "guard: a stale read-only index.html.tmp does not break a restart" guard_run "$t" CASINO_ENVIRONMENT=uat FOOTBALL_BACKEND_HOST=football-uat-sportsbook.onrender.com
  check "guard: logs only the marker value" bash -c "grep -q 'marker=uat' '$t/out' && ! grep -q 'onrender' '$t/out'"
  local v
  for v in "" evil.com -a.onrender.com a-.onrender.com a.onrender.com.evil.com A.onrender.com 'a.onrender.com;x' $'a.onrender.com\nb.onrender.com' a.b.onrender.com ' a.onrender.com'; do
    refute "guard: rejects BACKEND_HOST=$(printf %q "$v")" guard_run "$t" "BACKEND_HOST=$v"
  done
  check "guard: accepts single-char label" guard_run "$t" BACKEND_HOST=a.onrender.com
  for v in prod UAT " uat" "uat " $'uat\nuat'; do refute "guard: rejects CASINO_ENVIRONMENT=$(printf %q "$v")" guard_run "$t" "CASINO_ENVIRONMENT=$v"; done
  local fb='football-uat-sportsbook.onrender.com'
  check "guard: uat passes with the pinned FOOTBALL_BACKEND_HOST" guard_run "$t" CASINO_ENVIRONMENT=uat "FOOTBALL_BACKEND_HOST=$fb"
  check "guard: non-UAT passes with the pinned FOOTBALL_BACKEND_HOST" guard_run "$t" "FOOTBALL_BACKEND_HOST=$fb"
  check "guard: uat allows empty FOOTBALL_BACKEND_HOST (route-level 502)" guard_run "$t" CASINO_ENVIRONMENT=uat
  check "guard: uat allows explicitly empty FOOTBALL_BACKEND_HOST" guard_run "$t" CASINO_ENVIRONMENT=uat FOOTBALL_BACKEND_HOST=
  check "guard: non-UAT allows empty FOOTBALL_BACKEND_HOST" guard_run "$t" FOOTBALL_BACKEND_HOST=
  for v in evil.com -a.onrender.com a-.onrender.com a.onrender.com a.onrender.com.evil.com A.onrender.com football-uat-engine.onrender.com football-uat-sportsbook.onrender.com.evil.com football-uat-sportsbook.onrender.com. 'football-uat-sportsbook.onrender.com;x' 'football-uat-sportsbook.onrender.com:443' https://football-uat-sportsbook.onrender.com $'football-uat-sportsbook.onrender.com\nx' 'football-uat-sportsbook.onrender.com ' ' football-uat-sportsbook.onrender.com' a.b.onrender.com 'a.onrender.com;x' ' a.onrender.com'; do
    refute "guard: rejects unpinned FOOTBALL_BACKEND_HOST=$(printf %q "$v")" guard_run "$t" "FOOTBALL_BACKEND_HOST=$v"
    refute "guard: rejects unpinned FOOTBALL_BACKEND_HOST=$(printf %q "$v") in uat" guard_run "$t" CASINO_ENVIRONMENT=uat "FOOTBALL_BACKEND_HOST=$v"
  done
  refute "guard: rejects another onrender host for Football" guard_run "$t" CASINO_ENVIRONMENT=uat FOOTBALL_BACKEND_HOST=football-uat-engine.onrender.com
  grep -q 'FOOTBALL_BACKEND_HOST is not the pinned Football Sportsbook host' "$t/out" && ok "guard: unpinned football host names the failure" || bad "guard: unpinned football host message"
  ! grep -q 'onrender' "$t/out" && ok "guard: unpinned football host error does not leak the value" || bad "guard: unpinned football host error leaks value"
  for v in "" http://x.onrender.com https://x.onrender.com/path 'https://x";y' https://x.onrender.com/ https://x.onrender.com:443 https://x.onrender.com:8443 'https://x.onrender.com:'; do
    refute "guard: rejects CASINO_ALLOWED_ORIGIN=$(printf %q "$v")" guard_run "$t" "CASINO_ALLOWED_ORIGIN=$v"
  done
  refute "guard: rejects a changed NGINX_ENVSUBST_FILTER" guard_run "$t" 'NGINX_ENVSUBST_FILTER=^.*$'
  for v in 0 "" 10.0.0.1; do refute "guard: rejects NGINX_ENTRYPOINT_LOCAL_RESOLVERS=$v" guard_run "$t" "NGINX_ENTRYPOINT_LOCAL_RESOLVERS=$v"; done
  # Without the test flag the production defaults are enforced: no path overrides at all.
  fails_with "guard: path override without the test flag fails" 'path overrides are not allowed' env -i PATH="$PATH" NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1 CASINO_INDEX_SRC="$t/index.html" NGINX_ENVSUBST_OUTPUT_DIR=/tmp/casino-nginx NGINX_ENVSUBST_FILTER="$FILTER" BACKEND_HOST=a.onrender.com CASINO_ALLOWED_ORIGIN=https://w.onrender.com sh "$GUARD"
  fails_with "guard: changed conf dir without the test flag fails" 'NGINX_ENVSUBST_OUTPUT_DIR was changed' env -i PATH="$PATH" NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1 NGINX_ENVSUBST_OUTPUT_DIR="$t/c" NGINX_ENVSUBST_FILTER="$FILTER" BACKEND_HOST=a.onrender.com CASINO_ALLOWED_ORIGIN=https://w.onrender.com sh "$GUARD"
  refute "guard: a changed template dir fails" guard_run "$t" NGINX_ENVSUBST_TEMPLATE_DIR=/tmp/evil
  refute "guard: a changed template suffix fails" guard_run "$t" NGINX_ENVSUBST_TEMPLATE_SUFFIX=.tpl
  check "guard: the default template dir and suffix pass" guard_run "$t" NGINX_ENVSUBST_TEMPLATE_DIR=/etc/nginx/templates NGINX_ENVSUBST_TEMPLATE_SUFFIX=.template
  mkdir -p "$t/conf"; printf 'stale\n' > "$t/conf/casino.conf"
  check "guard: runs with a stale rendered casino.conf present" guard_run "$t"
  refute "guard: the stale rendered casino.conf is deleted" test -e "$t/conf/casino.conf"
  printf '<html>\n</html>\n' > "$t/index.html"
  refute "guard: marker count 0 fails" guard_run "$t"
  printf '%s\n%s\n' "$m" "$m" > "$t/index.html"
  refute "guard: marker count 2 fails" guard_run "$t"
  printf '%s\n<meta name="casino-environment" content="x" />\n' "$m" > "$t/index.html"
  refute "guard: a second marker element fails" guard_run "$t"
  printf '<meta name="casino-environment" content="x" />\n' > "$t/index.html"
  refute "guard: one element with content=x and no empty marker fails" guard_run "$t"
  grep -q 'empty marker string count is not 1' "$t/out" && ok "guard: that failure names the empty-marker count" || bad "guard: content=x failure reason"
}

test_verify() {
  local t f v
  t="$(mktemp -d "${TMPDIR:-/tmp}/casino-t.XXXXXX")"; trap 'rm -rf "$t"' RETURN; f="$t/casino.conf"
  vrun() { env -i PATH="$PATH" CASINO_GUARD_TEST=1 CASINO_RENDERED_CONF="$f" "$@" sh "$VERIFY"; }
  local tail=$'  set $backend_host "api-uat.onrender.com";\n  set $football_backend_host "football-uat-sportsbook.onrender.com";'
  local tail_empty=$'  set $backend_host "api-uat.onrender.com";\n  set $football_backend_host "";'
  local no_fb='  set $backend_host "api-uat.onrender.com";'
  printf '  resolver 127.0.0.11  valid=30s ipv6=off;\n%s\n' "$tail" > "$f"; check "verify: Docker resolver line accepted" vrun
  printf '  resolver 10.0.0.2 [fd00::2] valid=30s ipv6=off;\n%s\n' "$tail" > "$f"; check "verify: IPv4 and IPv6 resolvers accepted" vrun
  printf '  resolver 127.0.0.11  valid=30s ipv6=off;\n%s\n' "$tail_empty" > "$f"; check "verify: empty football host accepted outside uat" vrun
  printf '  resolver 127.0.0.11  valid=30s ipv6=off;\n%s\n' "$tail" > "$f"; check "verify: uat accepts a valid football host" vrun CASINO_ENVIRONMENT=uat
  for v in 'resolver ${NGINX_LOCAL_RESOLVERS} valid=30s ipv6=off;' 'resolver  valid=30s ipv6=off;' 'resolver 1.1.1.1; evil valid=30s ipv6=off;' \
    'resolver evil.example valid=30s ipv6=off;' 'resolver 1.1.1.1 valid=30s ipv6=off; resolver 2.2.2.2 valid=30s ipv6=off;'; do
    printf '  %s\n%s\n' "$v" "$tail" > "$f"; refute "verify: rejects $v" vrun
  done
  printf '  resolver 1.1.1.1 valid=30s ipv6=off;\n  set $backend_host "${BACKEND_HOST}";\n  set $football_backend_host "football-uat-sportsbook.onrender.com";\n' > "$f"; refute "verify: rejects a leftover \${}" vrun
  printf '  resolver 1.1.1.1 valid=30s ipv6=off;\n  set $backend_host "evil.example";\n  set $football_backend_host "football-uat-sportsbook.onrender.com";\n' > "$f"; refute "verify: rejects a non-onrender backend line" vrun
  printf '  resolver 1.1.1.1 valid=30s ipv6=off;\n%s\n' "$no_fb" > "$f"; refute "verify: rejects a missing football host line" vrun
  printf '  resolver 1.1.1.1 valid=30s ipv6=off;\n%s\n  set $football_backend_host "football-uat-sportsbook.onrender.com";\n' "$tail" > "$f"; refute "verify: rejects a duplicate football host line" vrun
  for v in 'evil.example' 'A.onrender.com' 'a.b.onrender.com' 'a.onrender.com' 'football-uat-engine.onrender.com' 'football-uat-sportsbook.onrender.com.evil.com' 'football-uat-sportsbook.onrender.com.' 'FOOTBALL-UAT-SPORTSBOOK.onrender.com'; do
    printf '  resolver 1.1.1.1 valid=30s ipv6=off;\n  set $backend_host "api-uat.onrender.com";\n  set $football_backend_host "%s";\n' "$v" > "$f"
    refute "verify: rejects unpinned/malformed football host $v" vrun
    refute "verify: rejects unpinned/malformed football host $v in uat" vrun CASINO_ENVIRONMENT=uat
  done
  printf '  resolver 1.1.1.1 valid=30s ipv6=off;\n%s\n' "$tail_empty" > "$f"; check "verify: uat accepts an empty football host" vrun CASINO_ENVIRONMENT=uat
  printf '  resolver 1.1.1.1 valid=30s ipv6=off;\n%s\n' "$no_fb" > "$f"; refute "verify: uat rejects a missing football host line" vrun CASINO_ENVIRONMENT=uat
  : > "$f"; refute "verify: rejects an empty config" vrun
  rm -f "$f"; refute "verify: rejects a missing config" vrun
}

# ---- container tests -------------------------------------------------------------------------
IMG="" NET="" WORK="" PORT="" STUBBASE=""
RUNFLAGS=(--read-only --tmpfs /tmp --tmpfs /var/cache/nginx --cap-drop ALL --security-opt no-new-privileges)
cleanup() { [ -n "$NET" ] && { docker ps -aq --filter "label=casino-test=$$" | xargs -r docker rm -f >/dev/null 2>&1 || true; docker network rm "$NET" >/dev/null 2>&1 || true; }; [ -n "$WORK" ] && rm -rf "$WORK"; return 0; }

fe_start() { # name, then env/docker args; sets PORT; waits for /healthz
  local name="$1"; shift
  docker run -d --name "$name" --label "casino-test=$$" --network "$NET" -p 127.0.0.1::8080 "${RUNFLAGS[@]}" "$@" "$IMG" >/dev/null
  PORT="$(docker port "$name" 8080/tcp | head -1 | sed 's/.*://')"
  wait_health "$PORT" && return 0
  docker logs "$name" >&2 || true; return 1
}
req() { curl -sS -i --max-time 20 "$@" || true; } # prints headers and body (curl errors are visible on stderr)
tmo() { # a wrongly accepted config must fail, not hang: never run unbounded
  if command -v timeout >/dev/null 2>&1; then timeout 40 "$@"
  elif command -v gtimeout >/dev/null 2>&1; then gtimeout 40 "$@"
  else echo "FATAL: neither timeout nor gtimeout found; install coreutils (refusing to run unbounded)" >&2; return 125; fi
}
wait_health() { local i; for i in $(seq 1 40); do curl -fsS --max-time 2 "http://127.0.0.1:$1/healthz" >/dev/null 2>&1 && return 0; sleep 0.5; done; return 1; }
status_of() { head -1 <<<"$1" | cut -d' ' -f2; }
expect() { # label, response, want status, want stub reached (yes or no)
  local got seen=no; got="$(status_of "$2")"
  grep -qi '^X-Stub-Seen:' <<<"$2" && seen=yes
  if [ "$got" = "$3" ] && [ "$seen" = "$4" ]; then ok "$1 (status $3, stub reached: $4)"; else bad "$1: status $got stub reached $seen, wanted $3 and $4"; fi
}
hdr_count() { printf '%s' "$1" | tr -d '\r' | grep -ciE "^$2:" || true; }
hdr_val() { printf '%s' "$1" | tr -d '\r' | grep -iE "^$2:" | sed -n 1p | cut -d' ' -f2-; }

assert_headers() { # label, response
  local label="$1" r="$2" h
  for h in Content-Security-Policy Strict-Transport-Security X-Content-Type-Options Referrer-Policy Cross-Origin-Opener-Policy Permissions-Policy X-Robots-Tag; do
    [ "$(hdr_count "$r" "$h")" = 1 ] && ok "$label: exactly one $h" || bad "$label: $h count is $(hdr_count "$r" "$h")"
  done
  local sv csp; sv="$(hdr_val "$r" Server)"; csp="$(hdr_val "$r" Content-Security-Policy)"
  grep -qE 'nginx/[0-9]' <<<"$sv" && bad "$label: Server leaks version" || ok "$label: no server version"
  grep -q "stub" <<<"$csp" && bad "$label: backend CSP leaked" || ok "$label: CSP is ours"
}
assert_forwarding_cleared() { # label, response: all enumerated forwarding headers must be empty on the wire
  local label="$1" r="$2" seen tags tag missing=""
  seen="$(hdr_val "$r" X-Stub-Seen)"
  for tag in 'xff=[]' 'xri=[]' 'fwd=[]' 'xfh=[]' 'xfp=[]' 'xfport=[]' 'xfprefix=[]' 'xfsl=[]' 'xfs=[]' 'xfby=[]' 'xfu=[]' 'by=[]' 'xou=[]' 'xouri=[]' 'xoh=[]' 'xop=[]' 'xof=[]' 'xora=[]'; do
    grep -qF "$tag" <<<"$seen" || missing="$missing $tag"
  done
  if [ -z "$missing" ] && ! grep -q 'forged' <<<"$seen"; then ok "$label: all enumerated forwarding headers empty on the wire"; else bad "$label: forwarding header leak:$missing seen=[$seen]"; fi
}

test_container() {
  IMG="$1"; WORK="$(mktemp -d "${TMPDIR:-/tmp}/casino-t.XXXXXX")"; NET="casino-t-$$"; trap cleanup EXIT
  docker network create "$NET" >/dev/null
  local me="https://web-uat.onrender.com" host="stub-uat.onrender.com" fhost="football-uat-sportsbook.onrender.com" host2="stub-other.onrender.com" r
  # --- image facts
  check "image: non-root user 101" test "$(docker image inspect -f '{{.Config.User}}' "$IMG")" = 101
  # nginx:alpine declares EXPOSE 80 and a Dockerfile cannot remove an inherited EXPOSE: 8080 must be present and nothing else but 80.
  check "image: exposes 8080 and nothing beyond the inherited 80" bash -c "p=\$(docker image inspect -f '{{range \$k, \$v := .Config.ExposedPorts}}{{\$k}} {{end}}' '$IMG' | tr ' ' '\n' | grep -v '^\$' | LC_ALL=C sort | tr '\n' ' '); case \"\$p\" in '8080/tcp '|'80/tcp 8080/tcp ') exit 0 ;; *) echo \"exposed: \$p\" >&2; exit 1 ;; esac"
  check "image: OCI revision and source labels" bash -c "docker image inspect -f '{{index .Config.Labels \"org.opencontainers.image.revision\"}} {{index .Config.Labels \"org.opencontainers.image.source\"}}' '$IMG' | grep -qE '^[A-Za-z0-9._-]+ https://github.com/'"
  check "image: uid 101 can read the template and snippet" docker run --rm --entrypoint sh "$IMG" -c 'test -r /etc/nginx/templates/casino.conf.template && test -r /etc/nginx/snippets/security-headers.conf && test -r /etc/nginx/snippets/football-proxy.conf && test -r /etc/nginx/nginx.conf && test -x /etc/nginx/templates && test -x /etc/nginx/snippets'
  check "image: CA bundle exists and is non-empty" docker run --rm --entrypoint sh "$IMG" -c 'test -s /etc/ssl/certs/ca-certificates.crt'
  check "image: no sourcemaps" docker run --rm --entrypoint sh "$IMG" -c 'test -z "$(find /usr/share/nginx/html -name "*.map")"'
  check "image: web root has no index.html" docker run --rm --entrypoint sh "$IMG" -c '! test -e /usr/share/nginx/html/index.html'
  check "image: guard and verify are executable and root-owned" docker run --rm --entrypoint sh "$IMG" -c 'for f in 05-casino-guard 25-casino-verify; do test -x /docker-entrypoint.d/$f.sh && test "$(stat -c %u /docker-entrypoint.d/$f.sh)" = 0 || exit 1; done'
  check "image: no key material or tokens" docker run --rm --entrypoint sh "$IMG" -c '! grep -rIlE "BEGIN [A-Z ]*PRIVATE KEY|ghp_[A-Za-z0-9]{20}|AKIA[0-9A-Z]{16}" /usr/share/nginx/html /etc/nginx /opt/casino /docker-entrypoint.d'
  check "image: build-info is git sha and run id only" bash -c "docker run --rm --entrypoint cat '$IMG' /usr/share/nginx/html/build-info.json | grep -qE '^\{\"gitSha\":\"[A-Za-z0-9._-]+\",\"releaseRunId\":\"[A-Za-z0-9._-]+\"\}\$'"
  # --- the guard and verify scripts inside the real image (proves the BusyBox applets: sed, cmp, grep -oF, wc, tr)
  local g=(docker run --rm --entrypoint sh "${RUNFLAGS[@]}" -e CASINO_GUARD_TEST=1 -e CASINO_INDEX_SRC=/opt/casino/index.html -e CASINO_RUNTIME_DIR=/tmp/g/web
    -e NGINX_ENVSUBST_OUTPUT_DIR=/tmp/g/conf -e CASINO_NGINX_TMP=/tmp/g/tmp -e NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1 -e "NGINX_ENVSUBST_FILTER=$FILTER"
    -e CASINO_ALLOWED_ORIGIN=$me)
  local gout; gout="$("${g[@]}" -e BACKEND_HOST=$host -e FOOTBALL_BACKEND_HOST=$fhost -e CASINO_ENVIRONMENT=uat "$IMG" /docker-entrypoint.d/05-casino-guard.sh 2>&1)" && grep -q 'casino-guard: ok marker=uat' <<<"$gout" && ok "in-image guard: uat marker rewrite and byte-compare pass" || bad "in-image guard uat: $gout"
  gout="$("${g[@]}" -e BACKEND_HOST=$host "$IMG" /docker-entrypoint.d/05-casino-guard.sh 2>&1)" && grep -q 'casino-guard: ok marker=empty' <<<"$gout" && ok "in-image guard: empty marker passes" || bad "in-image guard empty: $gout"
  gout="$("${g[@]}" -e BACKEND_HOST=$host -e CASINO_ENVIRONMENT=uat "$IMG" /docker-entrypoint.d/05-casino-guard.sh 2>&1)" && grep -q 'casino-guard: ok marker=uat' <<<"$gout" && ok "in-image guard: uat with empty FOOTBALL_BACKEND_HOST passes (route-level 502)" || bad "in-image guard uat empty football: $gout"
  fails_with "in-image guard: bad BACKEND_HOST is rejected" 'BACKEND_HOST is not an allowed' "${g[@]}" -e BACKEND_HOST=evil.com "$IMG" /docker-entrypoint.d/05-casino-guard.sh
  fails_with "in-image guard: bad CASINO_ENVIRONMENT is rejected" 'CASINO_ENVIRONMENT must be uat or empty' "${g[@]}" -e BACKEND_HOST=$host -e CASINO_ENVIRONMENT=prod "$IMG" /docker-entrypoint.d/05-casino-guard.sh
  fails_with "in-image guard: unpinned FOOTBALL_BACKEND_HOST is rejected" 'FOOTBALL_BACKEND_HOST is not the pinned Football Sportsbook host' "${g[@]}" -e BACKEND_HOST=$host -e CASINO_ENVIRONMENT=uat -e FOOTBALL_BACKEND_HOST=evil.com "$IMG" /docker-entrypoint.d/05-casino-guard.sh
  fails_with "in-image guard: other onrender FOOTBALL_BACKEND_HOST is rejected" 'FOOTBALL_BACKEND_HOST is not the pinned Football Sportsbook host' "${g[@]}" -e BACKEND_HOST=$host -e CASINO_ENVIRONMENT=uat -e FOOTBALL_BACKEND_HOST=a.onrender.com "$IMG" /docker-entrypoint.d/05-casino-guard.sh
  gout="$(docker run --rm --entrypoint sh "${RUNFLAGS[@]}" -e CASINO_GUARD_TEST=1 -e CASINO_RENDERED_CONF=/tmp/c.conf "$IMG" -c "printf '  resolver 127.0.0.11 valid=30s ipv6=off;\n  set \$backend_host \"a.onrender.com\";\n  set \$football_backend_host \"football-uat-sportsbook.onrender.com\";\n' > /tmp/c.conf && /docker-entrypoint.d/25-casino-verify.sh" 2>&1)" && grep -q 'casino-verify: ok' <<<"$gout" && ok "in-image verify: accepts a well-formed rendered config" || bad "in-image verify: $gout"
  gout="$(docker run --rm --entrypoint sh "${RUNFLAGS[@]}" -e CASINO_GUARD_TEST=1 -e CASINO_ENVIRONMENT=uat -e CASINO_RENDERED_CONF=/tmp/c.conf "$IMG" -c "printf '  resolver 127.0.0.11 valid=30s ipv6=off;\n  set \$backend_host \"a.onrender.com\";\n  set \$football_backend_host \"\";\n' > /tmp/c.conf && /docker-entrypoint.d/25-casino-verify.sh" 2>&1)" && grep -q 'casino-verify: ok' <<<"$gout" && ok "in-image verify: uat accepts an empty football host" || bad "in-image verify uat empty football: $gout"
  gout="$(docker run --rm --entrypoint sh "${RUNFLAGS[@]}" -e CASINO_GUARD_TEST=1 -e CASINO_ENVIRONMENT=uat -e CASINO_RENDERED_CONF=/tmp/c.conf "$IMG" -c "printf '  resolver 127.0.0.11 valid=30s ipv6=off;\n  set \$backend_host \"a.onrender.com\";\n  set \$football_backend_host \"a.onrender.com\";\n' > /tmp/c.conf && /docker-entrypoint.d/25-casino-verify.sh" 2>&1 || true)" && grep -q 'football backend host line is malformed' <<<"$gout" && ok "in-image verify: uat rejects an unpinned football host" || bad "in-image verify uat unpinned football: $gout"
  # --- fail closed: bad config exits non-zero (never a timeout) and the entrypoint never reports ready (N1)
  local n=0 spec words
  while IFS= read -r spec; do
    n=$((n + 1))
    local out rc=0
    read -r -a words <<<"$spec"
    out="$(tmo docker run --rm --name "casino-bad-$$-$n" --label "casino-test=$$" "${RUNFLAGS[@]}" -e BACKEND_HOST=$host -e CASINO_ALLOWED_ORIGIN=$me "${words[@]}" "$IMG" 2>&1)" || rc=$?
    if [ "$rc" != 0 ] && [ "$rc" != 124 ] && grep -q 'casino-guard: ERROR' <<<"$out" && ! grep -q 'ready for start up' <<<"$out"; then ok "fail-closed: $spec"; else bad "fail-closed: $spec (rc=$rc)"; fi
  done <<'SPECS'
-e BACKEND_HOST=evil.com
-e BACKEND_HOST=-a.onrender.com
-e BACKEND_HOST=a-.onrender.com
-e BACKEND_HOST=a.onrender.com.evil.com
-e BACKEND_HOST=
-e CASINO_ENVIRONMENT=prod
-e CASINO_ENVIRONMENT=UAT
-e CASINO_ENVIRONMENT=uat -e FOOTBALL_BACKEND_HOST=evil.com
-e CASINO_ENVIRONMENT=uat -e FOOTBALL_BACKEND_HOST=football-uat-engine.onrender.com
-e FOOTBALL_BACKEND_HOST=-a.onrender.com
-e FOOTBALL_BACKEND_HOST=a.onrender.com
-e FOOTBALL_BACKEND_HOST=a.onrender.com.evil.com
-e FOOTBALL_BACKEND_HOST=A.onrender.com
-e FOOTBALL_BACKEND_HOST=football-uat-sportsbook.onrender.com.
-e CASINO_ALLOWED_ORIGIN=http://x.onrender.com
-e CASINO_ALLOWED_ORIGIN=https://x.onrender.com:443
-e NGINX_ENVSUBST_FILTER=^.*$
-e NGINX_ENTRYPOINT_LOCAL_RESOLVERS=0
-e NGINX_ENVSUBST_OUTPUT_DIR=/tmp/other
-e CASINO_INDEX_SRC=/etc/passwd
SPECS
  local rc=0 out
  out="$(tmo docker run --rm --name "casino-ovr-$$" --label "casino-test=$$" "${RUNFLAGS[@]}" -e BACKEND_HOST=evil.com -e CASINO_ALLOWED_ORIGIN=$me "$IMG" nginx -g 'daemon off;' 2>&1)" || rc=$?
  if [ "$rc" != 0 ] && [ "$rc" != 124 ] && grep -q 'casino-guard: ERROR' <<<"$out"; then ok "command override (nginx -g) still runs the guard and exits non-zero"; else bad "command override (rc=$rc)"; fi
  # --- stub backend: the pinned nginx itself, TLS cert for the allowlisted-looking host
  STUBBASE="$(sed -n 's/^FROM \(nginx[^ ]*\).*/\1/p' "$FE/Dockerfile" | head -1)"
  openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj "/CN=casino-test-ca" -keyout "$WORK/ca.key" -out "$WORK/ca.pem" >/dev/null 2>&1
  openssl req -newkey rsa:2048 -nodes -subj "/CN=$host" -keyout "$WORK/s.key" -out "$WORK/s.csr" >/dev/null 2>&1
  printf 'subjectAltName=DNS:%s\n' "$host" > "$WORK/san.ext"
  openssl x509 -req -in "$WORK/s.csr" -CA "$WORK/ca.pem" -CAkey "$WORK/ca.key" -CAcreateserial -days 1 -extfile "$WORK/san.ext" -out "$WORK/s.crt" >/dev/null 2>&1
  openssl req -newkey rsa:2048 -nodes -subj "/CN=$fhost" -keyout "$WORK/f.key" -out "$WORK/f.csr" >/dev/null 2>&1
  printf 'subjectAltName=DNS:%s\n' "$fhost" > "$WORK/f.san.ext"
  openssl x509 -req -in "$WORK/f.csr" -CA "$WORK/ca.pem" -CAkey "$WORK/ca.key" -days 1 -extfile "$WORK/f.san.ext" -out "$WORK/f.crt" >/dev/null 2>&1
  cat > "$WORK/stub.conf" <<'CONF'
server {
  listen 443 ssl;
  ssl_certificate /certs/s.crt;
  ssl_certificate_key /certs/s.key;
  location / {
    add_header X-Stub-Seen "xff=[$http_x_forwarded_for] xri=[$http_x_real_ip] host=[$host] origin=[$http_origin] cookie=[$http_cookie] client=[$http_x_casino_client] method=[$request_method] auth=[$http_authorization] idem=[$http_idempotency_key] fwd=[$http_forwarded] xfh=[$http_x_forwarded_host] xfp=[$http_x_forwarded_proto] xfport=[$http_x_forwarded_port] xfprefix=[$http_x_forwarded_prefix] xfsl=[$http_x_forwarded_ssl] xfs=[$http_x_forwarded_server] xfby=[$http_x_forwarded_by] xfu=[$http_x_forwarded_user] by=[$http_by] xou=[$http_x_original_url] xouri=[$http_x_original_uri] xoh=[$http_x_original_host] xop=[$http_x_original_proto] xof=[$http_x_original_for] xora=[$http_x_original_remote_addr]" always;
    add_header Cache-Control "no-store" always;
    add_header Server "stub" always;
    add_header Set-Cookie "rt=abc; Path=/; HttpOnly; Secure; SameSite=Strict" always;
    add_header Content-Security-Policy "stub-hdr-csp" always;
    add_header Strict-Transport-Security "stub-hdr-hsts" always;
    add_header X-Content-Type-Options "stub-hdr-xcto" always;
    add_header Referrer-Policy "stub-hdr-referrer" always;
    add_header Cross-Origin-Opener-Policy "stub-hdr-coop" always;
    add_header Permissions-Policy "stub-hdr-permissions" always;
    add_header X-Robots-Tag "stub-hdr-robots" always;
    return 200 "stub\n";
  }
}
CONF
  sed -e 's|/certs/s\.crt|/certs/f.crt|' -e 's|/certs/s\.key|/certs/f.key|' "$WORK/stub.conf" > "$WORK/fbstub.conf"
  chmod 0644 "$WORK"/*; chmod 0755 "$WORK"
  docker run -d --name "casino-stub-$$" --label "casino-test=$$" --network "$NET" --network-alias "$host" \
    -v "$WORK/stub.conf:/etc/nginx/conf.d/default.conf:ro" -v "$WORK:/certs:ro" "$STUBBASE" >/dev/null
  docker run -d --name "casino-stub2-$$" --label "casino-test=$$" --network "$NET" --network-alias "$host2" \
    -v "$WORK/stub.conf:/etc/nginx/conf.d/default.conf:ro" -v "$WORK:/certs:ro" "$STUBBASE" >/dev/null
  docker run -d --name "casino-fbstub-$$" --label "casino-test=$$" --network "$NET" --network-alias "$fhost" \
    -v "$WORK/fbstub.conf:/etc/nginx/conf.d/default.conf:ro" -v "$WORK:/certs:ro" "$STUBBASE" >/dev/null
  sleep 2
  local ca=(-v "$WORK/ca.pem:/etc/ssl/certs/ca-certificates.crt:ro")
  # --- marker on, SPA fallback, headers, proxy, XFF (trust store replaced by the test CA)
  fe_start casino-on-$$ -e BACKEND_HOST=$host -e FOOTBALL_BACKEND_HOST=$fhost -e CASINO_ALLOWED_ORIGIN=$me -e CASINO_ENVIRONMENT=uat "${ca[@]}" || { bad "start marker-on container"; return; }
  local p; for p in / /index.html /lobby /lobby/deep/link; do
    r="$(req "http://127.0.0.1:$PORT$p")"
    [ "$(grep -oF 'content="uat" />' <<<"$r" | wc -l | tr -d ' ')" = 1 ] && ok "marker on: $p serves uat once" || bad "marker on: $p"
    assert_headers "GET $p" "$r"
    hdr_val "$r" Cache-Control | grep -q '^no-cache$' && ok "GET $p: no-cache" || bad "GET $p cache-control"
  done
  check "marker on: runtime copy differs only in the marker line (reverse rewrite, byte compare)" docker exec casino-on-$$ sh -c 'sed "s|content=\"uat\" />|content=\"\" />|" /tmp/casino-web/index.html | cmp -s - /opt/casino/index.html'
  local elog order; elog="$(docker logs casino-on-$$ 2>&1 || true)"
  order="$(grep -oE 'Launching /docker-entrypoint.d/(05|20|25)-' <<<"$elog" | sed -E 's|.*/([0-9]+)-|\1|' | tr '\n' ' ')"
  [ "$order" = '05 20 25 ' ] && grep -q 'ready for start up' <<<"$elog" && ok "entrypoint runs guard (05), envsubst (20), verify (25) in that order, then reports ready" || bad "entrypoint order '$order' or no ready line"
  check "runtime uid: PID 1 and exec user are 101" bash -c "test \"\$(docker exec casino-on-$$ id -u)\" = 101 && test \"\$(docker exec casino-on-$$ stat -c %u /proc/1)\" = 101"
  local idx; idx="$(curl -fsS "http://127.0.0.1:$PORT/" 2>/dev/null)" || idx=""
  local inl; inl="$(grep -E '<script[^>]*>' <<<"$idx" | grep -vE '<script [^>]*src=' || true)"
  if [ -n "$idx" ] && grep -q '<script ' <<<"$idx" && [ -z "$inl" ]; then ok "no inline script in the served index.html"; else bad "inline script check (empty page or inline script)"; fi
  r="$(req "http://127.0.0.1:$PORT/assets/nope.js")"
  grep -q ' 404 ' <<<"$(head -1 <<<"$r")" && ok "404 status" || bad "404 status"; assert_headers "404" "$r"
  grep -qi '^Cache-Control:.*immutable' <<<"$r" && bad "/assets/ 404 carries an immutable Cache-Control" || ok "/assets/ 404 is not cached as immutable"
  local asset; asset="$(curl -fsS "http://127.0.0.1:$PORT/" | grep -oE '/assets/[^"]+\.js' | head -1)"
  r="$(req "http://127.0.0.1:$PORT$asset")"
  hdr_val "$r" Cache-Control | grep -q 'immutable' && ok "assets: immutable" || bad "assets cache-control"; assert_headers "asset" "$r"
  r="$(req "http://127.0.0.1:$PORT/build-info.json")"; assert_headers "build-info" "$r"
  r="$(req "http://127.0.0.1:$PORT/v1/ping" -H 'X-Forwarded-For: 6.6.6.6' -H 'X-Real-IP: 7.7.7.7' -H "Origin: $me")"
  head -1 <<<"$r" | grep -q ' 200 ' && ok "proxy: 200 from the stub over verified TLS" || bad "proxy 200"
  assert_headers "proxy /v1/" "$r"
  grep -q "xff=\[\] xri=\[\] host=\[$host\] origin=\[$me\]" <<<"$r" && ok "proxy: forged XFF and X-Real-IP dropped, Host is the backend host, exact Origin forwarded" || bad "proxy forwarding: $(hdr_val "$r" X-Stub-Seen)"
  hdr_val "$r" Cache-Control | grep -q '^no-store$' && ok "proxy: backend Cache-Control passes through" || bad "proxy cache-control stripped"
  grep -qi 'stub-hdr' <<<"$(grep -vi '^X-Stub-Seen:' <<<"$r")" && bad "a backend security header reached the client" || ok "proxy: none of the seven backend security headers reaches the client"
  grep -qi '^Set-Cookie: rt=abc; Path=/; HttpOnly; Secure; SameSite=Strict' <<<"$r" && ok "proxy: Set-Cookie returns unchanged" || bad "proxy Set-Cookie changed"
  # --- Football same-origin proxy (ai-task-board#439): Sportsbook exact routes, cleared headers/cookie
  local u="http://127.0.0.1:$PORT"
  local forged=(
    -H 'X-Forwarded-For: forged'
    -H 'X-Forwarded-Host: forged'
    -H 'X-Forwarded-Proto: forged'
    -H 'X-Forwarded-Port: forged'
    -H 'X-Forwarded-Prefix: forged'
    -H 'X-Forwarded-Ssl: forged'
    -H 'X-Forwarded-Server: forged'
    -H 'X-Forwarded-By: forged'
    -H 'X-Forwarded-User: forged'
    -H 'X-Real-IP: forged'
    -H 'Forwarded: forged'
    -H 'By: forged'
    -H 'X-Original-URL: forged'
    -H 'X-Original-URI: forged'
    -H 'X-Original-Host: forged'
    -H 'X-Original-Proto: forged'
    -H 'X-Original-For: forged'
    -H 'X-Original-Remote-Addr: forged'
  )
  r="$(req "$u/v1/matches" -H 'X-Forwarded-For: 6.6.6.6' -H 'X-Real-IP: 7.7.7.7' -H "Origin: $me" -H 'Cookie: __Secure-casino_rt=secret')"
  head -1 <<<"$r" | grep -q ' 200 ' && ok "football proxy: GET /v1/matches 200 from the Sportsbook stub over verified TLS" || bad "football /v1/matches: $(head -1 <<<"$r")"
  assert_headers "football GET /v1/matches" "$r"
  grep -q "xff=\[\] xri=\[\] host=\[$fhost\] origin=\[$me\] cookie=\[\]" <<<"$r" && ok "football /v1/matches: Host is the Sportsbook host, Cookie and forwarding headers cleared, Origin forwarded" || bad "football /v1/matches forwarding: $(hdr_val "$r" X-Stub-Seen)"
  grep -qi '^Set-Cookie:' <<<"$r" && bad "football /v1/matches: upstream Set-Cookie reached the client" || ok "football /v1/matches: upstream Set-Cookie hidden"
  hdr_val "$r" Cache-Control | grep -q '^no-store$' && ok "football: backend Cache-Control passes through" || bad "football cache-control stripped"
  grep -qi 'stub-hdr' <<<"$(grep -vi '^X-Stub-Seen:' <<<"$r")" && bad "a backend security header reached the client on football" || ok "football: none of the seven backend security headers reaches the client"
  r="$(req -X POST -d '{}' -H "Origin: $me" -H 'Cookie: rt=abc123' -H 'X-Casino-Client: web' "$u/v1/bets")"
  head -1 <<<"$r" | grep -q ' 200 ' && ok "football proxy: POST /v1/bets 200 from the Sportsbook stub" || bad "football POST /v1/bets: $(head -1 <<<"$r")"
  assert_headers "football POST /v1/bets" "$r"
  grep -q "xff=\[\] xri=\[\] host=\[$fhost\] origin=\[$me\] cookie=\[\] client=\[web\] method=\[POST\]" <<<"$r" && ok "football /v1/bets: POST reaches Sportsbook with Host=football, Cookie cleared, Origin/X-Casino-Client kept, method kept" || bad "football POST /v1/bets forwarding: $(hdr_val "$r" X-Stub-Seen)"
  grep -qi '^Set-Cookie:' <<<"$r" && bad "football /v1/bets: upstream Set-Cookie reached the client" || ok "football /v1/bets: upstream Set-Cookie hidden"
  # Security #446: Authorization/Idempotency-Key reach the Sportsbook; all enumerated forwarding headers are empty on the wire
  r="$(req -X POST -d '{}' -H "Origin: $me" -H 'Authorization: Bearer sportsbook-token' -H 'Idempotency-Key: sb-idem-1' "${forged[@]}" "$u/v1/bets")"
  expect "football POST /v1/bets with forged forwarding headers reaches Sportsbook" "$r" 200 yes
  assert_forwarding_cleared "football /v1/bets" "$r"
  local seen; seen="$(hdr_val "$r" X-Stub-Seen)"
  grep -qF 'auth=[Bearer sportsbook-token]' <<<"$seen" && grep -qF 'idem=[sb-idem-1]' <<<"$seen" && grep -qF "host=[$fhost]" <<<"$seen" && ok "football /v1/bets: Authorization and Idempotency-Key reach Sportsbook only" || bad "football auth/idempotency forwarding: $seen"
  r="$(req "$u/v1/ping" -H "Origin: $me" -H 'Authorization: Bearer casino-token' "${forged[@]}")"
  expect "casino /v1/ping with forged forwarding headers reaches the casino backend" "$r" 200 yes
  assert_forwarding_cleared "casino /v1/ping" "$r"
  seen="$(hdr_val "$r" X-Stub-Seen)"
  grep -qF "host=[$host]" <<<"$seen" && ! grep -qF "$fhost" <<<"$seen" && ok "casino /v1/ping stays on BACKEND_HOST (not Sportsbook)" || bad "casino /v1/ping host: $seen"
  for p in '/v1/bets?page=0&pageSize=20' '/v1/bets/bet-123' '/v1/bets/'; do
    r="$(req "$u$p" -H "Origin: $me" -H 'Cookie: rt=abc123')"
    expect "football proxy: GET $p reaches Sportsbook" "$r" 200 yes
    grep -q "host=\[$fhost\]" <<<"$(hdr_val "$r" X-Stub-Seen)" && ! grep -q 'cookie=\[rt=' <<<"$(hdr_val "$r" X-Stub-Seen)" && ok "football $p: Host=football and Cookie cleared" || bad "football $p forwarding: $(hdr_val "$r" X-Stub-Seen)"
  done
  # Engine API paths and non-exact matches must NOT go to the Sportsbook (stay on /v1/ -> BACKEND_HOST)
  for p in /v1/matches/active /v1/matches/series-1/snapshot /v1/matches/ /v1/matchesX /v1/betsX; do
    r="$(req "$u$p" -H "Origin: $me")"
    expect "non-Sportsbook path $p stays on the casino backend" "$r" 200 yes
    grep -q "host=\[$host\]" <<<"$(hdr_val "$r" X-Stub-Seen)" && ! grep -qF "$fhost" <<<"$(hdr_val "$r" X-Stub-Seen)" && ok "$p routed to BACKEND_HOST, not Sportsbook" || bad "$p routing: $(hdr_val "$r" X-Stub-Seen)"
  done
  # --- Origin edge rule applies unchanged to the football routes
  for p in /v1/matches /v1/bets /v1/bets/bet-123; do
    for m in GET POST; do
      if [ "$m" = POST ]; then r="$(req -X POST -d '{}' -H 'Origin: https://evil.example' "$u$p")"; else r="$(req -H 'Origin: https://evil.example' "$u$p")"; fi
      expect "foreign Origin $m $p refused at the edge" "$r" 403 no; assert_headers "football 403 $m $p" "$r"
    done
  done
  expect "football near-miss Origin refused at the edge" "$(req -X POST -d '{}' -H "Origin: $me.evil.example" "$u/v1/bets")" 403 no
  # --- internal API edge deny (ai-task-board#439): 404 on the normalized path, never reaches a stub
  for p in /v1/internal /v1/internal/ /v1/internal/wallets/player-1/wagers /v1/internal/wallets/player-1/refunds /v1/internal/wallets/player-1/payouts; do
    r="$(req -X POST -d '{}' -H "Origin: $me" "$u$p")"
    expect "edge denies $p with 404" "$r" 404 no; assert_headers "internal 404 $p" "$r"
  done
  for p in '//v1/internal/wallets/player-1/wagers' '/v1/foo/../internal/wallets/player-1/wagers' '/%76%31/internal/wallets/player-1/wagers'; do
    r="$(req --path-as-is -X POST -d '{}' -H "Origin: $me" "$u$p")"
    expect "edge denies normalized internal path $p with 404" "$r" 404 no; assert_headers "internal normalized 404" "$r"
  done
  expect "internal deny ignores a foreign Origin (still 404, not proxied)" "$(req -X POST -d '{}' -H 'Origin: https://evil.example' "$u/v1/internal/wallets/player-1/wagers")" 404 no
  # --- Path parameters and encoded/traversal variants must be denied at the edge before any upstream (#446)
  for p in \
    '/v1/internal;foo/wallets/player-1/wagers' \
    '/v1/internal%3Bfoo/wallets/player-1/wagers' \
    '/v1/internal%3bfoo/wallets/player-1/wagers' \
    '/v1/internal%253Bfoo/wallets/player-1/wagers' \
    '/v1/internal%2Fwallets/player-1/wagers' \
    '/v1/internal%2fwallets/player-1/wagers' \
    '/v1/%2e%2e/v1/internal' \
    '/v1/%2E%2E/v1/internal' \
    '/v1/internal/..;/wallets/player-1/wagers' \
    '/v1/bets/..;/matches/active' \
    '/v1/bets/..;/..;/matches/active' \
    '/v1/bets/..%3B/matches/active' \
    '/v1/bets/..;/matches' \
    '/v1/bets;foo' \
    '/v1/matches;foo' \
    '/v1/matches/..;/active' \
    '/v1/ping;foo'; do
    r="$(req --path-as-is -X POST -d '{}' -H "Origin: $me" "$u$p")"
    expect "edge denies path-parameter/traversal variant $p with 404" "$r" 404 no
    assert_headers "path-parameter deny $p" "$r"
  done
  expect "path-parameter deny applies with a foreign Origin too (404, no upstream)" "$(req --path-as-is -X POST -d '{}' -H 'Origin: https://evil.example' "$u/v1/bets/..;/matches/active")" 404 no
  r="$(req "$u/v1/matches?filter=a;b" -H "Origin: $me")"
  expect "semicolon in the query string is not rejected (legitimate route)" "$r" 200 yes
  seen="$(hdr_val "$r" X-Stub-Seen)"
  grep -qF "host=[$fhost]" <<<"$seen" && ok "query-string semicolon still reaches Sportsbook /v1/matches" || bad "query-string semicolon routing: $seen"
  # --- Origin edge rule (built for ALL methods; the owner decision on safe methods is pending)
  local m o
  expect "no Origin GET /v1/x" "$(req "$u/v1/x")" 200 yes
  expect "no Origin POST /v1/x" "$(req -X POST -d '{}' "$u/v1/x")" 200 yes
  expect "matching Origin GET /v1/x" "$(req -H "Origin: $me" "$u/v1/x")" 200 yes
  expect "matching Origin POST /v1/x" "$(req -X POST -d '{}' -H "Origin: $me" "$u/v1/x")" 200 yes
  r="$(req -X POST -d '{}' -H "Origin: $me" -H 'X-Casino-Client: web' -H 'Cookie: rt=abc123' "$u/v1/auth/refresh")"
  expect "refresh flow reaches the stub" "$r" 200 yes
  grep -q "origin=\[$me\] cookie=\[rt=abc123\] client=\[web\] method=\[POST\]" <<<"$r" && ok "refresh: Origin, Cookie and X-Casino-Client forwarded unchanged" || bad "refresh forwarding: $(hdr_val "$r" X-Stub-Seen)"
  grep -qi '^Set-Cookie: rt=abc; ' <<<"$r" && ok "refresh: Set-Cookie returns to the client" || bad "refresh Set-Cookie"
  for m in POST PUT PATCH DELETE; do
    r="$(req -X "$m" -d '{}' -H 'Origin: https://evil.example' "$u/v1/x")"
    expect "foreign Origin $m /v1/x" "$r" 403 no; assert_headers "403 $m" "$r"
  done
  for m in GET HEAD OPTIONS; do
    if [ "$m" = HEAD ]; then r="$(req -I -H 'Origin: https://evil.example' "$u/v1/x")"; else r="$(req -X "$m" -H 'Origin: https://evil.example' "$u/v1/x")"; fi
    expect "foreign Origin $m /v1/x (owner decision pending)" "$r" "$FOREIGN_SAFE_STATUS" "$FOREIGN_SAFE_REACHED"
  done
  for o in null "http://web-uat.onrender.com" "$me/" "$me.evil.example" "https://other.onrender.com" "$me:443"; do
    expect "near-miss Origin '$o' (refused at the edge)" "$(req -X POST -d '{}' -H "Origin: $o" "$u/v1/x")" 403 no
  done
  # The edge map ignores case, so a case-variant of the allowed origin is NOT refused here. The exact,
  # case-sensitive Origin check is the backend CORS filter's; the edge only drops clearly foreign origins.
  expect "case-variant Origin HTTPS://WEB-UAT.ONRENDER.COM is not refused at the edge (case-insensitive edge match; backend CORS is exact)" "$(req -X POST -d '{}' -H "Origin: HTTPS://WEB-UAT.ONRENDER.COM" "$u/v1/x")" 200 yes
  expect "duplicate Origin headers (foreign then matching)" "$(req -X POST -d '{}' -H 'Origin: https://evil.example' -H "Origin: $me" "$u/v1/x")" 403 no
  expect "duplicate Origin headers (matching then foreign)" "$(req -X POST -d '{}' -H "Origin: $me" -H 'Origin: https://evil.example' "$u/v1/x")" 403 no
  expect "foreign Origin //v1/x (merged slashes)" "$(req --path-as-is -X POST -d '{}' -H 'Origin: https://evil.example' "$u//v1/x")" 403 no
  expect "foreign Origin /%76%31/x (percent-encoded)" "$(req --path-as-is -X POST -d '{}' -H 'Origin: https://evil.example' "$u/%76%31/x")" 403 no
  for p in /healthz / /lobby/deep/link "$(curl -fsS "$u/" | grep -oE '/assets/[^"]+\.js' | head -1)"; do
    expect "foreign Origin on $p is served locally" "$(req -H 'Origin: https://evil.example' "$u$p")" 200 no
  done
  r="$(req "$u/v1")"
  { [ "$(status_of "$r")" = 301 ] || [ "$(status_of "$r")" = 200 ]; } && ! grep -qi '^X-Stub-Seen:' <<<"$r" && ok "/v1 without trailing slash never reaches the backend (nginx 301 to /v1/ or SPA fallback)" || bad "/v1 without slash: $(status_of "$r")"
  r="$(head -c 20000 /dev/zero | req -X POST --data-binary @- -H 'Expect:' -H "Origin: $me" "$u/v1/x")"
  expect "oversized /v1/ body is refused" "$r" 413 no; assert_headers "413" "$r"
  req "$u/lobby?secret=zzqueryzz" >/dev/null
  # Capture first: grep -q on a pipe under pipefail can fail the pipeline via SIGPIPE on the writer.
  local alog; alog="$(docker logs casino-on-$$ 2>&1 || true)"
  grep -q 'zzqueryzz' <<<"$alog" && bad "query string appears in the access log" || ok "access log omits query strings"
  grep -q '"GET /lobby"' <<<"$alog" && ok "access log lists the path" || bad "access log has no path entry; GET lines: $(grep -E '"(GET|POST) ' <<<"$alog" | tail -3 | tr '\n' '|')"
  local cfg; cfg="$(docker exec casino-on-$$ nginx -T 2>/dev/null)"
  grep -qE '^\s*resolver [0-9\[]' <<<"$cfg" && ok "resolver rendered with an address" || bad "resolver not rendered"
  grep -q '\${' <<<"$(docker exec casino-on-$$ cat /tmp/casino-nginx/casino.conf)" && bad "unreplaced \${} in rendered config" || ok "rendered config fully substituted"
  docker exec casino-on-$$ cat /tmp/casino-nginx/casino.conf | grep -qF "set \$football_backend_host \"$fhost\";" && ok "rendered config substitutes FOOTBALL_BACKEND_HOST" || bad "rendered config missing football host"
  alog="$(docker logs casino-on-$$ 2>&1 || true)" # re-captured after the nginx -T and cat execs
  log_clean "$alog" "$host|$fhost|$me|PATH=" && ok "logs are non-empty and contain no hostnames, origins or env dumps" || bad "logs empty or leak config"
  # --- marker off (unset), read-only flags already applied
  fe_start casino-off-$$ -e BACKEND_HOST=$host -e CASINO_ALLOWED_ORIGIN=$me "${ca[@]}" || { bad "start marker-off container"; return; }
  for p in / /lobby; do
    r="$(req "http://127.0.0.1:$PORT$p")"
    grep -qF '<meta name="casino-environment" content="" />' <<<"$r" && ! grep -qF '<meta name="casino-environment" content="uat"' <<<"$r" && ok "marker off: $p keeps the empty marker" || bad "marker off: $p (status $(status_of "$r"), empty marker present: $(grep -cF '<meta name="casino-environment" content="" />' <<<"$r"), uat present: $(grep -c 'content="uat"' <<<"$r"), meta lines: $(grep -o '<meta name="casino-environment"[^>]*>' <<<"$r" | head -2 | tr '\n' '|'))"
  done
  check "marker off: runtime copy identical to the built one" docker exec casino-off-$$ cmp /opt/casino/index.html /tmp/casino-web/index.html
  # --- non-UAT with the image-default empty FOOTBALL_BACKEND_HOST: football routes fail closed, /v1/ still works
  r="$(req -X POST -d '{}' -H "Origin: $me" "http://127.0.0.1:$PORT/v1/matches")"
  expect "non-UAT empty FOOTBALL_BACKEND_HOST: GET /v1/matches fails closed with no upstream" "$r" 502 no
  assert_headers "non-UAT empty-host /v1/matches 502" "$r"
  r="$(req -X POST -d '{}' -H "Origin: $me" "http://127.0.0.1:$PORT/v1/bets")"
  expect "non-UAT empty FOOTBALL_BACKEND_HOST: POST /v1/bets fails closed with no upstream" "$r" 502 no
  r="$(req "http://127.0.0.1:$PORT/v1/ping" -H "Origin: $me")"
  expect "non-UAT empty FOOTBALL_BACKEND_HOST: /v1/ still reaches BACKEND_HOST" "$r" 200 yes
  # --- UAT with empty FOOTBALL_BACKEND_HOST: startup allowed; only Football routes return 502
  fe_start casino-uat-empty-$$ -e BACKEND_HOST=$host -e CASINO_ALLOWED_ORIGIN=$me -e CASINO_ENVIRONMENT=uat "${ca[@]}" || { bad "start UAT empty-football container"; return; }
  local eu="http://127.0.0.1:$PORT"
  r="$(req "$eu/healthz")"; expect "UAT empty FOOTBALL_BACKEND_HOST: /healthz works" "$r" 200 no
  r="$(req "$eu/")"; grep -qF 'content="uat" />' <<<"$r" && ok "UAT empty FOOTBALL_BACKEND_HOST: SPA serves the uat marker" || bad "UAT empty football SPA"
  r="$(req -H "Origin: $me" "$eu/v1/matches")"
  expect "UAT empty FOOTBALL_BACKEND_HOST: GET /v1/matches returns 502 with no upstream" "$r" 502 no
  assert_headers "UAT empty-host /v1/matches 502" "$r"
  r="$(req -X POST -d '{}' -H "Origin: $me" "$eu/v1/bets")"
  expect "UAT empty FOOTBALL_BACKEND_HOST: POST /v1/bets returns 502 with no upstream" "$r" 502 no
  r="$(req -H "Origin: $me" "$eu/v1/bets/bet-123")"
  expect "UAT empty FOOTBALL_BACKEND_HOST: /v1/bets/ prefix returns 502 with no upstream" "$r" 502 no
  r="$(req "$eu/v1/ping" -H "Origin: $me")"
  expect "UAT empty FOOTBALL_BACKEND_HOST: /v1/ still reaches BACKEND_HOST" "$r" 200 yes
  seen="$(hdr_val "$r" X-Stub-Seen)"
  grep -qF "host=[$host]" <<<"$seen" && ok "UAT empty FOOTBALL_BACKEND_HOST: /v1/ping host is BACKEND_HOST" || bad "UAT empty /v1/ping host: $seen"
  docker exec casino-uat-empty-$$ cat /tmp/casino-nginx/casino.conf | grep -qF 'set $football_backend_host "";' && ok "UAT empty FOOTBALL_BACKEND_HOST renders an empty host line" || bad "UAT empty football rendered line missing"
  # --- verify on: the system CA bundle does not trust the test CA, so the TLS handshake fails and the
  # error_page serves the 502 (there is no unresolvable host here: the stub resolves and answers).
  fe_start casino-502-$$ -e BACKEND_HOST=$host -e CASINO_ALLOWED_ORIGIN=$me || { bad "start system-CA container"; return; }
  r="$(req "http://127.0.0.1:$PORT/v1/ping")"
  head -1 <<<"$r" | grep -q ' 502 ' && grep -q 'Upstream unavailable' <<<"$r" && ok "502 via error_page when the certificate is not trusted (verify on)" || bad "verify-on / 502"
  assert_headers "502" "$r"
  # --- hostname verification: trusted CA, valid chain, but the certificate names a different host
  fe_start casino-san-$$ -e BACKEND_HOST=$host2 -e CASINO_ALLOWED_ORIGIN=$me "${ca[@]}" || { bad "start SAN-mismatch container"; return; }
  r="$(req "http://127.0.0.1:$PORT/v1/ping")"
  expect "certificate for a different SAN is refused (hostname verification)" "$r" 502 no
  docker stop casino-fbstub-$$ >/dev/null
  docker run -d --name "casino-fbstub-wrong-$$" --label "casino-test=$$" --network "$NET" --network-alias "$fhost" \
    -v "$WORK/stub.conf:/etc/nginx/conf.d/default.conf:ro" -v "$WORK:/certs:ro" "$STUBBASE" >/dev/null
  sleep 1
  fe_start casino-fb-san-$$ -e BACKEND_HOST=$host -e FOOTBALL_BACKEND_HOST=$fhost -e CASINO_ALLOWED_ORIGIN=$me -e CASINO_ENVIRONMENT=uat "${ca[@]}" || { bad "start football SAN-mismatch container"; return; }
  r="$(req "http://127.0.0.1:$PORT/v1/matches")"
  expect "football certificate for a different SAN is refused (hostname verification)" "$r" 502 no
  r="$(req "http://127.0.0.1:$PORT/v1/ping")"
  expect "backend route still reaches BACKEND_HOST while football TLS is refused" "$r" 200 yes
  # --- restart without tmpfs: stale read-only files from the first start must not break the second
  docker run -d --name "casino-rst-$$" --label "casino-test=$$" --network "$NET" -p 127.0.0.1::8080 --cap-drop ALL --security-opt no-new-privileges \
    -e BACKEND_HOST=$host -e FOOTBALL_BACKEND_HOST=$fhost -e CASINO_ALLOWED_ORIGIN=$me -e CASINO_ENVIRONMENT=uat "$IMG" >/dev/null
  PORT="$(docker port "casino-rst-$$" 8080/tcp | head -1 | sed 's/.*://')"; wait_health "$PORT" || bad "first start before restart"
  docker restart "casino-rst-$$" >/dev/null
  PORT="$(docker port "casino-rst-$$" 8080/tcp | head -1 | sed 's/.*://')" # the published port can change on restart
  wait_health "$PORT" && grep -qF 'content="uat" />' <<<"$(curl -fsS "http://127.0.0.1:$PORT/")" && ok "docker restart without tmpfs comes back healthy with the marker" || bad "restart without tmpfs"
  printf '\n%s passed, %s failed\n' "$PASS" "$FAILS"
}

case "${1:-}" in
  static) test_static ;;
  guard) test_guard; test_verify ;;
  container) [ -n "${2:-}" ] || { echo "usage: $0 container IMAGE" >&2; exit 2; }; test_container "$2" ;;
  *) echo "usage: $0 static | guard | container IMAGE" >&2; exit 2 ;;
esac
[ "$1" = container ] || printf '\n%s passed, %s failed\n' "$PASS" "$FAILS"
[ "$FAILS" -eq 0 ]
