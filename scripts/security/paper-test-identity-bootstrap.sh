#!/usr/bin/env bash
# OM-27 disposable identity bootstrap. Creates the paper-test identity marker in the DISPOSABLE
# database only, once, and prints the marker UUID to set as PAPER_TEST_DB_MARKER.
#
#   bash scripts/security/paper-test-identity-bootstrap.sh [container]
#
# Refuses when the marker schema already exists (a marker is never replaced), when the container is
# not the paper-test database, and when the database is not auratrade_paper_test. Nothing here
# touches the master database (service "db", database "auratrade").
set -euo pipefail

CONTAINER="${1:-auratrade-paper-test-paper-test-db-1}"
DB_NAME="auratrade_paper_test"
DB_SUPERUSER="paper_test"
HERE="$(cd "$(dirname "$0")" && pwd)"
SQL="$HERE/paper-test-identity.sql"

fail() { echo "BOOTSTRAP REFUSED: $1" >&2; exit 1; }

[[ "$CONTAINER" == *"paper-test-db"* ]] || fail "container '$CONTAINER' is not the paper-test database"
[[ "$CONTAINER" != *"auratrade-db"* ]] || fail "refusing the master database container"

running="$(docker inspect -f '{{.State.Running}}' "$CONTAINER" 2>/dev/null || echo false)"
[[ "$running" == "true" ]] || fail "container '$CONTAINER' is not running"

db_name="$(docker exec "$CONTAINER" psql -U "$DB_SUPERUSER" -d "$DB_NAME" -tAc 'select current_database()')"
[[ "$db_name" == "$DB_NAME" ]] || fail "connected database is '$db_name', not $DB_NAME"

exists="$(docker exec "$CONTAINER" psql -U "$DB_SUPERUSER" -d "$DB_NAME" -tAc \
  "select to_regnamespace('paper_test_identity') is not null")"
[[ "$exists" == "f" ]] || fail "the marker schema already exists; a marker is never replaced"

MARKER="$(docker exec "$CONTAINER" psql -U "$DB_SUPERUSER" -d "$DB_NAME" -tAc 'select gen_random_uuid()')"
[[ "$MARKER" =~ ^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$ ]] \
  || fail "could not generate a UUID inside the database"

{
  cat "$SQL"
  printf "INSERT INTO paper_test_identity.marker (id, marker) VALUES (1, :'m');\n"
} | docker exec -i "$CONTAINER" psql -v ON_ERROR_STOP=1 -1 -v m="$MARKER" -U "$DB_SUPERUSER" -d "$DB_NAME" >/dev/null

echo "PAPER-TEST IDENTITY CREATED in $DB_NAME"
echo "Set this for the paper-test app (not a secret; it identifies the disposable database):"
echo "PAPER_TEST_DB_MARKER=$MARKER"
