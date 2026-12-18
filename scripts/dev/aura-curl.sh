#!/usr/bin/env bash
# curl with a signed-in session, for the dev endpoints (ADR 0079: every endpoint needs sign-in).
#   scripts/dev/aura-curl.sh signin <username>          prompts for the password, keeps the session
#   scripts/dev/aura-curl.sh GET  /dev/jobs/runs
#   scripts/dev/aura-curl.sh POST /dev/jobs/eod-candles/run ['{"json":"body"}']
#   scripts/dev/aura-curl.sh signout
# Backend: AURATRADE_API (default http://127.0.0.1:8080). Session cookies: ~/.auratrade/cookies.txt.
#
# OM-27 runs pin both, so a window cannot talk to the wrong backend or share a cookie jar:
#   OM27_API_BASE      if set, the backend used; refused if AURATRADE_API is set to anything else
#   OM27_COOKIE_JAR    if set, the cookie jar used; its directory must exist, the jar must not be a
#                      symbolic link, and it must not be in OM27_EVIDENCE_DIR (separate paths)
# With neither set, the defaults above are used unchanged.
set -euo pipefail
refuse() { echo "aura-curl REFUSED: $*" >&2; exit 2; }

api=${AURATRADE_API:-http://127.0.0.1:8080}
if [ -n "${OM27_API_BASE:-}" ]; then
  if [ -n "${AURATRADE_API:-}" ] && [ "$AURATRADE_API" != "$OM27_API_BASE" ]; then
    refuse "AURATRADE_API ($AURATRADE_API) differs from the pinned OM27_API_BASE ($OM27_API_BASE)"
  fi
  api=$OM27_API_BASE
fi

dir="$HOME/.auratrade"; jar="$dir/cookies.txt"
if [ -n "${OM27_COOKIE_JAR:-}" ]; then
  jar=$OM27_COOKIE_JAR
  jar_dir=$(cd "$(dirname "$jar")" 2>/dev/null && pwd -P) || refuse "the cookie jar directory does not exist: $(dirname "$jar")"
  if [ -n "${OM27_EVIDENCE_DIR:-}" ]; then
    ev=$(cd "$OM27_EVIDENCE_DIR" 2>/dev/null && pwd -P) || refuse "the evidence directory does not exist"
    case "$jar_dir/" in "$ev/"*) refuse "the cookie jar must not be in the evidence directory" ;; esac
  fi
  dir=$jar_dir
else
  mkdir -p "$dir"
fi
[ ! -L "$jar" ] || refuse "the cookie jar is a symbolic link: $jar"
touch "$jar"; chmod 600 "$jar" 2>/dev/null || true

token() {
  curl -s -o /dev/null -b "$jar" -c "$jar" "$api/api/v1/auth/csrf"
  awk '$6 == "XSRF-TOKEN" { t = $7 } END { print t }' "$jar"
}

cmd=${1:-}; shift || true
case "$cmd" in
  signin)
    user=${1:?username}
    read -rs -p "Password for $user: " pw; echo >&2
    t=$(token)
    # The response body goes to a file, not to /dev/stderr: writing to /dev/stderr inside $(...) made
    # curl fail with exit 23 (write error) even on a successful sign-in.
    reply=$(mktemp)
    code=$(curl -s -o "$reply" -w '%{http_code}' -b "$jar" -c "$jar" -H "X-XSRF-TOKEN: $t" \
      --data-urlencode "username=$user" --data-urlencode "password=$pw" "$api/api/v1/auth/login") || code=000
    if [ "$code" = 204 ]; then
      rm -f "$reply"; echo "Signed in as $user." >&2
    else
      echo "Sign-in failed (HTTP $code): $(cat "$reply" 2>/dev/null)" >&2; rm -f "$reply"; exit 1
    fi
    ;;
  signout)
    t=$(token)
    curl -s -b "$jar" -c "$jar" -H "X-XSRF-TOKEN: $t" -X POST "$api/api/v1/auth/logout"
    echo "Signed out." >&2
    ;;
  GET)
    curl -s -b "$jar" -c "$jar" "$api${1:?path}"; echo
    ;;
  POST|DELETE)
    path=${1:?path}; body=${2:-}
    t=$(token)
    # Writes fail the script on any HTTP error (4xx or 5xx): the response body is printed, the exit
    # status is non-zero. A runbook step that writes must never continue past a refusal.
    curl -sS --fail-with-body -b "$jar" -c "$jar" -X "$cmd" -H "X-XSRF-TOKEN: $t" \
      -H 'Content-Type: application/json' ${body:+--data "$body"} "$api$path"; echo
    ;;
  *)
    sed -n '2,7p' "$0" >&2; exit 2 ;;
esac
