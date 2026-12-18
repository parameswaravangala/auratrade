#!/usr/bin/env bash
# Fixture tests for scripts/om27/target-guard.sh. Stub docker and curl answer from STUB_* variables
# and log every call, so no real container, database, volume or API is touched. Each case must
# refuse (exit 1) or pass (exit 0) as written.

set -uo pipefail

here=$(cd "$(dirname "$0")" && pwd -P)
GUARD="$here/target-guard.sh"
REPO=$(cd "$here/../.." && pwd -P)
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

mkdir -p "$WORK/stub" "$WORK/evidence" "$WORK/cookies" "$WORK/home/.auratrade"
export STUB_LOG="$WORK/calls.log"

cat > "$WORK/stub/docker" <<'STUB'
#!/usr/bin/env bash
echo "docker $*" >> "$STUB_LOG"
case "$1" in
  ps)
    [ "${STUB_PS_RC:-0}" = 0 ] || exit "$STUB_PS_RC"
    case "$*" in
      *"service=db"*) printf '%s\n' "$STUB_DB_ALL" ;;
      *"service=app"*) printf '%s\n' "$STUB_APP_ALL" ;;
      *) printf '%s\n' "$STUB_RUNNING" ;;
    esac ;;
  network)
    case "$*" in *inspect*) printf '%s\n' "$STUB_NET_CONTAINERS" ;; *) exit 2 ;; esac ;;
  inspect)
    case "$*" in
      *Mounts*) printf '%b\n' "$STUB_MOUNTS" ;;
      *opencontainers.image.revision*) printf '%s\n' "$STUB_APP_REVISION" ;;
      *Config.Labels*) printf '%s\n' "$STUB_DB_IDENT" ;;
      *"range .Config.Env"*) printf '%s\n' "$STUB_APP_ENV" ;;
      *Aliases*)
        id=${!#}
        case " $STUB_ALIAS_DB_IDS " in
          *" $id "*) printf 'db\n' ;;
          *) printf 'other\n' ;;
        esac ;;
      *NetworkSettings.Networks*) printf '%s\n' "$STUB_APP_NETS" ;;
      *NetworkMode*) printf '%s' "$STUB_APP_FP_SOURCE" ;;
      *PortBindings*) printf '%s' "$STUB_APP_PORTS" ;;
      *State.Status*) printf '%s\n' "$STUB_APP_STATE" ;;
      *"{{.Image}}"*) printf '%s\n' "$STUB_APP_IMAGE" ;;
      *) exit 2 ;;
    esac ;;
  exec)
    case "$*" in
      *job_lock*) printf '%s\n' "$STUB_LOCKS" ;;
      *flyway_schema_history*) printf '%s\n' "$STUB_SCHEMA" ;;
      *current_database*) printf '%s\n' "$STUB_PSQL" ;;
      *"df -B1"*) printf '%s\n' "$STUB_DF" ;;
      *) exit 2 ;;
    esac ;;
  *) exit 2 ;;
esac
STUB
# Host df: the guard measures the host drive with `df -B1 --output=avail <path>`. The stub answers from
# STUB_HOST_DF; the guest reading (docker exec df) is a separate stub value and must not be used.
cat > "$WORK/stub/df" <<'STUB'
#!/usr/bin/env bash
echo "df $*" >> "$STUB_LOG"
[ -n "${STUB_HOST_DF:-}" ] || exit 2
printf 'Avail\n%s\n' "$STUB_HOST_DF"
STUB
cat > "$WORK/stub/curl" <<'STUB'
#!/usr/bin/env bash
echo "curl $*" >> "$STUB_LOG"
[ "${STUB_CURL_RC:-0}" = 0 ] || exit "$STUB_CURL_RC"
printf '%s' "$STUB_HEALTH"
STUB
chmod +x "$WORK/stub/docker" "$WORK/stub/curl" "$WORK/stub/df"
export PATH="$WORK/stub:$PATH"

