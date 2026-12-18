#!/usr/bin/env bash
# Fixture tests for scripts/om27/target-guard.sh. A stub docker answers from
# STUB_* variables, so no real container, database or volume is touched.
# Each case must refuse (exit 1) or pass (exit 0) as written.

set -uo pipefail

here=$(cd "$(dirname "$0")" && pwd -P)
GUARD="$here/target-guard.sh"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

mkdir -p "$WORK/stub" "$WORK/evidence" "$WORK/cookies"
cat > "$WORK/stub/docker" <<'STUB'
#!/usr/bin/env bash
case "$1" in
  compose) printf '%b\n' "$STUB_PS_IDS" ;;
  inspect)
    case "$*" in
      *Mounts*) printf '%b\n' "$STUB_MOUNTS" ;;
      *) printf '%s\n' "$STUB_INSPECT" ;;
    esac ;;
  ps) printf '%s' "$STUB_RUNNING" ;;
  exec)
    case "$*" in
      *job_lock*) printf '%s\n' "$STUB_LOCKS" ;;
      *current_database*) printf '%s\n' "$STUB_PSQL" ;;
      *df*) printf '%s\n' "$STUB_DF" ;;
      *) exit 2 ;;
    esac ;;
  *) exit 2 ;;
esac
STUB
chmod +x "$WORK/stub/docker"
export PATH="$WORK/stub:$PATH"

# The master as read on 18 Dec 2026, used as the approved target.
base() {
  export OM27_COMPOSE_PROJECT=auratrade OM27_DB_CONTAINER=auratrade-db-1 \
         OM27_DB_VOLUME=auratrade_pgdata OM27_DB_NAME=auratrade OM27_DB_USER=aura \
         OM27_SYSTEM_ID=7712023237386952742 OM27_MIN_FREE_BYTES=100 \
         OM27_EVIDENCE_DIR="$WORK/evidence" OM27_COOKIE_JAR="$WORK/cookies/jar.txt"
  unset OM27_EXPECT_CONTAINER_ID
  export STUB_PS_IDS='cid1' \
         STUB_INSPECT='/auratrade-db-1|auratrade|db' \
         STUB_MOUNTS='volume|auratrade_pgdata|/var/lib/postgresql/data' \
         STUB_RUNNING='' \
         STUB_PSQL='auratrade|aura|7712023237386952742|true' \
         STUB_LOCKS=0 \
         STUB_DF=500
}

pass=0; fail=0
expect() { # name, want exit, [extra env assignments...]
  local name=$1 want=$2; shift 2
  base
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

# Happy path: the approved master target passes and writes one evidence file.
expect "approved target passes" 0
ls "$WORK"/evidence/target-guard-*.txt >/dev/null 2>&1 && pass=$((pass+1)) || { fail=$((fail+1)); echo "FAIL evidence file not written"; }

# The om27op false pass: a disposable stack whose database is also named
# auratrade, in another compose project, with the sentinel absent. The old
# guard passed it; the project and cluster identity must refuse it.
expect "om27op disposable stack refused (project)" 1 \
  STUB_INSPECT='/auratrade-db-1|om27op|db' \
  STUB_PSQL='auratrade|aura|7719763446305374246|true'
expect "same database name, other cluster refused (system identifier)" 1 \
  STUB_PSQL='auratrade|aura|7719763446305374246|true'
expect "rehearsal sentinel present refused" 1 \
  STUB_PSQL='auratrade|aura|7712023237386952742|false'
expect "wrong database login refused" 1 \
  STUB_PSQL='auratrade|postgres|7712023237386952742|true'
expect "wrong data volume refused" 1 \
  STUB_MOUNTS='volume|om27op_pgdata|/var/lib/postgresql/data'
expect "bind mount instead of the volume refused" 1 \
  STUB_MOUNTS='bind|/host/path|/var/lib/postgresql/data'
expect "two db containers refused" 1 STUB_PS_IDS='cid1\ncid2'
expect "no db container refused" 1 STUB_PS_IDS=''
expect "recreated container refused (stale target)" 1 OM27_EXPECT_CONTAINER_ID=cid-old
expect "recorded container id still matching passes" 0 OM27_EXPECT_CONTAINER_ID=cid1
expect "app running refused" 1 STUB_RUNNING='cid-app'
expect "unexpired job lease refused" 1 STUB_LOCKS=1
expect "free space below the owner's figure refused" 1 STUB_DF=99
expect "free space at the owner's figure passes" 0 STUB_DF=100
expect "missing expected database refused" 1 OM27_DB_NAME=
expect "missing system identifier refused" 1 OM27_SYSTEM_ID=
expect "non-numeric system identifier refused" 1 OM27_SYSTEM_ID=abc
expect "missing free-space figure refused" 1 OM27_MIN_FREE_BYTES=
expect "missing evidence directory refused" 1 OM27_EVIDENCE_DIR="$WORK/absent"
expect "cookie jar inside the evidence directory refused" 1 \
  OM27_COOKIE_JAR="$WORK/evidence/jar.txt"

echo "target-guard fixtures: $pass passed, $fail failed"
[ "$fail" = 0 ]
