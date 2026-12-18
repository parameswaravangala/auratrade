#!/usr/bin/env bash
# OM-27 target guard (runbook P1 and the active-import phase; review of PR #253).
#
# Read-only and fail-closed. It refuses unless the live state matches the approved target
# for the named phase. Its only write is one new evidence file, never overwritten.
#
# Phases (OM27_PHASE):
#   PRE_START      writers stopped. The only running container is the approved database.
#                  Flyway is at OM27_EXPECT_SCHEMA (78, the pre-migration baseline).
#   ACTIVE_IMPORT  the approved app is running, pinned by container id, image id and a config
#                  fingerprint, and answers its pinned API as UP. The only running containers
#                  are the approved database and app. Flyway is at OM27_EXPECT_SCHEMA (84).
#                  No unexpired job lease.
#
# Every Docker, Compose, psql and curl call is checked. A failed or partial enumeration refuses;
# it is never read as "nothing running". Every compose call uses the explicit OM27_COMPOSE_FILES
# and OM27_COMPOSE_PROJECT, never an implicit project. Every expected value is required; none has
# a default.
#
# Environment:
#   OM27_PHASE                 PRE_START | ACTIVE_IMPORT
#   OM27_COMPOSE_PROJECT       expected compose project, e.g. auratrade
#   OM27_COMPOSE_FILES         comma-separated compose files, e.g. docker-compose.yml,docker-compose.om27.yml
#   OM27_DB_CONTAINER          expected database container name, e.g. auratrade-db-1
#   OM27_DB_CONTAINER_ID       the database container id recorded at P1 (required; the stale-target check)
#   OM27_DB_VOLUME             expected data volume name, e.g. auratrade_pgdata
#   OM27_DB_NAME               expected database name
#   OM27_DB_USER               expected database login
#   OM27_SYSTEM_ID             expected cluster system identifier
#   OM27_EXPECT_SCHEMA         expected Flyway version (78 before migration, 84 before import)
#   OM27_MIN_FREE_BYTES        free bytes required on the data path (the owner's figure)
#   OM27_EVIDENCE_DIR          existing evidence directory, outside the repository
#   OM27_COOKIE_JAR            cookie jar path; not a symbolic link, not inside OM27_EVIDENCE_DIR
#   ACTIVE_IMPORT only:
#   OM27_APP_CONTAINER_ID      the approved app container id
#   OM27_APP_IMAGE_ID          the approved app image id
#   OM27_APP_FINGERPRINT       sha256 of: docker inspect -f '{{json .Config.Env}}|{{.HostConfig.NetworkMode}}|{{json .HostConfig.PortBindings}}' <app id>
#   OM27_API_BASE              the pinned backend, e.g. http://127.0.0.1:8080

set -euo pipefail

refuse() { echo "TARGET GUARD REFUSED [${OM27_PHASE:-?}]: $*" >&2; exit 1; }
need() { [ -n "${!1:-}" ] || refuse "missing or empty $1 (no defaults: set every expected value explicitly)"; }
digits() { [[ "$1" =~ ^[0-9]+$ ]] || refuse "$2 must be digits"; }
# Non-empty lines of a captured list. sed exits 0 even when there are none.
nonempty() { printf '%s\n' "$1" | sed '/^[[:space:]]*$/d' | tr -d '\r'; }

need OM27_PHASE
case "$OM27_PHASE" in PRE_START|ACTIVE_IMPORT) ;; *) refuse "unknown phase '$OM27_PHASE'" ;; esac
for v in OM27_COMPOSE_PROJECT OM27_COMPOSE_FILES OM27_DB_CONTAINER OM27_DB_CONTAINER_ID OM27_DB_VOLUME \
         OM27_DB_NAME OM27_DB_USER OM27_SYSTEM_ID OM27_EXPECT_SCHEMA OM27_MIN_FREE_BYTES \
         OM27_EVIDENCE_DIR OM27_COOKIE_JAR; do
  need "$v"
done
digits "$OM27_SYSTEM_ID" OM27_SYSTEM_ID
digits "$OM27_EXPECT_SCHEMA" OM27_EXPECT_SCHEMA
digits "$OM27_MIN_FREE_BYTES" OM27_MIN_FREE_BYTES
if [ "$OM27_PHASE" = ACTIVE_IMPORT ]; then
  for v in OM27_APP_CONTAINER_ID OM27_APP_IMAGE_ID OM27_APP_FINGERPRINT OM27_API_BASE; do need "$v"; done
