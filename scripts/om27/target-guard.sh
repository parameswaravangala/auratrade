#!/usr/bin/env bash
# OM-27 target guard (runbook P1, Step 1 and every write after it; review of PR #253).
#
# Read-only and fail-closed. It refuses unless the live state matches the approved target for the
# named phase. Its only write is one new evidence file, never overwritten.
#
# Phases (OM27_PHASE). Flyway is bound to the phase, never to a caller value.
#   DB_IDENTITY    read-only. The approved database, its volume, login, cluster identifier, sentinel
#                  and Flyway version (78). Other containers may run (the backup may still be up).
#                  Run before the backup is stopped.
#   PRE_START      quiescence. DB_IDENTITY, plus: only the approved database runs, and no app
#                  container of the project exists in any state. No unexpired job lease.
#   APP_STAGED     after `up --no-start --no-deps` created the approved app, before it starts. The
#                  created app is validated in full: id, image, revision label, effective environment
#                  (names, values, and no override of the datasource, Flyway, config or JVM), network,
#                  the database holding the `db` alias on that network, published port, fingerprint.
#                  Only the approved database runs. Flyway 78.
#   ACTIVE_IMPORT  the approved app is running and validated again in full. Its API, at the address
#                  its published port maps to, answers UP. Only the approved database and app run.
#                  Flyway 84. No unexpired job lease.
#
# Containers are enumerated by compose labels (project and service), so a replay container with the
# same labels is counted. A failed or partial enumeration refuses; it is never read as "nothing".
#
# Environment (every value is required; none has a default):
#   OM27_PHASE                 DB_IDENTITY | PRE_START | APP_STAGED | ACTIVE_IMPORT
#   OM27_COMPOSE_PROJECT       expected compose project, e.g. auratrade
#   OM27_DB_CONTAINER          expected database container name, e.g. auratrade-db-1
#   OM27_DB_CONTAINER_ID       the database container id recorded at P1 (full 64-character id)
#   OM27_DB_VOLUME             expected data volume name, e.g. auratrade_pgdata
#   OM27_DB_NAME               expected database name
#   OM27_DB_USER               expected database login
#   OM27_SYSTEM_ID             expected cluster system identifier
#   OM27_MIN_FREE_BYTES        free bytes required on the host drive measured below (the owner figure: 5368709120 proposed, 5 GiB)
#   OM27_HOST_FREE_PATH        a host path on the drive that holds the Docker data disk and the backups folder (C:, as /c in Git Bash); measured with df on the host, not inside the guest
#   OM27_EVIDENCE_DIR          existing evidence directory, outside the repository
#   OM27_COOKIE_JAR            cookie jar path: outside the repository and the evidence directory,
#                              not the default jar, not a symbolic link
#   OM27_API_BASE              the app's mapped loopback address, http://127.0.0.1:8080
#   APP_STAGED and ACTIVE_IMPORT also require:
#   OM27_GIT_REVISION          the approved head (full 40-character id)
#   OM27_APP_CONTAINER_ID      the approved app container id (full 64-character id)
#   OM27_APP_IMAGE_ID          the approved app image id (sha256:...)
#   OM27_APP_FINGERPRINT       sha256 of: docker inspect -f '{{json .Config.Env}}|{{.HostConfig.NetworkMode}}|{{json .HostConfig.PortBindings}}' <app id>

set -euo pipefail

