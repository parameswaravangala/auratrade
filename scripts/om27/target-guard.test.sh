#!/usr/bin/env bash
# Fixture tests for scripts/om27/target-guard.sh. Stub docker and curl answer from STUB_*
# variables and log every call, so no real container, database, volume or API is touched.
# Each case must refuse (exit 1) or pass (exit 0) as written.

set -uo pipefail

here=$(cd "$(dirname "$0")" && pwd -P)
GUARD="$here/target-guard.sh"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

mkdir -p "$WORK/stub" "$WORK/evidence" "$WORK/cookies" "$WORK/files"
: > "$WORK/files/docker-compose.yml"
: > "$WORK/files/docker-compose.om27.yml"
export STUB_LOG="$WORK/calls.log"

cat > "$WORK/stub/docker" <<'STUB'
#!/usr/bin/env bash
echo "docker $*" >> "$STUB_LOG"
case "$1" in
  compose)
    if [ "${STUB_COMPOSE_RC:-0}" != 0 ]; then printf '%s\n' "${STUB_PARTIAL:-}"; exit "$STUB_COMPOSE_RC"; fi
    case "$*" in *" ps -q db"*) printf '%s\n' "$STUB_DB_IDS" ;; *) exit 2 ;; esac ;;
  ps)
    [ "${STUB_PS_RC:-0}" = 0 ] || exit "$STUB_PS_RC"
    printf '%s\n' "$STUB_RUNNING" ;;
  inspect)
    id=${!#}
    case "$*" in
      *Mounts*) printf '%b\n' "$STUB_MOUNTS" ;;
      *Config.Labels*) printf '%s\n' "$STUB_DB_IDENT" ;;
      *State.Status*) printf '%s\n' "$STUB_APP_STATE" ;;
      *Config.Env*) printf '%s' "$STUB_APP_FP_SOURCE" ;;
      *.Image*) printf '%s\n' "$STUB_APP_IMAGE" ;;
      *) exit 2 ;;
    esac ;;
  exec)
    case "$*" in
      *job_lock*) printf '%s\n' "$STUB_LOCKS" ;;
      *flyway_schema_history*) printf '%s\n' "$STUB_SCHEMA" ;;
      *current_database*) printf '%s\n' "$STUB_PSQL" ;;
      *df*) printf '%s\n' "$STUB_DF" ;;
      *) exit 2 ;;
    esac ;;
  *) exit 2 ;;
esac
STUB
cat > "$WORK/stub/curl" <<'STUB'
#!/usr/bin/env bash
echo "curl $*" >> "$STUB_LOG"
[ "${STUB_CURL_RC:-0}" = 0 ] || exit "$STUB_CURL_RC"
printf '%s' "$STUB_HEALTH"
STUB
chmod +x "$WORK/stub/docker" "$WORK/stub/curl"
export PATH="$WORK/stub:$PATH"

DB=db-id-approved
APP=app-id-approved
APP_FP_SOURCE='["SPRING_PROFILES_ACTIVE=dev"]|auratrade_default|{}'
APP_FP=$(printf '%s' "$APP_FP_SOURCE" | sha256sum | cut -d' ' -f1)

# The approved master target, as read on 18 Dec 2026, before any app runs.
base_pre() {
  export OM27_PHASE=PRE_START OM27_COMPOSE_PROJECT=auratrade \
         OM27_COMPOSE_FILES="$WORK/files/docker-compose.yml,$WORK/files/docker-compose.om27.yml" \
         OM27_DB_CONTAINER=auratrade-db-1 OM27_DB_CONTAINER_ID="$DB" OM27_DB_VOLUME=auratrade_pgdata \
         OM27_DB_NAME=auratrade OM27_DB_USER=aura OM27_SYSTEM_ID=7712023237386952742 \
         OM27_EXPECT_SCHEMA=78 OM27_MIN_FREE_BYTES=100 \
         OM27_EVIDENCE_DIR="$WORK/evidence" OM27_COOKIE_JAR="$WORK/cookies/jar.txt"
  unset OM27_APP_CONTAINER_ID OM27_APP_IMAGE_ID OM27_APP_FINGERPRINT OM27_API_BASE
  export STUB_DB_IDS="$DB" STUB_DB_IDENT='/auratrade-db-1|auratrade|db' \
         STUB_MOUNTS='volume|auratrade_pgdata|/var/lib/postgresql/data' \
         STUB_RUNNING="$DB" STUB_PSQL='auratrade|aura|7712023237386952742|true' \
         STUB_LOCKS=0 STUB_SCHEMA=78 STUB_DF=500 \
         STUB_COMPOSE_RC=0 STUB_PS_RC=0 STUB_PARTIAL='' \
         STUB_APP_STATE=exited STUB_APP_IMAGE=img-approved STUB_APP_FP_SOURCE="$APP_FP_SOURCE" \
         STUB_HEALTH='{"status":"UP"}' STUB_CURL_RC=0
}

