#!/usr/bin/env bash
# Focused test for scripts/dev/aura-curl.sh sign-in (OM-27 review: the exit-23 regression).
# It starts a small local stand-in for the sign-in endpoints with Node (already needed by the UI
# checks), runs the real script and real curl against it, and checks the exit status and message of
# a successful sign-in, a refused one and an unreachable server. Nothing touches the real ~/.auratrade.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
script="$here/aura-curl.sh"
port=${AURA_CURL_TEST_PORT:-18191}
api="http://127.0.0.1:$port"
home=$(mktemp -d)
stub_pid=""

cleanup() {
  [ -n "$stub_pid" ] && kill "$stub_pid" 2>/dev/null || true
  rm -rf "$home"
}
trap cleanup EXIT

# Stand-in: /api/v1/auth/csrf sets XSRF-TOKEN; /api/v1/auth/login answers 204 for the test password, 401 otherwise.
node -e '
  const http = require("http");
  http.createServer((req, res) => {
    let body = "";
    req.on("data", (c) => (body += c));
    req.on("end", () => {
      if (req.url === "/api/v1/auth/csrf") { res.writeHead(200, { "Set-Cookie": "XSRF-TOKEN=test-token; Path=/" }); return res.end(); }
      if (req.url === "/api/v1/auth/login") {
        if (body.includes("password=test-only-password")) { res.writeHead(204); return res.end(); }
        res.writeHead(401, { "Content-Type": "application/json" });
        return res.end("{\"code\":\"BAD_CREDENTIALS\"}");
      }
      res.writeHead(404); res.end();
    });
  }).listen(Number(process.argv[1]), "127.0.0.1");
' "$port" >/dev/null 2>&1 &
stub_pid=$!

for _ in $(seq 1 50); do
  curl -s -o /dev/null "$api/api/v1/auth/csrf" && break
  sleep 0.2
done

fail() { echo "FAIL: $*" >&2; exit 1; }

# 1. Successful sign-in: exit 0 and the success message (the original script exited 23 here).
out=$(printf 'test-only-password\n' | HOME="$home" AURATRADE_API="$api" bash "$script" signin tester 2>&1) \
  || fail "successful sign-in exited non-zero: $out"
case "$out" in *"Signed in as tester."*) ;; *) fail "no success message: $out" ;; esac

# 2. Refused sign-in: exit 1 and the HTTP status with the body.
set +e
out=$(printf 'wrong-password\n' | HOME="$home" AURATRADE_API="$api" bash "$script" signin tester 2>&1)
status=$?
set -e
[ "$status" = 1 ] || fail "refused sign-in exit status $status, expected 1: $out"
case "$out" in *"HTTP 401"*BAD_CREDENTIALS*) ;; *) fail "refusal message missing status or body: $out" ;; esac

# 3. Unreachable server: exit 1, reported as HTTP 000.
set +e
out=$(printf 'test-only-password\n' | HOME="$home" AURATRADE_API="http://127.0.0.1:1" bash "$script" signin tester 2>&1)
status=$?
set -e
[ "$status" = 1 ] || fail "unreachable server exit status $status, expected 1: $out"
case "$out" in *"HTTP 000"*) ;; *) fail "unreachable message missing: $out" ;; esac

echo "aura-curl sign-in: 3 of 3 checks passed"
