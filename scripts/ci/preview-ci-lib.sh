#!/usr/bin/env bash
# Helpers shared by the preview CI scripts (board #459): redaction, failure log tails, leak scan and
# checks that treat a tool error as a failure, never as "nothing there". Source this file.

# collect_secrets <secrets-file> [preview.env...]: appends the values of each env file that exists.
collect_secrets() {
  local out="$1" file
  shift
  for file in "$@"; do
    if [ -f "$file" ]; then sed -n 's/^[A-Z_]*=//p' "$file" >>"$out"; fi
  done
}
# redact <secrets-file>: filters stdin, removing collected secrets and anything shaped like a JWT.
redact() {
  local line secret
  while IFS= read -r line || [ -n "$line" ]; do
    while IFS= read -r secret; do
      [ -z "$secret" ] || line="${line//"$secret"/[redacted]}"
    done <"$1"
    printf '%s\n' "$line"
  done | sed -E 's/eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]*/[redacted]/g'
}
# print_log_tails <secrets-file> <root> <lines>: redacted tail of every */logs/*.log under root.
print_log_tails() {
  local log
  while IFS= read -r log; do
    printf '\n--- %s (last %s lines) ---\n' "${log#"$2"/}" "$3"
    tail -n "$3" "$log" | redact "$1"
  done < <(find "$2" -type f -path '*/logs/*.log' | LC_ALL=C sort)
}
# logs_are_clean <secrets-file> <log-dir>: fails on a secret, a JWT, or a scan that could not run.
logs_are_clean() {
  local secret code=0
  while IFS= read -r secret; do
    [ -n "$secret" ] || continue
    code=0; grep -RFq -- "$secret" "$2" || code=$?
    [ "$code" = 1 ] || return 1
  done <"$1"
  code=0; grep -REq 'eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.' "$2" || code=$?
  [ "$code" = 1 ]
}
# seeded_version <harness-output-file>: prints the dataset version only if it is a real one.
seeded_version() {
  local version
  version="$(sed -n 's/^\[preview\] dataset version: //p' "$1" | tail -n 1)"
  case "$version" in ''|unseeded|invalid|unknown) return 1 ;; esac
  [[ "$version" =~ ^[A-Za-z0-9][A-Za-z0-9._-]*$ ]] || return 1
  printf '%s\n' "$version"
}
# A connect test also sees listeners owned by other users (docker-proxy), which lsof does not.
port_listening() { (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null; }
# docker_absent <name> <docker list args...>: true only if the listing works and lacks the name.
docker_absent() {
  local name="$1" listed
  shift
  listed="$(docker "$@")" || return 1
  ! grep -Fxq -- "$name" <<<"$listed"
}
