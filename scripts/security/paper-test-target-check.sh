#!/usr/bin/env bash
# Target identity check for the paper-test operator (OM-27). Run before every operator session, and
# before each sign-in. It confirms that the loopback port belongs to the paper-test app container (the
# compose project and service, profile, job allowlist, the only published port) and that the app answers
# health there. It refuses 8080 (the dev stack) and never prints a value, only check names.
#   scripts/security/paper-test-target-check.sh [port]     (default: PAPER_TEST_HTTP_PORT or 8090)
set -uo pipefail
port=${1:-${PAPER_TEST_HTTP_PORT:-8090}}
failures=0
check() { # name, command
  if eval "$2"; then echo "PASS $1"; else echo "FAIL $1"; failures=$((failures + 1)); fi
}

case "$port" in
  ''|*[!0-9]*) echo "FAIL port is not a number"; exit 1 ;;
esac
if [ "$port" = 8080 ]; then echo "FAIL port 8080 is the dev stack; refused"; exit 1; fi

cid=$(docker ps -q --filter label=com.docker.compose.project=auratrade-paper-test \
  --filter label=com.docker.compose.service=app 2>/dev/null | head -1)
check "paper-test app container is running" '[ -n "$cid" ]'
if [ -z "$cid" ]; then
  echo "PAPER-TEST TARGET NOT CONFIRMED: no paper-test app container"; exit 1
fi
check "container profile is paper-test" \
  "docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' '$cid' | grep -qx 'SPRING_PROFILES_ACTIVE=paper-test'"
check "job allowlist names only paper-trading-test" \
  "docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' '$cid' | grep -qx 'AURATRADE_JOBS_ALLOWLIST=paper-trading-test'"
check "the app's only published port is 127.0.0.1:$port -> 8080" \
  "[ \"\$(docker port '$cid' 8080/tcp 2>/dev/null)\" = '127.0.0.1:$port' ] && [ \"\$(docker port '$cid' | wc -l)\" -eq 1 ]"
check "health answers UP on 127.0.0.1:$port" \
  "curl -fsS --max-time 5 'http://127.0.0.1:$port/actuator/health' | grep -q '\"status\":\"UP\"'"

if [ "$failures" -eq 0 ]; then
  echo "PAPER-TEST TARGET CONFIRMED"; exit 0
fi
echo "PAPER-TEST TARGET NOT CONFIRMED: $failures check(s) failed"; exit 1