# Fixture identifiers: full-length, so the guard's format checks pass for the approved values.
hexrep() { printf "%$2s" '' | tr ' ' "$1"; }
DB=$(hexrep a 64); APP=$(hexrep b 64); REPLAY=$(hexrep c 64); BACKUP=$(hexrep 9 64)
OTHER_DB=$(hexrep 8 64); OTHER_NET=$(hexrep 7 64)
IMG="sha256:$(hexrep d 64)"; IMG_BAD="sha256:$(hexrep e 64)"
REV=$(hexrep f 40); REV_BAD=$(hexrep 1 40)
PORTS_OK='{"8080/tcp":[{"HostIp":"127.0.0.1","HostPort":"8080"}]}'
PORTS_WIDE='{"8080/tcp":[{"HostIp":"0.0.0.0","HostPort":"8080"}]}'
ENV_OK=$'SPRING_PROFILES_ACTIVE=dev\nDB_URL=jdbc:postgresql://db:5432/auratrade\nAURATRADE_JOBS_ENABLED=false\nAURATRADE_MARKETDATA_UPSTOX_STREAM_ENABLED=false\nAURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ENABLED=true\nAURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ARCHIVE_ROOT=/om27/archives\nAURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ISIN_FILE=/om27/quarantine-isins.txt\nSERVER_ADDRESS=0.0.0.0'
ENV_UNSAFE=${ENV_OK/AURATRADE_JOBS_ENABLED=false/AURATRADE_JOBS_ENABLED=true}
ENV_OTHER_DB=$(printf '%s' "$ENV_OK" | sed 's#/auratrade$#/om27op#')
ENV_OTHER_HOST=$(printf '%s' "$ENV_OK" | sed 's#//db:5432#//10.0.0.5:5432#')
ENV_OVERRIDE="$ENV_OK"$'\nSPRING_DATASOURCE_URL=jdbc:postgresql://10.0.0.5:5432/auratrade'
ENV_DUP="$ENV_OK"$'\nAURATRADE_JOBS_ENABLED=true'
ENV_MISSING=$(printf '%s\n' "$ENV_OK" | sed '/HISTORICAL_IDENTITY_ENABLED=true/d')
ENV_OTHER_USER="$ENV_OK"$'\nDB_USER=postgres'

# docker's JSON for Config.Env, then the fingerprint formula the guard and the runbook share.
json_env() { local out="" line; while IFS= read -r line; do out="$out\"$line\","; done <<< "$1"; printf '[%s]' "${out%,}"; }
fp_src() { printf '%s|auratrade_default|%s' "$(json_env "$1")" "$2"; }
fp_of() { printf '%s' "$1" | sha256sum | cut -d' ' -f1; }
FP_SRC_OK=$(fp_src "$ENV_OK" "$PORTS_OK")
APP_FP=$(fp_of "$FP_SRC_OK")

# The approved master target, read before any app runs. No app container exists yet.
base_pre() {
  export OM27_PHASE=PRE_START OM27_COMPOSE_PROJECT=auratrade OM27_DB_CONTAINER=auratrade-db-1 \
    OM27_DB_CONTAINER_ID="$DB" OM27_DB_VOLUME=auratrade_pgdata OM27_DB_NAME=auratrade OM27_DB_USER=aura \
    OM27_SYSTEM_ID=7712023237386952742 OM27_MIN_FREE_BYTES=100 \
    OM27_EVIDENCE_DIR="$WORK/evidence" OM27_COOKIE_JAR="$WORK/cookies/jar.txt" \
    OM27_API_BASE=http://127.0.0.1:8080 HOME="$WORK/home" OM27_HOST_FREE_PATH="$WORK"
  unset OM27_GIT_REVISION OM27_APP_CONTAINER_ID OM27_APP_IMAGE_ID OM27_APP_FINGERPRINT
  export STUB_DB_ALL="$DB" \
    STUB_DB_IDENT='/auratrade-db-1|auratrade|db' \
    STUB_MOUNTS='volume|auratrade_pgdata|/var/lib/postgresql/data' \
    STUB_RUNNING="$DB" STUB_APP_ALL="" \
    STUB_PSQL='auratrade|aura|7712023237386952742|true' \
    STUB_LOCKS=0 STUB_SCHEMA=78 STUB_DF=500 STUB_HOST_DF=500 STUB_PS_RC=0 STUB_CURL_RC=0 STUB_HEALTH='{"status":"UP"}' \
    STUB_APP_STATE=created STUB_APP_IMAGE="$IMG" STUB_APP_REVISION="$REV" \
    STUB_APP_ENV="$ENV_OK" STUB_APP_FP_SOURCE="$FP_SRC_OK" STUB_APP_PORTS="$PORTS_OK" \
    STUB_APP_NETS=auratrade_default STUB_NET_CONTAINERS="$DB" STUB_ALIAS_DB_IDS="$DB"
}

