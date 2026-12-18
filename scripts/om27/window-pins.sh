# OM-27 window pins for Git Bash. Sourced by every block of the runbook:
#   . scripts/om27/window-pins.sh && om27_pins_check
#
# Defines functions only; sourcing runs nothing. It fails closed: every pin must be exported in the
# session (P1), the evidence directory must exist outside the repository, and the database id must
# be a full container id. om27_pins_check sets EV to the canonical evidence path and exports
# OM27_WINDOW=1, which makes scripts/dev/aura-curl.sh require every OM-27 pin (no fallback to the
# normal backend or cookie jar).

OM27_PINS_REPO=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd -P)

om27_pins_fail() { echo "OM-27 PINS REFUSED: $*" >&2; return 1; }

om27_pins_check() {
  local v
  for v in OM27_EVIDENCE_DIR OM27_COOKIE_JAR OM27_API_BASE OM27_COMPOSE_PROJECT OM27_DB_CONTAINER \
           OM27_DB_CONTAINER_ID OM27_DB_VOLUME OM27_DB_NAME OM27_DB_USER OM27_SYSTEM_ID \
           OM27_MIN_FREE_BYTES OM27_HOST_FREE_PATH OM27_ARCHIVE_ROOT OM27_ISIN_FILE; do
    [ -n "${!v:-}" ] || { om27_pins_fail "$v is not set (set every pin in P1)"; return 1; }
  done
  [[ "$OM27_DB_CONTAINER_ID" =~ ^[0-9a-f]{64}$ ]] || { om27_pins_fail "OM27_DB_CONTAINER_ID is not a full container id"; return 1; }
  [ -d "$OM27_EVIDENCE_DIR" ] || { om27_pins_fail "the evidence directory does not exist"; return 1; }
  EV=$(cd "$OM27_EVIDENCE_DIR" && pwd -P)
  case "$EV/" in "$OM27_PINS_REPO/"*) om27_pins_fail "the evidence directory is inside the repository"; return 1 ;; esac
  export OM27_WINDOW=1
}

# The database container, by its pinned full id. The guard has proven it is the approved one.
om27_db() { docker exec -i "$OM27_DB_CONTAINER_ID" "$@"; }

# One guard phase: DB_IDENTITY, PRE_START, APP_STAGED or ACTIVE_IMPORT. A refusal exits non-zero.
om27_guard() { OM27_PHASE=$1 bash "$OM27_PINS_REPO/scripts/om27/target-guard.sh"; }

# One checked gate: the pins, the app pins for the two app phases, then the guard phase. Every block
# uses it as a standalone command, never inside an && list (set -e does not stop on a failed operand
# of an && list), and follows it with `|| exit 1`:
#   om27_preflight PRE_START || exit 1
om27_preflight() {
  om27_pins_check || return 1
  case "$1" in APP_STAGED|ACTIVE_IMPORT) om27_app_pins || return 1 ;; esac
  om27_guard "$1" || return 1
}

# The configuration fingerprint of a created or running app, in the guard's exact formula.
om27_fingerprint() {
  local f
  f=$(docker inspect -f '{{json .Config.Env}}|{{.HostConfig.NetworkMode}}|{{json .HostConfig.PortBindings}}' "$1") \
    || { om27_pins_fail "docker inspect failed for $1; no fingerprint"; return 1; }
  printf '%s' "$f" | sha256sum | cut -d' ' -f1
}

# Reads one line from an evidence file, refusing when it is missing.
om27_read() {
  [ -f "$1" ] || { om27_pins_fail "missing evidence file $1"; return 1; }
  tr -d '\r\n ' < "$1"
}

# The app pins written by Step 1, and the owner-approved fingerprint. Refuses when any is missing.
om27_app_pins() {
  local rev appid imgid fp
  rev=$(om27_read "$EV/head.txt") || return 1
  appid=$(om27_read "$EV/app-id.txt") || return 1
  imgid=$(om27_read "$EV/image-id.txt") || return 1
  fp=$(om27_read "$EV/app-fingerprint-approved.txt") || return 1
  OM27_GIT_REVISION=$rev; export OM27_GIT_REVISION
  OM27_APP_CONTAINER_ID=$appid; export OM27_APP_CONTAINER_ID
  OM27_APP_IMAGE_ID=$imgid; export OM27_APP_IMAGE_ID
  OM27_APP_FINGERPRINT=$fp; export OM27_APP_FINGERPRINT
}