refuse() { echo "TARGET GUARD REFUSED [${OM27_PHASE:-?}]: $*" >&2; exit 1; }
need() { [ -n "${!1:-}" ] || refuse "missing or empty $1 (no defaults: set every expected value explicitly)"; }
digits() { [[ "$1" =~ ^[0-9]+$ ]] || refuse "$2 must be digits"; }
full_id() { [[ "$1" =~ ^[0-9a-f]{64}$ ]] || refuse "$2 must be a full 64-character container id"; }
image_id() { [[ "$1" =~ ^sha256:[0-9a-f]{64}$ ]] || refuse "$2 must be a full sha256 image id"; }
revision() { [[ "$1" =~ ^[0-9a-f]{40}$ ]] || refuse "$2 must be a full 40-character git revision"; }
hex_digest() { [[ "$1" =~ ^[0-9a-f]{64}$ ]] || refuse "$2 must be a sha256 hex digest"; }
# Non-empty lines only. sed exits 0 even when there are none.
nonempty() { printf '%s\n' "$1" | sed '/^[[:space:]]*$/d' | tr -d '\r'; }
count_lines() { if [ -z "$1" ]; then echo 0; else printf '%s\n' "$1" | wc -l | tr -d ' '; fi; }
# True when $1 is $2 or lies inside it (a trailing slash stops "/x/ab" matching "/x/a").
under() { case "$1/" in "$2/"*) return 0 ;; esac; return 1; }

need OM27_PHASE
case "$OM27_PHASE" in
  DB_IDENTITY|PRE_START|APP_STAGED) SCHEMA=78 ;;
  ACTIVE_IMPORT) SCHEMA=84 ;;
  *) refuse "unknown phase '$OM27_PHASE'" ;;
esac
# The app pins apply to the two phases in which the approved app exists.
APP_PINS=0
case "$OM27_PHASE" in APP_STAGED|ACTIVE_IMPORT) APP_PINS=1 ;; esac
# Quiescence (running containers, app enumeration) applies to every phase but DB_IDENTITY.
QUIESCE=1
if [ "$OM27_PHASE" = DB_IDENTITY ]; then QUIESCE=0; fi

for v in OM27_COMPOSE_PROJECT OM27_DB_CONTAINER OM27_DB_CONTAINER_ID OM27_DB_VOLUME OM27_DB_NAME \
         OM27_DB_USER OM27_SYSTEM_ID OM27_MIN_FREE_BYTES OM27_HOST_FREE_PATH OM27_EVIDENCE_DIR OM27_COOKIE_JAR OM27_API_BASE; do
  need "$v"