# The approved app created (not started), validated as APP_STAGED.
base_staged() {
  base_pre
  export OM27_PHASE=APP_STAGED OM27_GIT_REVISION="$REV" OM27_APP_CONTAINER_ID="$APP" \
    OM27_APP_IMAGE_ID="$IMG" OM27_APP_FINGERPRINT="$APP_FP"
  export STUB_APP_ALL="$APP"
}

# The approved app running and answering UP at its mapped address, validated as ACTIVE_IMPORT.
base_active() {
  base_staged
  export OM27_PHASE=ACTIVE_IMPORT STUB_SCHEMA=84 STUB_APP_STATE=running \
    STUB_RUNNING="$DB"$'\n'"$APP" STUB_HEALTH='{"status":"UP"}'
}

pass=0; fail=0
expect() { # name, want exit, base function, [VAR=value ...]
  local name=$1 want=$2 base=$3; shift 3
  "$base"
  if [ "$#" -gt 0 ]; then export "$@"; fi
  local got
  bash "$GUARD" >"$WORK/out" 2>"$WORK/err"; got=$?
  if [ "$got" = "$want" ]; then
    pass=$((pass + 1))
  else
    fail=$((fail + 1))
    echo "FAIL $name: exit $got, want $want: $(cat "$WORK/err" "$WORK/out")"
  fi
}
check() { # name, condition result (0 = held)
  if [ "$2" = 0 ]; then pass=$((pass + 1)); else fail=$((fail + 1)); echo "FAIL $1"; fi
}

# ---- DB_IDENTITY: read-only, before the backup is stopped; other containers may run -----------
expect "DB_IDENTITY: approved database passes with the backup still running" 0 base_pre \
  OM27_PHASE=DB_IDENTITY STUB_RUNNING="$DB"$'\n'"$BACKUP"
expect "DB_IDENTITY: a replay app container does not block identity" 0 base_pre \
  OM27_PHASE=DB_IDENTITY STUB_APP_ALL="$REPLAY" STUB_RUNNING="$DB"$'\n'"$REPLAY"
expect "DB_IDENTITY: wrong cluster refused" 1 base_pre OM27_PHASE=DB_IDENTITY \
  STUB_PSQL='auratrade|aura|7719763446305374246|true'
expect "DB_IDENTITY: recorded id differs refused" 1 base_pre OM27_PHASE=DB_IDENTITY OM27_DB_CONTAINER_ID="$OTHER_DB"
expect "DB_IDENTITY: second db container refused" 1 base_pre OM27_PHASE=DB_IDENTITY STUB_DB_ALL="$DB"$'\n'"$OTHER_DB"
expect "DB_IDENTITY: flyway 79 refused" 1 base_pre OM27_PHASE=DB_IDENTITY STUB_SCHEMA=79
expect "DB_IDENTITY: docker ps failure refused" 1 base_pre OM27_PHASE=DB_IDENTITY STUB_PS_RC=1

# ---- PRE_START: database quiescence, no app container yet ---------------------------------------
expect "PRE_START: approved target passes" 0 base_pre
ls "$WORK"/evidence/target-guard-PRE_START-*.txt >/dev/null 2>&1; check "PRE_START: evidence file written" $?
grep -q "label=com.docker.compose.project=auratrade" "$STUB_LOG"; check "containers enumerated by the project label" $?
grep -q "^docker compose" "$STUB_LOG"; [ $? = 1 ]; check "the guard calls no compose command (labels only)" $?

