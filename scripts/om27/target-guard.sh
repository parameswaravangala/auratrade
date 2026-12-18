#!/usr/bin/env bash
# OM-27 target guard (runbook P1, ChatGPT comment 10982).
#
# Read-only and fail-closed. It proves, before any write or start, that the
# database it is about to touch is the exact approved target: compose project,
# database container and its identity, data volume, database name and user,
# cluster system identifier, absence of the rehearsal sentinel, quiescence
# (app and backup stopped, no unexpired job lease) and free space. It never
# writes to the database. Its only write is one new evidence file.
#
# Every expected value is required and has no default. A missing, empty or
# non-numeric value refuses. OM27_EXPECT_CONTAINER_ID is optional; when set it
# refuses a container that has been recreated since the value was recorded.
#
# Environment (all required unless marked optional):
#   OM27_COMPOSE_PROJECT   expected compose project name, e.g. auratrade
#   OM27_DB_CONTAINER      expected container name, e.g. auratrade-db-1
#   OM27_DB_VOLUME         expected data volume name, e.g. auratrade_pgdata
#   OM27_DB_NAME           expected database name
#   OM27_DB_USER           expected database login
#   OM27_SYSTEM_ID         expected cluster system identifier (pg_control_system)
#   OM27_MIN_FREE_BYTES    free bytes required on the data path (owner's figure)
#   OM27_EVIDENCE_DIR      existing evidence directory, outside the repository
#   OM27_COOKIE_JAR        cookie jar path; its directory must not be the evidence
#                          directory or inside it
#   OM27_EXPECT_CONTAINER_ID  optional; the container id recorded at P1
#
# Exit 0 only when every check passes; the single write is a new file
# evidence/target-guard-<UTC stamp>-<pid>.txt, created without overwrite.

set -euo pipefail

refuse() { echo "TARGET GUARD REFUSED: $*" >&2; exit 1; }

need() {
  [ -n "${!1:-}" ] || refuse "missing or empty $1 (no defaults: set every expected value explicitly)"
}
for v in OM27_COMPOSE_PROJECT OM27_DB_CONTAINER OM27_DB_VOLUME OM27_DB_NAME OM27_DB_USER \
         OM27_SYSTEM_ID OM27_MIN_FREE_BYTES OM27_EVIDENCE_DIR OM27_COOKIE_JAR; do
  need "$v"
done
[[ "$OM27_SYSTEM_ID" =~ ^[0-9]+$ ]] || refuse "OM27_SYSTEM_ID must be digits"
[[ "$OM27_MIN_FREE_BYTES" =~ ^[0-9]+$ ]] || refuse "OM27_MIN_FREE_BYTES must be digits"

# Evidence and cookie paths must be separate. Both resolved to physical paths.
[ -d "$OM27_EVIDENCE_DIR" ] || refuse "evidence directory does not exist; create it outside the repository first"
ev=$(cd "$OM27_EVIDENCE_DIR" && pwd -P)
cj_dir=$(cd "$(dirname "$OM27_COOKIE_JAR")" 2>/dev/null && pwd -P) || refuse "cookie jar directory does not exist"
case "$cj_dir/" in
  "$ev/"*) refuse "the cookie jar must not be in the evidence directory (separate paths required)" ;;
esac

# Exactly one database container in the approved project (not zero, not two).
ids=$(docker compose -p "$OM27_COMPOSE_PROJECT" ps -q db | tr -d '\r' | grep . || true)
n=$(printf '%s\n' "$ids" | grep -c . || true)
[ "$n" = 1 ] || refuse "expected exactly one db container in project $OM27_COMPOSE_PROJECT, found $n"
id=$ids

if [ -n "${OM27_EXPECT_CONTAINER_ID:-}" ]; then
  [ "$id" = "$OM27_EXPECT_CONTAINER_ID" ] || refuse "container id $id differs from the id recorded at P1 (stale target)"
fi

