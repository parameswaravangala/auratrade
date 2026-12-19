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
check "identity marker is a UUID (set by the disposable bootstrap; the value is not printed)" '((.services.app.environment.AURATRADE_PAPER_TEST_DB_MARKER // "") | test("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"))'
# OM-27: the window is two exact instants with an offset. No date variable may be set, so a
# date-only window cannot reach the app.
instant_re='^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]+)?(Z|[+-][0-9]{2}:[0-9]{2})$'
check "scope window is two exact instants (with offset), no date variables" "((.services.app.environment.AURATRADE_PAPER_TEST_STARTS_AT // \"\") | test(\"$instant_re\")) and ((.services.app.environment.AURATRADE_PAPER_TEST_ENDS_AT // \"\") | test(\"$instant_re\")) and ((.services.app.environment.AURATRADE_PAPER_TEST_FROM // \"\") == \"\") and ((.services.app.environment.AURATRADE_PAPER_TEST_TO // \"\") == \"\")"
# The start must come before the end, compared as instants (the values are not printed).
window_ordered=0
starts=$(jq -r '.services.app.environment.AURATRADE_PAPER_TEST_STARTS_AT // ""' "$tmp")
ends=$(jq -r '.services.app.environment.AURATRADE_PAPER_TEST_ENDS_AT // ""' "$tmp")
s_epoch=$(date -u -d "$starts" +%s 2>/dev/null || echo "")
e_epoch=$(date -u -d "$ends" +%s 2>/dev/null || echo "")
if [ -n "$s_epoch" ] && [ -n "$e_epoch" ] && [ "$s_epoch" -lt "$e_epoch" ]; then window_ordered=1; fi
if [ "$window_ordered" -eq 1 ]; then
  echo "PASS scope window start is before its end"
else
  echo "FAIL scope window start is before its end"
  failures=$((failures + 1))
fi
check "app reads no env_file (.env not loaded)" '((.services.app.env_file // []) | length) == 0'
check "no Upstox variable reaches the app (presence only)" '([.services.app.environment | keys[] | select(startswith("UPSTOX_"))] | length) == 0'
check "external fetch off" '.services.app.environment.AURATRADE_EXTERNAL_FETCH_ENABLED == "false"'
check "live feed off" '.services.app.environment.AURATRADE_MARKETDATA_UPSTOX_STREAM_ENABLED == "false"'
check "historical import off" '.services.app.environment.AURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ENABLED == "false"'
check "shadow review off" '.services.app.environment.AURATRADE_NEWS_SHADOW_REVIEW_ENABLED == "false"'
check "standalone news and intelligence timers off" '([.services.app.environment.AURATRADE_NEWS_UPSTOX_POLLING_ENABLED, .services.app.environment.AURATRADE_NEWS_EXCHANGE_POLL_ENABLED, .services.app.environment.AURATRADE_INTELLIGENCE_INTRADAY_ENABLED, .services.app.environment.AURATRADE_INTELLIGENCE_RECOMMENDATION_ALERTS_ENABLED, .services.app.environment.AURATRADE_INTELLIGENCE_SWING_ENABLED] | all(. == "false"))'
check "no restart policy" '.services.app.restart == "no"'
# OM-27: the operator reaches the app on loopback only, through exactly one published port, and that
# port is not the dev stack's (8080) or another local service's (PostgreSQL 5433, Ollama 11434).
# OM-27 review P0: the app never joins the master network and never reaches the master database.
# It uses the disposable paper-test database on an internal network, and that database publishes
# no port. Names are checked in the resolved config only; no value is printed.
check "app joins no master network (default and paper_test_db only)" '((.services.app.networks | keys | sort) == ["default","paper_test_db"]) and (.networks.paper_test_db.internal == true)'
check "app datasource is the disposable paper-test database, not the master" '(.services.app.environment.DB_URL == "jdbc:postgresql://paper-test-db:5432/auratrade_paper_test") and ((.services.app.depends_on // {}) | keys == ["paper-test-db"]) and (.services.app.depends_on["paper-test-db"].condition == "service_healthy")'
check "app database user is the disposable user, and no Flyway override reaches the app" '(.services.app.environment.DB_USER == "paper_test") and ([.services.app.environment | keys[] | select(startswith("SPRING_FLYWAY"))] | length) == 0'
check "paper-test database publishes no port and joins only the internal network" '((.services["paper-test-db"].ports // []) | length) == 0 and ((.services["paper-test-db"].networks | keys) == ["paper_test_db"])'
check "app published on loopback only, one port, not the dev stack's" '((.services.app.ports // []) | length) == 1 and ((.services.app.ports[0].host_ip // "") == "127.0.0.1") and ((.services.app.ports[0].target // 0) == 8080) and ((.services.app.ports[0].published // "") as $p | ($p != "8080") and ($p != "5433") and ($p != "11434") and ($p != ""))'

if [ "$failures" -eq 0 ]; then
  echo "PREFLIGHT PASS"
  exit 0
fi
echo "PREFLIGHT FAIL: $failures check(s)"
exit 1