done
digits "$OM27_SYSTEM_ID" OM27_SYSTEM_ID
digits "$OM27_MIN_FREE_BYTES" OM27_MIN_FREE_BYTES
full_id "$OM27_DB_CONTAINER_ID" OM27_DB_CONTAINER_ID
[[ "$OM27_API_BASE" =~ ^http://127\.0\.0\.1:[0-9]+$ ]] || refuse "OM27_API_BASE must be a loopback http address with a port"
if [ "$APP_PINS" = 1 ]; then
  for v in OM27_GIT_REVISION OM27_APP_CONTAINER_ID OM27_APP_IMAGE_ID OM27_APP_FINGERPRINT; do need "$v"; done
  revision "$OM27_GIT_REVISION" OM27_GIT_REVISION
  full_id "$OM27_APP_CONTAINER_ID" OM27_APP_CONTAINER_ID
  image_id "$OM27_APP_IMAGE_ID" OM27_APP_IMAGE_ID
  hex_digest "$OM27_APP_FINGERPRINT" OM27_APP_FINGERPRINT
fi

# Paths. The evidence directory and the cookie jar are outside the repository, apart from each
# other, and the jar is neither a symbolic link nor the default jar.
here=$(cd "$(dirname "$0")" && pwd -P)
repo=$(cd "$here/../.." && pwd -P)
[ -d "$OM27_EVIDENCE_DIR" ] || refuse "evidence directory does not exist; create it outside the repository first"
ev=$(cd "$OM27_EVIDENCE_DIR" && pwd -P)
under "$ev" "$repo" && refuse "the evidence directory is inside the repository"
cj_dir=$(cd "$(dirname "$OM27_COOKIE_JAR")" 2>/dev/null && pwd -P) || refuse "the cookie jar directory does not exist"
cj="$cj_dir/$(basename "$OM27_COOKIE_JAR")"
under "$cj_dir" "$ev" && refuse "the cookie jar must not be in the evidence directory (separate paths required)"
under "$cj_dir" "$repo" && refuse "the cookie jar must not be inside the repository"
[ ! -L "$OM27_COOKIE_JAR" ] || refuse "the cookie jar is a symbolic link"
home_real=$(cd "${HOME:?HOME is not set}" 2>/dev/null && pwd -P) || refuse "HOME is not a directory"
[ "$cj" != "$home_real/.auratrade/cookies.txt" ] || refuse "the default cookie jar is not allowed; pin a separate jar"

# Containers, by compose labels. Every enumeration must succeed and name exactly the pinned id.
proj_label="com.docker.compose.project=$OM27_COMPOSE_PROJECT"
dball=$(docker ps -aq --no-trunc --filter "label=$proj_label" --filter "label=com.docker.compose.service=db") \
  || refuse "docker ps failed; the database enumeration is unproven"
dball=$(nonempty "$dball")
[ "$(count_lines "$dball")" = 1 ] || refuse "expected exactly one db container for project $OM27_COMPOSE_PROJECT (running or stopped), found $(count_lines "$dball")"
[ "$dball" = "$OM27_DB_CONTAINER_ID" ] || refuse "db container $dball differs from the recorded id (stale or wrong target)"

ident=$(docker inspect -f '{{.Name}}|{{index .Config.Labels "com.docker.compose.project"}}|{{index .Config.Labels "com.docker.compose.service"}}' "$OM27_DB_CONTAINER_ID") \
  || refuse "docker inspect failed for the db container"
[ "$ident" = "/$OM27_DB_CONTAINER|$OM27_COMPOSE_PROJECT|db" ] \
  || refuse "container identity is '$ident', expected '/$OM27_DB_CONTAINER|$OM27_COMPOSE_PROJECT|db'"

mounts=$(docker inspect -f '{{range .Mounts}}{{.Type}}|{{.Name}}|{{.Destination}}{{"\n"}}{{end}}' "$OM27_DB_CONTAINER_ID") \
  || refuse "docker inspect failed for the db mounts"
mounts=$(nonempty "$mounts")
dest_count=$(printf '%s\n' "$mounts" | grep -c '|/var/lib/postgresql/data$' || true)
[ "$dest_count" = 1 ] || refuse "expected one mount on /var/lib/postgresql/data, found $dest_count"
printf '%s\n' "$mounts" | grep -Fxq "volume|$OM27_DB_VOLUME|/var/lib/postgresql/data" \
  || refuse "data mount is not the approved volume $OM27_DB_VOLUME"

# Quiescence: every running container, and the app containers of the project. Not DB_IDENTITY.
if [ "$QUIESCE" = 1 ]; then
  appall=$(docker ps -aq --no-trunc --filter "label=$proj_label" --filter "label=com.docker.compose.service=app") \
    || refuse "docker ps failed; the app enumeration is unproven"
  appall=$(nonempty "$appall")
  if [ "$OM27_PHASE" = PRE_START ]; then
    [ -z "$appall" ] || refuse "an app container of project $OM27_COMPOSE_PROJECT exists ($(count_lines "$appall")); PRE_START must run before the app is created"
  else
    [ "$appall" = "$OM27_APP_CONTAINER_ID" ] \
      || refuse "app containers of project $OM27_COMPOSE_PROJECT are [$(echo $appall)]; expected only the approved app $OM27_APP_CONTAINER_ID"
  fi

  running=$(docker ps -q --no-trunc) || refuse "docker ps failed; quiescence is unproven"
  running=$(nonempty "$running" | sort)
  if [ "$OM27_PHASE" = ACTIVE_IMPORT ]; then
    expected=$(printf '%s\n%s\n' "$OM27_DB_CONTAINER_ID" "$OM27_APP_CONTAINER_ID" | sort)
  else
    expected=$OM27_DB_CONTAINER_ID
  fi
  [ "$running" = "$(nonempty "$expected" | sort)" ] \
    || refuse "running containers are [$(echo $running)], expected [$(echo $expected)]"
fi

# The app, validated in full. APP_STAGED: created and not started. ACTIVE_IMPORT: running.
app_summary=""
if [ "$APP_PINS" = 1 ]; then
  want_state=created
  if [ "$OM27_PHASE" = ACTIVE_IMPORT ]; then want_state=running; fi
  astate=$(docker inspect -f '{{.State.Status}}' "$OM27_APP_CONTAINER_ID") || refuse "docker inspect failed for the app"
  [ "$astate" = "$want_state" ] || refuse "app container is '$astate', expected $want_state for $OM27_PHASE"

  aimg=$(docker inspect -f '{{.Image}}' "$OM27_APP_CONTAINER_ID") || refuse "docker inspect failed for the app image"
  [ "$aimg" = "$OM27_APP_IMAGE_ID" ] || refuse "app image $aimg differs from the approved image"

  arev=$(docker inspect -f '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$OM27_APP_CONTAINER_ID") \
    || refuse "docker inspect failed for the app revision label"
  [ "$arev" = "$OM27_GIT_REVISION" ] || refuse "app image revision '$arev' differs from the approved head"

  # The effective environment, checked by name. Each required setting appears exactly once with the
  # approved value. Nothing may override the datasource, Flyway, the config or the JVM.
  aenv=$(docker inspect -f '{{range .Config.Env}}{{.}}{{"\n"}}{{end}}' "$OM27_APP_CONTAINER_ID") \
    || refuse "docker inspect failed for the app environment"
  aenv=$(nonempty "$aenv")
  env_once() {
    local n
    n=$(printf '%s\n' "$aenv" | grep -c "^$1=" || true)
    [ "$n" = 1 ] || refuse "effective environment has $n entries for $1, expected exactly one"
    printf '%s\n' "$aenv" | grep -Fxq -- "$1=$2" || refuse "effective $1 is not the approved value"
  }
  env_once SPRING_PROFILES_ACTIVE dev
  env_once DB_URL "jdbc:postgresql://db:5432/$OM27_DB_NAME"
  env_once AURATRADE_JOBS_ENABLED false
  env_once AURATRADE_MARKETDATA_UPSTOX_STREAM_ENABLED false
  env_once AURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ENABLED true
  env_once AURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ARCHIVE_ROOT /om27/archives
  env_once AURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ISIN_FILE /om27/quarantine-isins.txt
  nuser=$(printf '%s\n' "$aenv" | grep -c '^DB_USER=' || true)
  if [ "$nuser" != 0 ]; then
    [ "$nuser" = 1 ] && printf '%s\n' "$aenv" | grep -Fxq -- "DB_USER=$OM27_DB_USER" \
      || refuse "effective DB_USER differs from the approved login"
  fi
  # Prefixes that can move the datasource (including Flyway's own), the config, or the JVM. Names
  # only are printed, never values: the environment can hold secrets.
  bad=$(printf '%s\n' "$aenv" | grep -E '^(SPRING_DATASOURCE|SPRING_FLYWAY|FLYWAY_|SPRING_CONFIG|SPRING_APPLICATION_JSON|SPRING_PROFILES_INCLUDE|SPRING_PROFILES_GROUP|JAVA_TOOL_OPTIONS|JDK_JAVA_OPTIONS|_JAVA_OPTIONS|JAVA_OPTS|JAVA_OPTIONS)' || true)
  [ -z "$bad" ] || refuse "effective environment sets overrides that can move the datasource, Flyway, the config or the JVM: $(printf '%s' "$bad" | cut -d= -f1 | tr '\n' ' ')"

  # The network: the app is on the project network only. The approved database is a member, and it
  # is the only container that holds the `db` alias there, so the app's DB_URL resolves to it.
  netname="${OM27_COMPOSE_PROJECT}_default"
  nets=$(docker inspect -f '{{range $k, $v := .NetworkSettings.Networks}}{{$k}}{{"\n"}}{{end}}' "$OM27_APP_CONTAINER_ID") \
    || refuse "docker inspect failed for the app networks"
  nets=$(nonempty "$nets")
  [ "$nets" = "$netname" ] || refuse "app networks are [$(echo $nets)], expected only $netname"
  netmembers=$(docker network inspect -f '{{range $k, $v := .Containers}}{{$k}}{{"\n"}}{{end}}' "$netname") \
    || refuse "docker network inspect failed for $netname"
  netmembers=$(nonempty "$netmembers")
  printf '%s\n' "$netmembers" | grep -Fxq "$OM27_DB_CONTAINER_ID" \
    || refuse "the approved database is not on the app's network"
  dbalias_owners=""
  for m in $netmembers; do
    al=$(docker inspect -f '{{range $k, $v := .NetworkSettings.Networks}}{{if eq $k "'"$netname"'"}}{{range $v.Aliases}}{{.}}{{"\n"}}{{end}}{{end}}{{end}}' "$m") \
      || refuse "docker inspect failed for a member of $netname"
    if printf '%s\n' "$al" | grep -Fxq db; then dbalias_owners="$dbalias_owners $m"; fi
  done
  [ "$(echo $dbalias_owners)" = "$OM27_DB_CONTAINER_ID" ] \
    || refuse "the db alias on $netname belongs to [$(echo $dbalias_owners)], expected only the approved database"

  # The published port: loopback 8080 only. The pinned API address is that mapping, and no other.
  ports=$(docker inspect -f '{{json .HostConfig.PortBindings}}' "$OM27_APP_CONTAINER_ID") \
    || refuse "docker inspect failed for the app ports"
  [ "$ports" = '{"8080/tcp":[{"HostIp":"127.0.0.1","HostPort":"8080"}]}' ] \
    || refuse "the app publishes $ports, expected loopback 127.0.0.1:8080 only"
  [ "$OM27_API_BASE" = "http://127.0.0.1:8080" ] \
    || refuse "OM27_API_BASE must be the app's mapped address http://127.0.0.1:8080"

  # The configuration fingerprint the owner approved (a change detector; the checks above establish
  # safety).
  afp=$(docker inspect -f '{{json .Config.Env}}|{{.HostConfig.NetworkMode}}|{{json .HostConfig.PortBindings}}' "$OM27_APP_CONTAINER_ID") \
    || refuse "docker inspect failed for the app configuration"
  afp_sum=$(printf '%s' "$afp" | sha256sum | cut -d' ' -f1)
  [ "$afp_sum" = "$OM27_APP_FINGERPRINT" ] || refuse "app configuration fingerprint differs from the approved one"

  app_summary="app id=$OM27_APP_CONTAINER_ID state=$astate image=$aimg revision=$arev fingerprint=$afp_sum ports=loopback-8080 env=validated network=$netname db_alias=$OM27_DB_CONTAINER_ID"
fi

# The pinned API, reached at the address the app's port maps to, must answer UP (ACTIVE_IMPORT).
if [ "$OM27_PHASE" = ACTIVE_IMPORT ]; then
  health=$(curl -fsS --max-time 10 "$OM27_API_BASE/actuator/health") || refuse "the pinned API $OM27_API_BASE did not answer"
  printf '%s' "$health" | grep -q '"status":"UP"' || refuse "the pinned API $OM27_API_BASE is not UP"
fi

# Flyway version and database identity, run as the approved login against the approved database.
schema=$(docker exec "$OM27_DB_CONTAINER_ID" psql -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -v ON_ERROR_STOP=1 -At \
  -c "select coalesce(max(version::int),-1) from flyway_schema_history where success and version ~ '^[0-9]+$'" \
  | tr -d '\r') || refuse "flyway version query failed"
[ "$schema" = "$SCHEMA" ] || refuse "flyway version is $schema, expected $SCHEMA for $OM27_PHASE"

who=$(docker exec "$OM27_DB_CONTAINER_ID" psql -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -v ON_ERROR_STOP=1 -At \
  -c "select current_database()||'|'||current_user||'|'||(select system_identifier::text from pg_control_system())||'|'||(to_regclass('om27_rehearsal_sentinel') is null)" \
  | tr -d '\r') || refuse "database identity query failed"
[ "$who" = "$OM27_DB_NAME|$OM27_DB_USER|$OM27_SYSTEM_ID|true" ] \
  || refuse "database identity is '$who', expected '$OM27_DB_NAME|$OM27_DB_USER|$OM27_SYSTEM_ID|true'"

# No unexpired job lease.
leases=$(docker exec "$OM27_DB_CONTAINER_ID" psql -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -v ON_ERROR_STOP=1 -At \
  -c "select count(*) from job_lock where locked_until > now()" | tr -d '\r') || refuse "lease query failed"
[ "$leases" = 0 ] || refuse "$leases unexpired job lease(s); wait for them to finish"

# Headroom, two readings, both required. Physical: the host drive that holds the Docker data disk and
# the backups folder (OM27_HOST_FREE_PATH), read with df on the host. Virtual: the database container's
# own filesystem, which can run out of its capacity independently of C:. Both must be numeric and at
# least the approved minimum; a failure of either probe refuses. The owner's figure, never a default.
[ -d "$OM27_HOST_FREE_PATH" ] || refuse "host free-space path '$OM27_HOST_FREE_PATH' is not a directory"
host_free=$(df -B1 --output=avail "$OM27_HOST_FREE_PATH" | tail -n 1 | tr -d ' \r') \
  || refuse "could not read free space on the host path"
[[ "$host_free" =~ ^[0-9]+$ ]] || refuse "host free space reading '$host_free' is not a number"
[ "$host_free" -ge "$OM27_MIN_FREE_BYTES" ] || refuse "host free $host_free bytes is below the required $OM27_MIN_FREE_BYTES"
guest_free=$(MSYS_NO_PATHCONV=1 docker exec "$OM27_DB_CONTAINER_ID" df -B1 --output=avail /var/lib/postgresql/data | tail -n 1 | tr -d ' \r') \
  || refuse "could not read free space in the database container"
[[ "$guest_free" =~ ^[0-9]+$ ]] || refuse "guest free space reading '$guest_free' is not a number"
[ "$guest_free" -ge "$OM27_MIN_FREE_BYTES" ] || refuse "guest free $guest_free bytes is below the required $OM27_MIN_FREE_BYTES"

# One new evidence file, never overwritten. It holds identifiers and counts, never environment values.
stamp=$(date -u +%Y%m%dT%H%M%SZ)
out="$ev/target-guard-$OM27_PHASE-$stamp-$$.txt"
set -C
{
  echo "om27 target guard PASS $OM27_PHASE $stamp"
  echo "compose_project=$OM27_COMPOSE_PROJECT"
  echo "db=$OM27_DB_CONTAINER id=$OM27_DB_CONTAINER_ID volume=$OM27_DB_VOLUME"
  echo "database=$OM27_DB_NAME user=$OM27_DB_USER system_identifier=$OM27_SYSTEM_ID sentinel=absent"
  echo "flyway_version=$schema"
  if [ "$QUIESCE" = 1 ]; then
    echo "running=[$(echo $running)]"
    echo "app_containers=$(count_lines "$appall")"
  fi
  if [ -n "$app_summary" ]; then echo "$app_summary api=$OM27_API_BASE"; fi
  echo "unexpired_leases=0 host_free_bytes=$host_free guest_free_bytes=$guest_free required_bytes=$OM27_MIN_FREE_BYTES host_path=$OM27_HOST_FREE_PATH"
} > "$out" || refuse "cannot write the evidence file $out"
set +C
echo "TARGET GUARD PASS [$OM27_PHASE]: $OM27_COMPOSE_PROJECT / $OM27_DB_CONTAINER; evidence $out"
