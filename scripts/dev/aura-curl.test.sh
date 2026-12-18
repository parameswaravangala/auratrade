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

# Helper: run aura-curl with a clean OM-27 environment plus the given assignments; sets rc and out.
run_pinned() {
  set +e
  out=$(printf 'test-only-password\n' | env -u OM27_API_BASE -u OM27_COOKIE_JAR -u OM27_EVIDENCE_DIR \
        HOME="$home" "$@" bash "$script" signin tester 2>&1)
  rc=$?
  set -e
}

# 4. Defaults unchanged: no OM27 variables -> the jar stays at $HOME/.auratrade/cookies.txt.
run_pinned AURATRADE_API="$api"
[ "$rc" = 0 ] || fail "default path sign-in exit $rc: $out"
[ -f "$home/.auratrade/cookies.txt" ] || fail "default jar not created at \$HOME/.auratrade/cookies.txt"

# 5. OM27_COOKIE_JAR honoured: the jar is created at the pinned path, the default is not touched.
mkdir -p "$home/isolated"
rm -rf "$home/.auratrade"
run_pinned OM27_COOKIE_JAR="$home/isolated/jar.txt" AURATRADE_API="$api"
[ "$rc" = 0 ] || fail "pinned jar sign-in exit $rc: $out"
[ -f "$home/isolated/jar.txt" ] || fail "pinned jar not created"
[ ! -e "$home/.auratrade/cookies.txt" ] || fail "default jar was used although OM27_COOKIE_JAR was set"

# 6. OM27_API_BASE pins the backend; a different AURATRADE_API is refused before any request.
run_pinned OM27_API_BASE="$api" AURATRADE_API="http://127.0.0.1:1"
[ "$rc" = 2 ] || fail "mismatched API exit $rc, expected 2: $out"
case "$out" in *"differs from the pinned"*) ;; *) fail "mismatch message missing: $out" ;; esac

# 7. OM27_API_BASE alone is used when AURATRADE_API is unset.
run_pinned OM27_API_BASE="$api"
[ "$rc" = 0 ] || fail "pinned API sign-in exit $rc: $out"

# 8. The cookie jar inside OM27_EVIDENCE_DIR is refused (path overlap).
mkdir -p "$home/evidence"
set +e
out=$(printf 'test-only-password\n' | env HOME="$home" OM27_COOKIE_JAR="$home/evidence/jar.txt" \
      OM27_EVIDENCE_DIR="$home/evidence" AURATRADE_API="$api" bash "$script" signin tester 2>&1)
rc=$?
set -e
[ "$rc" = 2 ] || fail "jar in evidence dir exit $rc, expected 2: $out"

# 9. A cookie jar that is a symbolic link is refused.
mkdir -p "$home/linked"
ln -s "$home/isolated/jar.txt" "$home/linked/jar.txt"
if [ -L "$home/linked/jar.txt" ]; then
  run_pinned OM27_COOKIE_JAR="$home/linked/jar.txt" AURATRADE_API="$api"
  [ "$rc" = 2 ] || fail "symlinked jar exit $rc, expected 2: $out"
  case "$out" in *"symbolic link"*) ;; *) fail "symlink message missing: $out" ;; esac
  symlink_checked=1
else
  # Git Bash on Windows without developer mode copies instead of linking; CI (Linux) runs this case.
  symlink_checked=0
fi

# 10. A pinned jar whose directory does not exist is refused, not created.
run_pinned OM27_COOKIE_JAR="$home/missing/dir/jar.txt" AURATRADE_API="$api"
[ "$rc" = 2 ] || fail "missing jar directory exit $rc, expected 2: $out"
[ ! -d "$home/missing" ] || fail "a missing jar directory was created"

# 11. An OM-27 window needs every pin: a missing cookie jar is refused, with no fallback.
rm -f "$home/.auratrade/cookies.txt"
run_pinned OM27_WINDOW=1 OM27_API_BASE="$api" OM27_EVIDENCE_DIR="$home/evidence" AURATRADE_API="$api"
[ "$rc" = 2 ] || fail "window without a jar pin exit $rc, expected 2: $out"
case "$out" in *"OM27_WINDOW needs OM27_COOKIE_JAR"*) ;; *) fail "missing-pin message absent: $out" ;; esac
[ ! -e "$home/.auratrade/cookies.txt" ] || fail "window fell back to the default jar"

# 12. A complete window, with evidence and jar outside the repository, signs in at the pinned jar.
mkdir -p "$home/window" "$home/window-evidence"
run_pinned OM27_WINDOW=1 OM27_API_BASE="$api" OM27_EVIDENCE_DIR="$home/window-evidence" \
  OM27_COOKIE_JAR="$home/window/jar.txt" AURATRADE_API="$api"
[ "$rc" = 0 ] || fail "complete window sign-in exit $rc: $out"
[ -f "$home/window/jar.txt" ] || fail "window jar not created at the pinned path"

# 13. The default jar is refused in a window, even when every other pin is set.
mkdir -p "$home/.auratrade"
run_pinned OM27_WINDOW=1 OM27_API_BASE="$api" OM27_EVIDENCE_DIR="$home/window" \
  OM27_COOKIE_JAR="$home/.auratrade/cookies.txt" AURATRADE_API="$api"
[ "$rc" = 2 ] || fail "default jar in a window exit $rc, expected 2: $out"
case "$out" in *"default cookie jar"*) ;; *) fail "default-jar message absent: $out" ;; esac

# 14. A cookie jar inside the repository is refused in a window.
repo=$(cd "$here/../.." && pwd -P)
run_pinned OM27_WINDOW=1 OM27_API_BASE="$api" OM27_EVIDENCE_DIR="$home/window" \
  OM27_COOKIE_JAR="$repo/docs/aura-curl-test-jar.txt" AURATRADE_API="$api"
[ "$rc" = 2 ] || fail "jar inside the repository exit $rc, expected 2: $out"
case "$out" in *"inside the repository"*) ;; *) fail "repository message absent: $out" ;; esac
[ ! -e "$repo/docs/aura-curl-test-jar.txt" ] || fail "a jar was written inside the repository"

if [ "$symlink_checked" = 1 ]; then
  echo "aura-curl: 14 of 14 checks passed (sign-in, refusal, unreachable, defaults, pinned jar and API, path overlap, symlink, missing directory, window pins, default jar and repository refusals)"
else
  echo "aura-curl: 13 of 14 checks passed; symlink case NOT EXECUTED here (no symbolic links in this environment); CI runs it"
fi
