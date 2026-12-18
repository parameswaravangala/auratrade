#!/usr/bin/env bash
# Fixture tests for scripts/om27/window-pins.sh: every pin required, canonical evidence path outside
# the repository, full database id, and the app pins read from evidence. No Docker is needed.

set -uo pipefail

here=$(cd "$(dirname "$0")" && pwd -P)
PINS="$here/window-pins.sh"
REPO=$(cd "$here/../.." && pwd -P)
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/evidence"

DB=$(printf 'a%.0s' $(seq 1 64))
APP=$(printf 'b%.0s' $(seq 1 64))
REV=$(printf 'f%.0s' $(seq 1 40))
FP=$(printf 'c%.0s' $(seq 1 64))

base() {
  export OM27_EVIDENCE_DIR="$WORK/evidence" OM27_COOKIE_JAR="$WORK/jar.txt" \
    OM27_API_BASE=http://127.0.0.1:8080 OM27_COMPOSE_PROJECT=auratrade OM27_DB_CONTAINER=auratrade-db-1 \
    OM27_DB_CONTAINER_ID="$DB" OM27_DB_VOLUME=auratrade_pgdata OM27_DB_NAME=auratrade OM27_DB_USER=aura \
    OM27_SYSTEM_ID=7712023237386952742 OM27_MIN_FREE_BYTES=100 \
    OM27_ARCHIVE_ROOT=/archives OM27_ISIN_FILE=/isins.txt
}

pass=0; fail=0
expect() { # name, want exit, script run with the current exports
  local name=$1 want=$2 script=$3
  bash -c "$script" >"$WORK/out" 2>"$WORK/err"
  local got=$?
  if [ "$got" = "$want" ]; then pass=$((pass + 1)); else fail=$((fail + 1)); echo "FAIL $name: exit $got, want $want: $(cat "$WORK/err")"; fi
}

CHECK=". '$PINS' && om27_pins_check && printf '%s' \"\$EV\""

base
expect "all pins set, evidence outside the repository, passes" 0 "$CHECK"

base; unset OM27_API_BASE
expect "missing pinned API refused" 1 "$CHECK"

base; unset OM27_COOKIE_JAR
expect "missing cookie jar refused" 1 "$CHECK"

base; unset OM27_ISIN_FILE
expect "missing ISIN file pin refused" 1 "$CHECK"

base; export OM27_DB_CONTAINER_ID=db-id-approved
expect "short database id refused" 1 "$CHECK"

base; export OM27_EVIDENCE_DIR="$WORK/absent"
expect "missing evidence directory refused" 1 "$CHECK"

base; export OM27_EVIDENCE_DIR="$REPO/docs"
expect "evidence directory inside the repository refused" 1 "$CHECK"

base
expect "canonical evidence path reported" 0 "$CHECK"
got=$(bash -c "$CHECK" 2>/dev/null)
[ "$got" = "$(cd "$WORK/evidence" && pwd -P)" ] && pass=$((pass + 1)) || { fail=$((fail + 1)); echo "FAIL: EV is not the canonical evidence path: $got"; }

# App pins from the evidence files written by Step 1.
base
expect "app pins refused while the evidence files are missing" 1 \
  ". '$PINS' && om27_pins_check && om27_app_pins"
printf '%s\r\n' "$REV" > "$WORK/evidence/head.txt"
printf '%s\r\n' "$APP" > "$WORK/evidence/app-id.txt"
printf '%s\r\n' "sha256:$(printf 'd%.0s' $(seq 1 64))" > "$WORK/evidence/image-id.txt"
printf '%s\r\n' "$FP" > "$WORK/evidence/app-fingerprint-approved.txt"
base
got=$(bash -c ". '$PINS' && om27_pins_check && om27_app_pins && printf '%s %s %s' \"\$OM27_GIT_REVISION\" \"\$OM27_APP_CONTAINER_ID\" \"\$OM27_APP_FINGERPRINT\"" 2>/dev/null)
[ "$got" = "$REV $APP $FP" ] && pass=$((pass + 1)) || { fail=$((fail + 1)); echo "FAIL: app pins not read from evidence: $got"; }

echo "window-pins fixtures: $pass passed, $fail failed"
[ "$fail" = 0 ]