fi

# Evidence and cookie paths: separate, and the jar is not a symbolic link.
[ -d "$OM27_EVIDENCE_DIR" ] || refuse "evidence directory does not exist; create it outside the repository first"
ev=$(cd "$OM27_EVIDENCE_DIR" && pwd -P)
cj_dir=$(cd "$(dirname "$OM27_COOKIE_JAR")" 2>/dev/null && pwd -P) || refuse "cookie jar directory does not exist"
case "$cj_dir/" in "$ev/"*) refuse "the cookie jar must not be in the evidence directory (separate paths required)" ;; esac
[ ! -L "$OM27_COOKIE_JAR" ] || refuse "the cookie jar is a symbolic link"

# Compose: explicit project and files; each file must exist.
IFS=',' read -r -a compose_files <<< "$OM27_COMPOSE_FILES"
[ "${#compose_files[@]}" -gt 0 ] || refuse "OM27_COMPOSE_FILES lists no file"
compose_args=()
for f in "${compose_files[@]}"; do
  [ -f "$f" ] || refuse "compose file not found: $f"
  compose_args+=(-f "$f")
done
compose() { docker compose -p "$OM27_COMPOSE_PROJECT" "${compose_args[@]}" "$@"; }

# 1. The database container: exactly one, equal to the recorded id.
dbids=$(compose ps -q db) || refuse "docker compose could not enumerate the db service; quiescence and target are unproven"
n=$(nonempty "$dbids" | wc -l | tr -d ' ')
[ "$n" = 1 ] || refuse "expected exactly one db container in project $OM27_COMPOSE_PROJECT, found $n"
dbid=$(nonempty "$dbids")
[ "$dbid" = "$OM27_DB_CONTAINER_ID" ] || refuse "db container id $dbid differs from the recorded id (stale or wrong target)"

ident=$(docker inspect -f '{{.Name}}|{{index .Config.Labels "com.docker.compose.project"}}|{{index .Config.Labels "com.docker.compose.service"}}' "$dbid") \
  || refuse "docker inspect failed for the db container"
[ "$ident" = "/$OM27_DB_CONTAINER|$OM27_COMPOSE_PROJECT|db" ] \
  || refuse "container identity is '$ident', expected '/$OM27_DB_CONTAINER|$OM27_COMPOSE_PROJECT|db'"

mounts=$(docker inspect -f '{{range .Mounts}}{{.Type}}|{{.Name}}|{{.Destination}}{{"\n"}}{{end}}' "$dbid") \
  || refuse "docker inspect failed for the db mounts"
mounts=$(nonempty "$mounts")
dest_count=$(printf '%s\n' "$mounts" | grep -c '|/var/lib/postgresql/data$' || true)
[ "$dest_count" = 1 ] || refuse "expected one mount on /var/lib/postgresql/data, found $dest_count"
printf '%s\n' "$mounts" | grep -Fxq "volume|$OM27_DB_VOLUME|/var/lib/postgresql/data" \
  || refuse "data mount is not the approved volume $OM27_DB_VOLUME"

# 2. Quiescence: every running container, not a filtered subset.
running=$(docker ps -q --no-trunc) || refuse "docker ps failed; quiescence is unproven"
running=$(nonempty "$running" | sort)
if [ "$OM27_PHASE" = PRE_START ]; then
  expected=$dbid
else
  expected=$(printf '%s\n%s\n' "$dbid" "$OM27_APP_CONTAINER_ID" | sort)
fi
expected=$(nonempty "$expected" | sort)
[ "$running" = "$expected" ] || refuse "running containers are [$(echo $running)], expected [$(echo $expected)]"