# Container identity: name, compose project and service labels.
ident=$(docker inspect -f '{{.Name}}|{{index .Config.Labels "com.docker.compose.project"}}|{{index .Config.Labels "com.docker.compose.service"}}' "$id" | tr -d '\r')
[ "$ident" = "/$OM27_DB_CONTAINER|$OM27_COMPOSE_PROJECT|db" ] \
  || refuse "container identity is '$ident', expected '/$OM27_DB_CONTAINER|$OM27_COMPOSE_PROJECT|db'"

# Data volume: exactly one mount on the Postgres data path, and it is the approved volume.
mounts=$(docker inspect -f '{{range .Mounts}}{{.Type}}|{{.Name}}|{{.Destination}}{{"\n"}}{{end}}' "$id" | tr -d '\r')
dest_count=$(printf '%s\n' "$mounts" | grep -c '|/var/lib/postgresql/data$' || true)
[ "$dest_count" = 1 ] || refuse "expected one mount on /var/lib/postgresql/data, found $dest_count"
printf '%s\n' "$mounts" | grep -Fxq "volume|$OM27_DB_VOLUME|/var/lib/postgresql/data" \
  || refuse "data mount is not the approved volume $OM27_DB_VOLUME"

# Quiescence: app and backup not running in this project.
for svc in app backup; do
  running=$(docker ps -q --filter "label=com.docker.compose.project=$OM27_COMPOSE_PROJECT" \
            --filter "label=com.docker.compose.service=$svc" | tr -d '\r' | grep . || true)
  [ -z "$running" ] || refuse "service $svc is running; stop it before the window"
done

# Database identity, run as the approved login against the approved database.
who=$(docker exec "$id" psql -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -v ON_ERROR_STOP=1 -At \
  -c "select current_database()||'|'||current_user||'|'||(select system_identifier::text from pg_control_system())||'|'||(to_regclass('om27_rehearsal_sentinel') is null)" \
  | tr -d '\r') || refuse "database identity query failed"
[ "$who" = "$OM27_DB_NAME|$OM27_DB_USER|$OM27_SYSTEM_ID|true" ] \
  || refuse "database identity is '$who', expected '$OM27_DB_NAME|$OM27_DB_USER|$OM27_SYSTEM_ID|true'"

# Quiescence: no unexpired job lease.
leases=$(docker exec "$id" psql -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -v ON_ERROR_STOP=1 -At \
  -c "select count(*) from job_lock where locked_until > now()" | tr -d '\r') || refuse "lease query failed"
[ "$leases" = 0 ] || refuse "$leases unexpired job lease(s); wait for them to finish"

# Headroom on the data path (the owner's figure; never a default).
free=$(MSYS_NO_PATHCONV=1 docker exec "$id" df -B1 --output=avail /var/lib/postgresql/data | tail -n 1 | tr -d ' \r') \
  || refuse "could not read free space on the data path"
[[ "$free" =~ ^[0-9]+$ ]] || refuse "free space reading '$free' is not a number"
[ "$free" -ge "$OM27_MIN_FREE_BYTES" ] || refuse "free $free bytes is below the required $OM27_MIN_FREE_BYTES"

# One new evidence file, never overwritten.
stamp=$(date -u +%Y%m%dT%H%M%SZ)
out="$ev/target-guard-$stamp-$$.txt"
set -C
{
  echo "om27 target guard PASS $stamp"
  echo "compose_project=$OM27_COMPOSE_PROJECT container=$OM27_DB_CONTAINER container_id=$id"
  echo "volume=$OM27_DB_VOLUME mount=/var/lib/postgresql/data"
  echo "database=$OM27_DB_NAME user=$OM27_DB_USER system_identifier=$OM27_SYSTEM_ID sentinel=absent"
  echo "app_running=no backup_running=no unexpired_leases=0"
  echo "free_bytes=$free required_bytes=$OM27_MIN_FREE_BYTES"
} > "$out" || refuse "cannot write the evidence file $out"
set +C
echo "TARGET GUARD PASS: $OM27_COMPOSE_PROJECT / $OM27_DB_CONTAINER / $OM27_DB_VOLUME; evidence $out"