# The approved import phase: the approved app running, pinned, healthy; Flyway at 84.
base_active() {
  base_pre
  export OM27_PHASE=ACTIVE_IMPORT OM27_EXPECT_SCHEMA=84 \
         OM27_APP_CONTAINER_ID="$APP" OM27_APP_IMAGE_ID=img-approved OM27_APP_FINGERPRINT="$APP_FP" \
         OM27_API_BASE=http://127.0.0.1:8080
  export STUB_RUNNING="$DB"$'\n'"$APP" STUB_SCHEMA=84 STUB_APP_STATE=running
}

pass=0; fail=0
expect() { # name, want exit, base function, [VAR=value ...]
  local name=$1 want=$2 base=$3; shift 3
  "$base"
  if [ "$#" -gt 0 ]; then export "$@"; fi
  local got
  set +e; bash "$GUARD" >"$WORK/out" 2>"$WORK/err"; got=$?; set -e
  if [ "$got" = "$want" ]; then
    pass=$((pass + 1))
  else
    fail=$((fail + 1))
    echo "FAIL $name: exit $got, want $want: $(cat "$WORK/err" "$WORK/out")"
  fi
}

# ---- PRE_START -------------------------------------------------------------------------------
expect "PRE_START: approved target passes" 0 base_pre
ls "$WORK"/evidence/target-guard-PRE_START-*.txt >/dev/null 2>&1 \
  && pass=$((pass + 1)) || { fail=$((fail + 1)); echo "FAIL: no PRE_START evidence file"; }
grep -q -- "-f $WORK/files/docker-compose.yml" "$STUB_LOG" && pass=$((pass + 1)) \
  || { fail=$((fail + 1)); echo "FAIL: compose call not bound to the explicit files"; }
grep -q -- "-p auratrade" "$STUB_LOG" && pass=$((pass + 1)) \
  || { fail=$((fail + 1)); echo "FAIL: compose call not bound to the explicit project"; }

# Review item 1: a Docker failure is refused, never read as "nothing running".
expect "docker compose failure with partial output refused" 1 base_pre STUB_COMPOSE_RC=1 STUB_PARTIAL="$DB"
expect "docker ps failure refused (quiescence unproven)" 1 base_pre STUB_PS_RC=1
expect "no db container refused" 1 base_pre STUB_DB_IDS=''
expect "two db containers refused" 1 base_pre STUB_DB_IDS="$DB"$'\n'"db-id-two"
expect "recorded id differs (stale or wrong target) refused" 1 base_pre OM27_DB_CONTAINER_ID=db-id-old
expect "replay container running refused" 1 base_pre STUB_RUNNING="$DB"$'\n'"replay-app-id"
expect "approved app running in PRE_START refused" 1 base_pre STUB_RUNNING="$DB"$'\n'"$APP"
expect "backup running refused" 1 base_pre STUB_RUNNING="$DB"$'\n'"backup-id"
expect "om27op stack (other project, db named auratrade) refused" 1 base_pre \
  STUB_DB_IDENT='/auratrade-db-1|om27op|db' STUB_PSQL='auratrade|aura|7719763446305374246|true'