expect "docker ps failure refused (quiescence unproven)" 1 base_pre STUB_PS_RC=1
expect "no db container refused" 1 base_pre STUB_DB_ALL=''
expect "a second, stopped db container refused" 1 base_pre STUB_DB_ALL="$DB"$'\n'"$OTHER_DB"
expect "recorded id differs (stale or wrong target) refused" 1 base_pre OM27_DB_CONTAINER_ID="$OTHER_DB"
expect "replay container running refused" 1 base_pre STUB_RUNNING="$DB"$'\n'"$REPLAY"
expect "backup running refused" 1 base_pre STUB_RUNNING="$DB"$'\n'"$BACKUP"
expect "app container already created refused in PRE_START" 1 base_pre STUB_APP_ALL="$APP"
expect "stopped replay container with app labels refused" 1 base_pre STUB_APP_ALL="$REPLAY"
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
expect "host C: free space below the owner's figure refused" 1 base_pre STUB_HOST_DF=99
expect "host C: free space at the owner's figure passes" 0 base_pre STUB_HOST_DF=100
expect "low guest reading refused even with ample host space" 1 base_pre STUB_DF=1 STUB_HOST_DF=500
expect "guest at the threshold and host at the threshold passes" 0 base_pre STUB_DF=100 STUB_HOST_DF=100
expect "guest free-space reading that is not a number refused" 1 base_pre STUB_DF=unknown
expect "guest df failure refused" 1 base_pre STUB_DF=
expect "ample guest reading does not rescue low host C: space" 1 base_pre STUB_DF=999999999999 STUB_HOST_DF=99
expect "host free-space path that is not a directory refused" 1 base_pre OM27_HOST_FREE_PATH=/nonexistent/om27-host-path
expect "missing host free-space path pin refused" 1 base_pre OM27_HOST_FREE_PATH=
expect "host df failure refused" 1 base_pre STUB_HOST_DF=
expect "non-numeric host reading refused" 1 base_pre STUB_HOST_DF=unknown
expect "missing recorded db id refused" 1 base_pre OM27_DB_CONTAINER_ID=
expect "short db id (not a full container id) refused" 1 base_pre OM27_DB_CONTAINER_ID=db-id-approved
expect "non-numeric system identifier refused" 1 base_pre OM27_SYSTEM_ID=abc
expect "unknown phase refused" 1 base_pre OM27_PHASE=AFTER_IMPORT
expect "missing evidence directory refused" 1 base_pre OM27_EVIDENCE_DIR="$WORK/absent"
expect "evidence directory inside the repository refused" 1 base_pre OM27_EVIDENCE_DIR="$REPO/docs"
expect "cookie jar inside the evidence directory refused" 1 base_pre OM27_COOKIE_JAR="$WORK/evidence/jar.txt"
expect "cookie jar inside the repository refused" 1 base_pre OM27_COOKIE_JAR="$REPO/docs/jar.txt"
expect "default cookie jar refused" 1 base_pre OM27_COOKIE_JAR="$WORK/home/.auratrade/cookies.txt"
expect "API base that is not loopback refused" 1 base_pre OM27_API_BASE=http://10.0.0.5:8080
expect "missing API base refused" 1 base_pre OM27_API_BASE=

# The cookie jar as a symbolic link is refused where the platform can create one (CI runs it).
: > "$WORK/cookies/real.txt"
ln -s "$WORK/cookies/real.txt" "$WORK/cookies/jarlink.txt" 2>/dev/null || true
if [ -L "$WORK/cookies/jarlink.txt" ]; then
  expect "cookie jar symbolic link refused" 1 base_pre OM27_COOKIE_JAR="$WORK/cookies/jarlink.txt"
else
  echo "note: symbolic-link case not executed here (no symbolic links in this environment); CI runs it"
fi

# ---- APP_STAGED: the created app, validated in full before it starts ----------------------------
expect "APP_STAGED: approved created app passes" 0 base_staged
ls "$WORK"/evidence/target-guard-APP_STAGED-*.txt >/dev/null 2>&1; check "APP_STAGED: evidence file written" $?

expect "APP_STAGED: app already running refused" 1 base_staged STUB_APP_STATE=running STUB_RUNNING="$DB"$'\n'"$APP"
expect "APP_STAGED: app with another image refused" 1 base_staged STUB_APP_IMAGE="$IMG_BAD"
expect "APP_STAGED: app with another revision label refused" 1 base_staged STUB_APP_REVISION="$REV_BAD"
expect "APP_STAGED: revision pin not a full git id refused" 1 base_staged OM27_GIT_REVISION=abc
expect "APP_STAGED: app id not a full container id refused" 1 base_staged OM27_APP_CONTAINER_ID=app-id-approved
expect "APP_STAGED: fingerprint pin not a sha256 digest refused" 1 base_staged OM27_APP_FINGERPRINT=approved
expect "APP_STAGED: pinned app id absent (another app present) refused" 1 base_staged \
  OM27_APP_CONTAINER_ID="$REPLAY" STUB_APP_ALL="$APP"
