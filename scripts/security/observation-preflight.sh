#!/usr/bin/env bash
# Preflight for observation mode (OM-27 Phase A). Reads the RESOLVED compose config and checks the
# app service's profile and flags. It prints check names and PASS/FAIL only: never a value and never
# the config itself. Needs docker compose and jq. It starts nothing.
#
# Usage (Git Bash, from the repository root):
#   scripts/security/observation-preflight.sh
set -u

cd "$(dirname "$0")/../.." || exit 2

tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT

if ! docker compose -p auratrade-observation -f docker-compose.yml -f docker-compose.observation.yml --profile app config --format json >"$tmp" 2>/dev/null; then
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

check "app profile is observation" '.services.app.environment.SPRING_PROFILES_ACTIVE == "observation"'
check "app joins only the database network and the default network" '((.services.app.networks | keys | sort) == ["auratrade_db","default"]) and (.networks.auratrade_db.name == "auratrade_default")'
check "app reads no env_file (.env not loaded)" '((.services.app.env_file // []) | length) == 0'
check "no Upstox variable reaches the app (presence only)" '([.services.app.environment | keys[] | select(startswith("UPSTOX_"))] | length) == 0'
check "external fetch off" '.services.app.environment.AURATRADE_EXTERNAL_FETCH_ENABLED == "false"'
check "scheduled jobs off" '.services.app.environment.AURATRADE_JOBS_ENABLED == "false"'
check "live feed off" '.services.app.environment.AURATRADE_MARKETDATA_UPSTOX_STREAM_ENABLED == "false"'
check "historical import off" '.services.app.environment.AURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ENABLED == "false"'
check "shadow review off" '.services.app.environment.AURATRADE_NEWS_SHADOW_REVIEW_ENABLED == "false"'
check "feed allowlist empty" '(.services.app.environment.AURATRADE_NEWS_FEED_MONITOR_ALLOWED_SOURCES // "") == ""'
check "no restart policy (stops and does not come back)" '.services.app.restart == "no"'
check "no host port published" '((.services.app.ports // []) | length) == 0'
check "paper-test scope off" '.services.app.environment.AURATRADE_PAPER_TEST_ENABLED == "false"'

if [ "$failures" -eq 0 ]; then
  echo "PREFLIGHT PASS"
  exit 0
fi
echo "PREFLIGHT FAIL: $failures check(s)"
exit 1