expect "same database name, other cluster refused (system identifier)" 1 base_pre \
  STUB_PSQL='auratrade|aura|7719763446305374246|true'
expect "rehearsal sentinel present refused" 1 base_pre STUB_PSQL='auratrade|aura|7712023237386952742|false'
expect "wrong database login refused" 1 base_pre STUB_PSQL='auratrade|postgres|7712023237386952742|true'
expect "wrong data volume refused" 1 base_pre STUB_MOUNTS='volume|om27op_pgdata|/var/lib/postgresql/data'
expect "bind mount refused" 1 base_pre STUB_MOUNTS='bind|/host/path|/var/lib/postgresql/data'
expect "flyway 77 when 78 expected refused" 1 base_pre STUB_SCHEMA=77
expect "flyway 79 when 78 expected refused" 1 base_pre STUB_SCHEMA=79
expect "unexpired job lease refused" 1 base_pre STUB_LOCKS=1
expect "free space below the owner's figure refused" 1 base_pre STUB_DF=99
expect "free space at the owner's figure passes" 0 base_pre STUB_DF=100
expect "missing compose file refused" 1 base_pre OM27_COMPOSE_FILES="$WORK/files/absent.yml"
expect "missing recorded db id refused" 1 base_pre OM27_DB_CONTAINER_ID=
expect "missing system identifier refused" 1 base_pre OM27_SYSTEM_ID=
expect "non-numeric system identifier refused" 1 base_pre OM27_SYSTEM_ID=abc
expect "unknown phase refused" 1 base_pre OM27_PHASE=AFTER_IMPORT
expect "missing evidence directory refused" 1 base_pre OM27_EVIDENCE_DIR="$WORK/absent"
expect "cookie jar inside the evidence directory refused" 1 base_pre \
  OM27_COOKIE_JAR="$WORK/evidence/jar.txt"

# ---- ACTIVE_IMPORT ---------------------------------------------------------------------------
expect "ACTIVE_IMPORT: approved app, pinned and UP, passes" 0 base_active
expect "ACTIVE_IMPORT: app stopped refused" 1 base_active STUB_APP_STATE=exited STUB_RUNNING="$DB"
expect "ACTIVE_IMPORT: app with another image refused" 1 base_active STUB_APP_IMAGE=img-replay
expect "ACTIVE_IMPORT: changed app config (jobs or network) refused" 1 base_active \
  STUB_APP_FP_SOURCE='["SPRING_PROFILES_ACTIVE=dev","AURATRADE_JOBS_ENABLED=true"]|auratrade_default|{}'
expect "ACTIVE_IMPORT: unexpected extra running container refused" 1 base_active \
  STUB_RUNNING="$DB"$'\n'"$APP"$'\n'"replay-app-id"
expect "ACTIVE_IMPORT: pinned API not UP refused" 1 base_active STUB_HEALTH='{"status":"DOWN"}'
expect "ACTIVE_IMPORT: pinned API unreachable refused" 1 base_active STUB_CURL_RC=7
expect "ACTIVE_IMPORT: flyway 78 when 84 expected refused" 1 base_active STUB_SCHEMA=78
expect "ACTIVE_IMPORT: unexpired job lease refused" 1 base_active STUB_LOCKS=1
expect "ACTIVE_IMPORT: missing pinned API base refused" 1 base_active OM27_API_BASE=
expect "ACTIVE_IMPORT: missing app fingerprint refused" 1 base_active OM27_APP_FINGERPRINT=

# The cookie jar as a symbolic link is refused where the platform can create one (CI runs it).
: > "$WORK/cookies/real.txt"
ln -s "$WORK/cookies/real.txt" "$WORK/cookies/jarlink.txt" 2>/dev/null || true
if [ -L "$WORK/cookies/jarlink.txt" ]; then
  expect "cookie jar symbolic link refused" 1 base_pre OM27_COOKIE_JAR="$WORK/cookies/jarlink.txt"
else
  echo "note: symbolic-link case not executed here (no symbolic links in this environment); CI runs it"
fi

echo "target-guard fixtures: $pass passed, $fail failed"
[ "$fail" = 0 ]