expect "APP_STAGED: two app containers of the project refused" 1 base_staged STUB_APP_ALL="$APP"$'\n'"$REPLAY"
expect "APP_STAGED: extra running container refused" 1 base_staged STUB_RUNNING="$DB"$'\n'"$REPLAY"
expect "APP_STAGED: flyway 84 when 78 expected refused" 1 base_staged STUB_SCHEMA=84
expect "APP_STAGED: API base not the mapped address refused" 1 base_staged OM27_API_BASE=http://127.0.0.1:8081

# A changed configuration is refused by its environment even when the pinned fingerprint matches it.
expect "APP_STAGED: jobs on refused (env changed, pin not updated)" 1 base_staged \
  STUB_APP_ENV="$ENV_UNSAFE"
expect "APP_STAGED: unsafe config with a matching pinned fingerprint refused" 1 base_staged \
  STUB_APP_ENV="$ENV_UNSAFE" STUB_APP_FP_SOURCE="$(fp_src "$ENV_UNSAFE" "$PORTS_OK")" \
  OM27_APP_FINGERPRINT="$(fp_of "$(fp_src "$ENV_UNSAFE" "$PORTS_OK")")"
expect "APP_STAGED: datasource override with a matching fingerprint refused" 1 base_staged \
  STUB_APP_ENV="$ENV_OVERRIDE" STUB_APP_FP_SOURCE="$(fp_src "$ENV_OVERRIDE" "$PORTS_OK")" \
  OM27_APP_FINGERPRINT="$(fp_of "$(fp_src "$ENV_OVERRIDE" "$PORTS_OK")")"
expect "APP_STAGED: DB_URL to another database refused" 1 base_staged \
  STUB_APP_ENV="$ENV_OTHER_DB" STUB_APP_FP_SOURCE="$(fp_src "$ENV_OTHER_DB" "$PORTS_OK")" \
  OM27_APP_FINGERPRINT="$(fp_of "$(fp_src "$ENV_OTHER_DB" "$PORTS_OK")")"
expect "APP_STAGED: DB_URL to another host refused" 1 base_staged \
  STUB_APP_ENV="$ENV_OTHER_HOST" STUB_APP_FP_SOURCE="$(fp_src "$ENV_OTHER_HOST" "$PORTS_OK")" \
  OM27_APP_FINGERPRINT="$(fp_of "$(fp_src "$ENV_OTHER_HOST" "$PORTS_OK")")"
expect "APP_STAGED: duplicate jobs setting refused" 1 base_staged \
  STUB_APP_ENV="$ENV_DUP" STUB_APP_FP_SOURCE="$(fp_src "$ENV_DUP" "$PORTS_OK")" \
  OM27_APP_FINGERPRINT="$(fp_of "$(fp_src "$ENV_DUP" "$PORTS_OK")")"
expect "APP_STAGED: missing historical-identity setting refused" 1 base_staged \
  STUB_APP_ENV="$ENV_MISSING" STUB_APP_FP_SOURCE="$(fp_src "$ENV_MISSING" "$PORTS_OK")" \
  OM27_APP_FINGERPRINT="$(fp_of "$(fp_src "$ENV_MISSING" "$PORTS_OK")")"
expect "APP_STAGED: another database login refused" 1 base_staged \
  STUB_APP_ENV="$ENV_OTHER_USER" STUB_APP_FP_SOURCE="$(fp_src "$ENV_OTHER_USER" "$PORTS_OK")" \
  OM27_APP_FINGERPRINT="$(fp_of "$(fp_src "$ENV_OTHER_USER" "$PORTS_OK")")"

expect "APP_STAGED: app on another network refused" 1 base_staged STUB_APP_NETS=om27op_default
expect "APP_STAGED: database not on the app's network refused" 1 base_staged STUB_NET_CONTAINERS="$OTHER_NET"
expect "APP_STAGED: app published on all interfaces refused" 1 base_staged \
  STUB_APP_PORTS="$PORTS_WIDE" STUB_APP_FP_SOURCE="$(fp_src "$ENV_OK" "$PORTS_WIDE")" \
  OM27_APP_FINGERPRINT="$(fp_of "$(fp_src "$ENV_OK" "$PORTS_WIDE")")"
expect "APP_STAGED: configuration changed after approval refused (fingerprint)" 1 base_staged \
  STUB_APP_FP_SOURCE="$FP_SRC_OK|changed"