# 3. The app (ACTIVE_IMPORT): running, pinned image, pinned config, pinned API answering UP.
if [ "$OM27_PHASE" = ACTIVE_IMPORT ]; then
  astate=$(docker inspect -f '{{.State.Status}}' "$OM27_APP_CONTAINER_ID") || refuse "docker inspect failed for the app"
  [ "$astate" = running ] || refuse "app container is '$astate', expected running"
  aimg=$(docker inspect -f '{{.Image}}' "$OM27_APP_CONTAINER_ID") || refuse "docker inspect failed for the app image"
  [ "$aimg" = "$OM27_APP_IMAGE_ID" ] || refuse "app image $aimg differs from the approved image"
  afp=$(docker inspect -f '{{json .Config.Env}}|{{.HostConfig.NetworkMode}}|{{json .HostConfig.PortBindings}}' "$OM27_APP_CONTAINER_ID") \
    || refuse "docker inspect failed for the app configuration"
  afp_sum=$(printf '%s' "$afp" | sha256sum | cut -d' ' -f1)
  [ "$afp_sum" = "$OM27_APP_FINGERPRINT" ] || refuse "app configuration fingerprint differs from the approved one (env, network or ports changed)"
  health=$(curl -fsS --max-time 10 "$OM27_API_BASE/actuator/health") || refuse "the pinned API $OM27_API_BASE did not answer"
  printf '%s' "$health" | grep -q '"status":"UP"' || refuse "the pinned API $OM27_API_BASE is not UP"
fi

# 4. Flyway version and database identity, run as the approved login against the approved database.
schema=$(docker exec "$dbid" psql -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -v ON_ERROR_STOP=1 -At \
  -c "select coalesce(max(version::int),-1) from flyway_schema_history where success and version ~ '^[0-9]+$'" \
  | tr -d '\r') || refuse "flyway version query failed"
[ "$schema" = "$OM27_EXPECT_SCHEMA" ] || refuse "flyway version is $schema, expected $OM27_EXPECT_SCHEMA for $OM27_PHASE"

who=$(docker exec "$dbid" psql -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -v ON_ERROR_STOP=1 -At \
  -c "select current_database()||'|'||current_user||'|'||(select system_identifier::text from pg_control_system())||'|'||(to_regclass('om27_rehearsal_sentinel') is null)" \
  | tr -d '\r') || refuse "database identity query failed"
[ "$who" = "$OM27_DB_NAME|$OM27_DB_USER|$OM27_SYSTEM_ID|true" ] \
  || refuse "database identity is '$who', expected '$OM27_DB_NAME|$OM27_DB_USER|$OM27_SYSTEM_ID|true'"

# 5. Quiescence: no unexpired job lease.
leases=$(docker exec "$dbid" psql -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -v ON_ERROR_STOP=1 -At \
  -c "select count(*) from job_lock where locked_until > now()" | tr -d '\r') || refuse "lease query failed"
[ "$leases" = 0 ] || refuse "$leases unexpired job lease(s); wait for them to finish"

# 6. Headroom on the data path: the owner's figure, never a default.
free=$(MSYS_NO_PATHCONV=1 docker exec "$dbid" df -B1 --output=avail /var/lib/postgresql/data | tail -n 1 | tr -d ' \r') \
  || refuse "could not read free space on the data path"
[[ "$free" =~ ^[0-9]+$ ]] || refuse "free space reading '$free' is not a number"
[ "$free" -ge "$OM27_MIN_FREE_BYTES" ] || refuse "free $free bytes is below the required $OM27_MIN_FREE_BYTES"

# One new evidence file, never overwritten.
stamp=$(date -u +%Y%m%dT%H%M%SZ)
out="$ev/target-guard-$OM27_PHASE-$stamp-$$.txt"
set -C
{
  echo "om27 target guard PASS $OM27_PHASE $stamp"
  echo "compose_project=$OM27_COMPOSE_PROJECT compose_files=$OM27_COMPOSE_FILES"
  echo "db=$OM27_DB_CONTAINER id=$dbid volume=$OM27_DB_VOLUME"
  echo "database=$OM27_DB_NAME user=$OM27_DB_USER system_identifier=$OM27_SYSTEM_ID sentinel=absent"
  echo "flyway_version=$schema"
  echo "running=[$(echo $running)]"
  if [ "$OM27_PHASE" = ACTIVE_IMPORT ]; then
    echo "app id=$OM27_APP_CONTAINER_ID image=$OM27_APP_IMAGE_ID fingerprint=$OM27_APP_FINGERPRINT api=$OM27_API_BASE status=UP"
  fi
  echo "unexpired_leases=0 free_bytes=$free required_bytes=$OM27_MIN_FREE_BYTES"
} > "$out" || refuse "cannot write the evidence file $out"
set +C
echo "TARGET GUARD PASS [$OM27_PHASE]: $OM27_COMPOSE_PROJECT / $OM27_DB_CONTAINER / $OM27_DB_VOLUME; evidence $out"
