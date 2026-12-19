#!/usr/bin/env bash
# Preflight for paper-test mode (OM-27 Phase B). Reads the RESOLVED compose config and checks the
# app's profile, scope, allowlist and flags. Prints check names and PASS/FAIL only: never a value.
# It cannot check the calendar or the account (the app does that at start); it starts nothing.
# Needs docker compose and jq. Export the three PAPER_TEST_* variables first (values are not printed).
#
# Usage (Git Bash, from the repository root):
#   scripts/security/paper-test-preflight.sh
set -u

cd "$(dirname "$0")/../.." || exit 2

tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT

if ! docker compose -p auratrade-paper-test -f docker-compose.yml -f docker-compose.paper-test.yml --profile app config --format json >"$tmp" 2>/dev/null; then
  echo "FAIL compose config did not resolve (no values shown)"
  exit 1
fi

failures=0
check() { # name, jq boolean expression over the resolved file
  if jq -e "$2" "$tmp" >/dev/null 2>&1; then
    echo "PASS $1"
  else
    echo "FAIL $1"
    failures=$((failures + 1))
  fi
}

check "app profile is paper-test" '.services.app.environment.SPRING_PROFILES_ACTIVE == "paper-test"'
check "jobs on, allowlist names only the scoped job" '(.services.app.environment.AURATRADE_JOBS_ENABLED == "true") and (.services.app.environment.AURATRADE_JOBS_ALLOWLIST == "paper-trading-test")'
check "scope on with an account id" '(.services.app.environment.AURATRADE_PAPER_TEST_ENABLED == "true") and ((.services.app.environment.AURATRADE_PAPER_TEST_ACCOUNT_ID // "0") | tonumber > 0)'
check "scope window is ordered (ISO dates)" '((.services.app.environment.AURATRADE_PAPER_TEST_FROM // "") | test("^[0-9]{4}-[0-9]{2}-[0-9]{2}$")) and ((.services.app.environment.AURATRADE_PAPER_TEST_TO // "") | test("^[0-9]{4}-[0-9]{2}-[0-9]{2}$")) and (.services.app.environment.AURATRADE_PAPER_TEST_FROM <= .services.app.environment.AURATRADE_PAPER_TEST_TO)'
check "app reads no env_file (.env not loaded)" '((.services.app.env_file // []) | length) == 0'
check "no Upstox variable reaches the app (presence only)" '([.services.app.environment | keys[] | select(startswith("UPSTOX_"))] | length) == 0'
check "external fetch off" '.services.app.environment.AURATRADE_EXTERNAL_FETCH_ENABLED == "false"'
check "live feed off" '.services.app.environment.AURATRADE_MARKETDATA_UPSTOX_STREAM_ENABLED == "false"'
check "historical import off" '.services.app.environment.AURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ENABLED == "false"'
check "shadow review off" '.services.app.environment.AURATRADE_NEWS_SHADOW_REVIEW_ENABLED == "false"'
check "standalone news and intelligence timers off" '([.services.app.environment.AURATRADE_NEWS_UPSTOX_POLLING_ENABLED, .services.app.environment.AURATRADE_NEWS_EXCHANGE_POLL_ENABLED, .services.app.environment.AURATRADE_INTELLIGENCE_INTRADAY_ENABLED, .services.app.environment.AURATRADE_INTELLIGENCE_RECOMMENDATION_ALERTS_ENABLED, .services.app.environment.AURATRADE_INTELLIGENCE_SWING_ENABLED] | all(. == "false"))'
check "no restart policy" '.services.app.restart == "no"'
check "no host port published" '((.services.app.ports // []) | length) == 0'

if [ "$failures" -eq 0 ]; then
  echo "PREFLIGHT PASS"
  exit 0
fi
echo "PREFLIGHT FAIL: $failures check(s)"
exit 1