# Flyway and JVM overrides: each one is refused even with a fingerprint that matches it.
ENV_FLYWAY="$ENV_OK"$'\nSPRING_FLYWAY_URL=jdbc:postgresql://10.0.0.5:5432/auratrade'
ENV_FLYWAY_BARE="$ENV_OK"$'\nFLYWAY_URL=jdbc:postgresql://10.0.0.5:5432/auratrade'
ENV_JVM="$ENV_OK"$'\nJAVA_TOOL_OPTIONS=-Dspring.datasource.url=jdbc:postgresql://10.0.0.5/auratrade'
ENV_PROFILE_INCLUDE="$ENV_OK"$'\nSPRING_PROFILES_INCLUDE=unsafe'
for pair in "SPRING_FLYWAY_URL:$ENV_FLYWAY" "FLYWAY_URL:$ENV_FLYWAY_BARE" "JAVA_TOOL_OPTIONS:$ENV_JVM" "SPRING_PROFILES_INCLUDE:$ENV_PROFILE_INCLUDE"; do
  label=${pair%%:*}; envlines=${pair#*:}
  expect "APP_STAGED: $label override with a matching fingerprint refused" 1 base_staged \
    STUB_APP_ENV="$envlines" STUB_APP_FP_SOURCE="$(fp_src "$envlines" "$PORTS_OK")" \
    OM27_APP_FINGERPRINT="$(fp_of "$(fp_src "$envlines" "$PORTS_OK")")"
done

# The db alias on the project network must belong to the approved database, and only to it.
expect "APP_STAGED: another container also holds the db alias refused" 1 base_staged \
  STUB_ALIAS_DB_IDS="$DB $OTHER_NET" STUB_NET_CONTAINERS="$DB"$'\n'"$OTHER_NET"
expect "APP_STAGED: pinned database without the db alias refused" 1 base_staged \
  STUB_ALIAS_DB_IDS="$OTHER_NET" STUB_NET_CONTAINERS="$DB"$'\n'"$OTHER_NET"

# ---- ACTIVE_IMPORT: the approved app running, validated again, API UP at its mapped address -----
expect "ACTIVE_IMPORT: approved app, pinned and UP, passes" 0 base_active
ls "$WORK"/evidence/target-guard-ACTIVE_IMPORT-*.txt >/dev/null 2>&1; check "ACTIVE_IMPORT: evidence file written" $?

expect "ACTIVE_IMPORT: app stopped refused" 1 base_active STUB_APP_STATE=exited STUB_RUNNING="$DB"
expect "ACTIVE_IMPORT: app with another image refused" 1 base_active STUB_APP_IMAGE="$IMG_BAD"
expect "ACTIVE_IMPORT: changed app environment refused" 1 base_active STUB_APP_ENV="$ENV_UNSAFE"
expect "ACTIVE_IMPORT: changed fingerprint alone refused" 1 base_active STUB_APP_FP_SOURCE="$FP_SRC_OK|x"
expect "ACTIVE_IMPORT: extra running container refused" 1 base_active \
  STUB_RUNNING="$DB"$'\n'"$APP"$'\n'"$REPLAY"
expect "ACTIVE_IMPORT: pinned API not UP refused" 1 base_active STUB_HEALTH='{"status":"DOWN"}'
expect "ACTIVE_IMPORT: pinned API unreachable refused" 1 base_active STUB_CURL_RC=7
expect "ACTIVE_IMPORT: other API answering UP refused (not the mapped address)" 1 base_active \
  OM27_API_BASE=http://127.0.0.1:8081
expect "ACTIVE_IMPORT: flyway 78 when 84 expected refused" 1 base_active STUB_SCHEMA=78
expect "ACTIVE_IMPORT: unexpired job lease refused" 1 base_active STUB_LOCKS=1
expect "ACTIVE_IMPORT: missing pinned API base refused" 1 base_active OM27_API_BASE=
expect "ACTIVE_IMPORT: missing app fingerprint refused" 1 base_active OM27_APP_FINGERPRINT=
expect "ACTIVE_IMPORT: app published on all interfaces refused" 1 base_active \
  STUB_APP_PORTS="$PORTS_WIDE" STUB_APP_FP_SOURCE="$(fp_src "$ENV_OK" "$PORTS_WIDE")" \
  OM27_APP_FINGERPRINT="$(fp_of "$(fp_src "$ENV_OK" "$PORTS_WIDE")")"

echo "target-guard fixtures: $pass passed, $fail failed"
[ "$fail" = 0 ]
