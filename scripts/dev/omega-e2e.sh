#!/usr/bin/env bash
# OM-36 local end-to-end: AuraTrade (Java) -> isolated Omega runner -> trusted release adapter -> AuraTrade.
#
# Synthetic data only. Disposable PostgreSQL, ephemeral keys held in Docker volumes, no live provider, no
# schedulers, no evaluator. Run from the root of an AuraTrade checkout, with the Omega checkout as argument:
#
#   scripts/dev/omega-e2e.sh <omega-checkout> <evidence-dir>
#
# Needs: Docker (Linux containers), Java 25, Git Bash or any POSIX shell, python with the cryptography package
# on the host (used only to hash the owner password and read JSON). Exit 0 only when every check passes.
# Evidence is written to <evidence-dir>/evidence.txt: SHAs, image IDs, run IDs, digests, ledger and audit rows,
# HTTP codes. No secret is written there.
set -euo pipefail
export MSYS_NO_PATHCONV=1

PY=${PY:-python}
AURA_DIR=$(pwd -W 2>/dev/null || pwd)
OMEGA_DIR=$(cd "$1" && (pwd -W 2>/dev/null || pwd))
EVID=$2
mkdir -p "$EVID"
EVID_FILE="$EVID/evidence.txt"
SCRIPTS_DIR="$AURA_DIR/scripts/dev/omega-e2e"
SUF=$($PY -c "import secrets;print(secrets.token_hex(4))")
WORK="$EVID/.work-$SUF"  # cookies and generated secrets: removed on exit (a /tmp path breaks Windows curl)
mkdir -p "$WORK"
# MSYS_NO_PATHCONV=1 above stops Git Bash from converting /c/... paths, and Windows curl cannot write to
# them ("client returned ERROR on write"). A mixed path (C:/...) works for curl, awk and bash alike.
if command -v cygpath >/dev/null 2>&1; then WORK=$(cygpath -m "$WORK"); fi
API_PORT=${OMEGA_E2E_PORT:-8080}   # loopback port for the demo app; another local app may hold 8080
API_OFF_PORT=${OMEGA_E2E_OFF_PORT:-8081}
API=http://127.0.0.1:$API_PORT
API_OFF=http://127.0.0.1:$API_OFF_PORT
JAR_COOKIES="$WORK/owner.jar"
ACCOUNT_COOKIES="$WORK/account.jar"
OFF_COOKIES="$WORK/off.jar"
OWNER_USER=om36-owner
ACCOUNT_USER=om36-account
KEY_ID=om36-integration-1
SUBMIT='{"experiment":"power.required_n","delta":"1.0","sigma":"2.0","alpha":"0.05","target":"0.8","direction":"upper","maxN":1000}'

vol() { echo "om36-$SUF-$1"; }
ctr() { echo "om36-$SUF-$1"; }
log() { echo "$*" | tee -a "$EVID_FILE"; }
fail() { echo "E2E FAILED: $*" >&2; log "RESULT: FAILED: $*"; exit 1; }

cleanup() {
  set +e
  for c in aura runner release db aura-off; do docker rm -f "$(ctr $c)" >/dev/null 2>&1; done
  for v in keys trust relkey inbox raw claims release-out staging; do docker volume rm "$(vol $v)" >/dev/null 2>&1; done
  docker network rm "$(vol net)" >/dev/null 2>&1
  rm -rf "$WORK"
}
trap cleanup EXIT
trap 'echo "E2E error at line $LINENO (exit $?)" >&2' ERR

# --- preflight and pins ----------------------------------------------------------------------------------
: > "$EVID_FILE"
docker info >/dev/null 2>&1 || fail "Docker is not running"
java -version 2>&1 | grep -q 'version "25' || fail "Java 25 is required"
[ -f "$OMEGA_DIR/Dockerfile" ] || fail "no Omega Dockerfile in $OMEGA_DIR"
AURA_SHA=$(git rev-parse HEAD)
OMEGA_SHA=$(git -C "$OMEGA_DIR" rev-parse HEAD)
log "AuraTrade SHA: $AURA_SHA"
log "Omega SHA:     $OMEGA_SHA"
log "run suffix:    $SUF (disposable; removed on exit)"

# --- build -------------------------------------------------------------------------------------------------
./mvnw -q -DskipTests package >"$WORK/mvn.log" 2>&1 || { cat "$WORK/mvn.log" >&2; fail "maven package"; }
JAR_FILE=$(ls target/auratrade-*.jar | head -1)
JAR_SHA=$($PY -c "import hashlib,sys;print(hashlib.sha256(open(sys.argv[1],'rb').read()).hexdigest())" "$JAR_FILE")
log "AuraTrade jar sha256: $JAR_SHA"
OMEGA_IMAGE="omega-om36-e2e:${OMEGA_SHA:0:12}"
docker build -q -t "$OMEGA_IMAGE" "$OMEGA_DIR" >/dev/null || fail "Omega image build"
OMEGA_IMAGE_ID=$(docker image inspect "$OMEGA_IMAGE" --format '{{.Id}}')
log "Omega image:   $OMEGA_IMAGE ($OMEGA_IMAGE_ID)"
JAR_HOST="$AURA_DIR/$JAR_FILE"
log "AuraTrade image: eclipse-temurin:25-jre"
docker pull -q eclipse-temurin:25-jre >/dev/null 2>&1 || true

# --- secrets (generated, never printed) -------------------------------------------------------------------
DBPW=$($PY -c "import secrets;print(secrets.token_urlsafe(24))")
OWNERPW=$($PY -c "import secrets;print(secrets.token_urlsafe(24))")
ACCTPW_SEED=$($PY -c "import secrets;print(secrets.token_urlsafe(24))")
CRYPTO_JAR=$(ls "$HOME"/.m2/repository/org/springframework/security/spring-security-crypto/*/spring-security-crypto-*.jar | sort -V | tail -1)
if command -v cygpath >/dev/null 2>&1; then CRYPTO_JAR=$(cygpath -w "$CRYPTO_JAR"); fi
OWNER_HASH=$(printf '%s\n' "$OWNERPW" | java -cp "$CRYPTO_JAR" scripts/security/HashPassword.java 2>/dev/null)
[ -n "$OWNER_HASH" ] || fail "owner hash"

# --- disposable infrastructure ------------------------------------------------------------------------------
docker network create "$(vol net)" >/dev/null
for v in keys trust relkey inbox raw claims release-out staging; do docker volume create "$(vol $v)" >/dev/null; done
docker run -d --name "$(ctr db)" --network "$(vol net)" -e POSTGRES_USER=aura -e POSTGRES_PASSWORD="$DBPW" \
  -e POSTGRES_DB=auratrade pgvector/pgvector:pg17 >/dev/null
for _ in $(seq 1 60); do docker exec "$(ctr db)" pg_isready -U aura -d auratrade >/dev/null 2>&1 && break; sleep 2; done
docker exec "$(ctr db)" pg_isready -U aura -d auratrade >/dev/null || fail "database not ready"

# Volumes, keys and directory owners: a root helper container, nothing written to the host.
ALL_MOUNTS=(-v "$(vol keys):/keys" -v "$(vol trust):/trust" -v "$(vol relkey):/relkey" -v "$(vol inbox):/inbox"
  -v "$(vol raw):/raw" -v "$(vol claims):/claims" -v "$(vol release-out):/release-out" -v "$(vol staging):/staging")
docker run --rm -u 0 --entrypoint python "${ALL_MOUNTS[@]}" -v "$SCRIPTS_DIR:/s:ro" "$OMEGA_IMAGE" /s/setup_keys.py \
  >/dev/null || fail "key setup"
log "keys: generated in volumes, never on the host"

# Principal and mount checks inside the containers (before any run).
ID_RUNNER=$(docker run --rm --user 10001:10001 --entrypoint id "$OMEGA_IMAGE" -u)
ID_RELEASE=$(docker run --rm --user 10003:10010 --entrypoint id "$OMEGA_IMAGE" -u)
[ "$ID_RUNNER" != "$ID_RELEASE" ] || fail "runner and release share a uid"

# --- AuraTrade (handoff enabled, disposable test profile) -----------------------------------------------------
start_aura() { # name host-port handoff(yes|no)
  local name=$1 port=$2 handoff=$3 env=()
  if [ "$handoff" = yes ]; then
    env=(-v "$(vol keys):/keys:ro" -v "$(vol inbox):/handoff/inbox" -v "$(vol release-out):/handoff/release-out:ro"
      -e AURATRADE_OMEGA_HANDOFF_ENABLED=true -e AURATRADE_OMEGA_HANDOFF_INBOX=/handoff/inbox
      -e AURATRADE_OMEGA_HANDOFF_OUTBOX=/handoff/release-out -e AURATRADE_OMEGA_HANDOFF_PRIVATE_KEY=/keys/integration.pem
      -e AURATRADE_OMEGA_HANDOFF_RELEASE_PUBLIC_KEY=/keys/release.pub -e AURATRADE_OMEGA_HANDOFF_KEY_ID="$KEY_ID")
  fi
  docker run -d --name "$name" --network "$(vol net)" --user 10020:10010 -p "127.0.0.1:$port:8080" \
    -v "$JAR_HOST:/app/app.jar:ro" "${env[@]}" \
    -e SPRING_PROFILES_ACTIVE=dev -e SERVER_ADDRESS=0.0.0.0 -e DB_URL=jdbc:postgresql://"$(ctr db)":5432/auratrade \
    -e DB_USER=aura -e DB_PASSWORD="$DBPW" -e AURATRADE_OWNER_USERNAME="$OWNER_USER" \
    -e AURATRADE_OWNER_PASSWORD_HASH="$OWNER_HASH" -e AURATRADE_JOBS_ENABLED=false \
    -e AURATRADE_MARKETDATA_UPSTOX_STREAM_ENABLED=false \
    eclipse-temurin:25-jre java -jar /app/app.jar >/dev/null
}
start_aura "$(ctr aura)" "$API_PORT" yes
# Diagnostics: the host-side probe and an in-container probe are logged separately, so a failure to
# reach the published port can be told apart from an app that does not answer.
in_container_health() {
  docker exec "$(ctr aura)" bash -c 'exec 3<>/dev/tcp/127.0.0.1/8080 && printf "GET /actuator/health HTTP/1.0\r\nHost: localhost\r\n\r\n" >&3 && cat <&3' 2>/dev/null | tr -d '\r' | grep -o '"status":"[A-Z]*"' || echo "no reply"
}
healthy=no
for i in $(seq 1 90); do
  if curl -fsS "$API/actuator/health" -o "$WORK/discard" 2>/dev/null; then healthy=yes; log "host health ok after $i tries"; break; fi
  if [ $((i % 10)) -eq 0 ]; then log "try $i: host probe failed; in-container probe: $(in_container_health)"; fi
  sleep 3
done
if [ "$healthy" != yes ]; then
  log "container log (last 80 lines):"
  docker logs --tail 80 "$(ctr aura)" 2>&1 | tee -a "$EVID_FILE" >/dev/null || true
  fail "AuraTrade did not start"
fi
log "AuraTrade: up (container user 10020:10010)"

# --- research runner and trusted release adapter ----------------------------------------------------------
docker run -d --name "$(ctr runner)" --network none --read-only --tmpfs /tmp --user 10001:10001 \
  -v "$(vol inbox):/handoff/inbox:ro" -v "$(vol raw):/handoff/outbox" -v "$(vol claims):/handoff/claims" \
  -v "$(vol trust):/handoff/trust:ro" "$OMEGA_IMAGE" python -m omega.research.handoff \
  --inbox /handoff/inbox --outbox /handoff/outbox --claims /handoff/claims \
  --public-key /handoff/trust/integration.pub --key-id "$KEY_ID" --runner-uid 10001 --interval 2 >/dev/null

start_release() {
  docker run -d --name "$(ctr release)" --network none --read-only --tmpfs /tmp --user 10003:10010 \
    -v "$(vol raw):/release/raw:ro" -v "$(vol inbox):/release/inbox:ro" -v "$(vol trust):/release/trust:ro" \
    -v "$(vol release-out):/release/out" -v "$(vol staging):/release/staging" -v "$(vol relkey):/release/relkey:ro" \
    -v "$OMEGA_DIR/scripts/handoff:/adapter:ro" "$OMEGA_IMAGE" python /adapter/release.py \
    --raw-outbox /release/raw --inbox /release/inbox --integration-public-key /release/trust/integration.pub \
    --key-id "$KEY_ID" --release-outbox /release/out --staging /release/staging \
    --release-key /release/relkey/release.pem --interval 2 >/dev/null
}
start_release
sleep 5

# Isolation checks: what each principal can see or write.
docker exec "$(ctr runner)" sh -c 'test ! -e /release/relkey/release.pem' || fail "runner can see the release key"
docker exec -u 10001:10001 "$(ctr runner)" sh -c 'touch /handoff/inbox/x 2>/dev/null' && fail "runner wrote to the inbox"
docker exec "$(ctr aura)" sh -c 'test ! -e /keys/release.pem' || fail "AuraTrade can see the release private key"
docker exec -u 10020:10010 "$(ctr aura)" sh -c 'touch /handoff/release-out/x 2>/dev/null' && fail "AuraTrade wrote to the release outbox"
log "isolation: runner cannot see the release key; inbox read-only for the runner; release outbox read-only for AuraTrade; release key absent from AuraTrade"
log "principals: runner=$ID_RUNNER release=$ID_RELEASE aura=10020:10010 (consumer group 10010)"

# --- owner session and handoff health ---------------------------------------------------------------------
api_call() { # cookie-jar method path [json] -> prints HTTP code, then body
  local jar=$1 method=$2 path=$3 body=${4:-} token
  token=$(awk '$6=="XSRF-TOKEN"{t=$7} END{print t}' "$jar")
  curl -s -b "$jar" -c "$jar" -X "$method" -H "X-XSRF-TOKEN: $token" -H 'Content-Type: application/json' \
    ${body:+--data "$body"} -w '\n%{http_code}' "$API$path"
}
sign_in() { # cookie-jar username password api-base -> HTTP code
  local jar=$1 user=$2 pw=$3 base=$4 token code
  rm -f "$jar"
  curl -s -c "$jar" -b "$jar" "$base/api/v1/auth/csrf" -o "$WORK/discard"
  token=$(awk '$6=="XSRF-TOKEN"{t=$7} END{print t}' "$jar")
  code=$(curl -s -o "$WORK/discard" -w '%{http_code}' -b "$jar" -c "$jar" -H "X-XSRF-TOKEN: $token" \
    --data-urlencode "username=$user" --data-urlencode "password=$pw" "$base/api/v1/auth/login")
  echo "$code"
}
[ "$(sign_in "$JAR_COOKIES" "$OWNER_USER" "$OWNERPW" "$API")" = 204 ] || fail "owner sign-in"
HEALTH=""
for _ in $(seq 1 40); do
  HEALTH=$(curl -s -b "$JAR_COOKIES" -c "$JAR_COOKIES" "$API/api/v1/owner/omega/health")
  echo "$HEALTH" | grep -q '"READY"' && break; sleep 3
done
echo "$HEALTH" | grep -q '"READY"' || fail "handoff health not READY: $HEALTH"
log "handoff health (owner): $HEALTH"

field() { $PY -c "import json,sys;d=json.loads(sys.stdin.read());print(d.get('$1'))"; }

# --- run A: valid request -------------------------------------------------------------------------------------
RESP=$(api_call "$JAR_COOKIES" POST /api/v1/owner/omega/runs "$SUBMIT")
CODE=$(echo "$RESP" | tail -1); BODY=$(echo "$RESP" | sed '$d')
[ "$CODE" = 202 ] || fail "submit run A returned $CODE"
RUN_A=$(echo "$BODY" | field runId)
log "run A submitted: HTTP $CODE, runId $RUN_A, state $(echo "$BODY" | field state)"

poll() { # run-id -> final status JSON
  local out=""
  for _ in $(seq 1 60); do
    out=$(api_call "$JAR_COOKIES" GET "/api/v1/owner/omega/runs/$1" | sed '$d')
    case $(echo "$out" | field state) in SUCCEEDED|FAILED|REJECTED|EXPIRED|TIMED_OUT|INVALID) break ;; esac
    sleep 3
  done
  echo "$out"
}
STATUS_A=$(poll "$RUN_A")
[ "$(echo "$STATUS_A" | field state)" = SUCCEEDED ] || fail "run A state $(echo "$STATUS_A" | field state)"
$PY -c "import json,sys;d=json.loads(sys.argv[1]);assert d['output']=={'n':'25','engine':'omega.feasibility.power.required_n'},d;assert d['evaluatorStatus']=='NOT_RUN';assert d['label'].startswith('SYNTHETIC')" "$STATUS_A" || fail "run A content"
log "run A status: $STATUS_A"

LEDGER_A=$(docker exec "$(ctr db)" psql -U aura -d auratrade -At -c \
  "select state, outcome_state, outcome_n, outcome_engine, outcome_verified, request_sha256, outcome_envelope_sha256 from omega_handoff_run where run_id='$RUN_A';")
log "ledger A (state|outcome|n|engine|verified|request_sha256|envelope_sha256): $LEDGER_A"
echo "$LEDGER_A" | grep -q '^TERMINAL|SUCCEEDED|25|omega.feasibility.power.required_n|t|' || fail "ledger A not terminal"
AUDIT_A=$(docker exec "$(ctr db)" psql -U aura -d auratrade -At -c \
  "select action, actor, target_id from audit_event where action='OMEGA_RUN_SUBMITTED' and target_id='$RUN_A';")
echo "$AUDIT_A" | grep -q "OMEGA_RUN_SUBMITTED|$OWNER_USER|$RUN_A" || fail "submission audit missing"
log "audit A: $AUDIT_A"
RELEASED_A=$(docker run --rm --network none --user 10020:10010 -v "$(vol release-out):/o:ro" --entrypoint python \
  "$OMEGA_IMAGE" -c "import json;d=json.load(open('/o/$RUN_A.result.json'));print(d['state'],d['at'],d['output']['n'])")
log "released result A (state at n): $RELEASED_A"

# --- negative checks: anonymous and account user ---------------------------------------------------------
ANON_GET=$(curl -s -o "$WORK/discard" -w '%{http_code}' "$API/api/v1/owner/omega/runs/$RUN_A")
ANON_POST=$(curl -s -o "$WORK/discard" -w '%{http_code}' -H 'Content-Type: application/json' --data '{}' "$API/api/v1/owner/omega/runs")
[ "$ANON_GET" = 401 ] || fail "anonymous GET returned $ANON_GET"
[ "$ANON_POST" = 403 ] || fail "anonymous POST returned $ANON_POST"
log "anonymous: GET status $ANON_GET, POST submit $ANON_POST"

RESP=$(api_call "$JAR_COOKIES" POST /api/v1/owner/users "{\"username\":\"$ACCOUNT_USER\",\"displayName\":\"E2E account\",\"role\":\"ACCOUNT_USER\"}")
[ "$(echo "$RESP" | tail -1)" = 201 ] || fail "create account user"
ACCT_PW=$(echo "$RESP" | sed '$d' | $PY -c "import json,sys;print(json.load(sys.stdin)['oneTimePassword'])")
[ "$(sign_in "$ACCOUNT_COOKIES" "$ACCOUNT_USER" "$ACCT_PW" "$API")" = 204 ] || fail "account sign-in"
ACC_HEALTH=$(curl -s -o "$WORK/discard" -w '%{http_code}' -b "$ACCOUNT_COOKIES" "$API/api/v1/owner/omega/health")
ACC_STATUS=$(curl -s -o "$WORK/discard" -w '%{http_code}' -b "$ACCOUNT_COOKIES" "$API/api/v1/owner/omega/runs/$RUN_A")
ACC_SUBMIT=$(api_call "$ACCOUNT_COOKIES" POST /api/v1/owner/omega/runs "$SUBMIT" | tail -1)
[ "$ACC_HEALTH" = 403 ] && [ "$ACC_STATUS" = 403 ] && [ "$ACC_SUBMIT" = 403 ] || fail "account user not refused"
log "account user: health $ACC_HEALTH, status $ACC_STATUS, submit $ACC_SUBMIT"

# --- negative check: forged released result -------------------------------------------------------------------
docker stop "$(ctr release)" >/dev/null
RESP=$(api_call "$JAR_COOKIES" POST /api/v1/owner/omega/runs "$SUBMIT")
RUN_B=$(echo "$RESP" | sed '$d' | field runId)
for _ in $(seq 1 60); do
  docker run --rm -u 0 --entrypoint sh -v "$(vol raw):/raw:ro" "$OMEGA_IMAGE" -c "test -f /raw/$RUN_B.result.json" \
    >/dev/null 2>&1 && break
  sleep 2
done
docker run --rm -u 0 --entrypoint python -v "$(vol release-out):/release-out" -v "$SCRIPTS_DIR:/s:ro" \
  "$OMEGA_IMAGE" /s/forge.py "$RUN_B" >/dev/null || fail "forging the released file"
STATUS_B=$(api_call "$JAR_COOKIES" GET "/api/v1/owner/omega/runs/$RUN_B" | sed '$d')
$PY -c "import json,sys;d=json.loads(sys.argv[1]);assert d['state']=='INVALID' and d['reason']=='BAD_SIGNATURE',d;assert d['output']=={} ,d;assert d['evaluatorStatus'] is None,d" "$STATUS_B" \
  || fail "forged result was not refused: $STATUS_B"
log "forged result (run B $RUN_B): $STATUS_B"
docker start "$(ctr release)" >/dev/null || fail "restart adapter"
log "forged file blocks run B: the adapter cannot overwrite it (create-only); run B stays INVALID until its deadline"

# --- default-off instance: same database, no handoff settings ------------------------------------------
start_aura "$(ctr aura-off)" "$API_OFF_PORT" no
for _ in $(seq 1 60); do curl -fsS "$API_OFF/actuator/health" -o "$WORK/discard" 2>/dev/null && break; sleep 3; done
[ "$(sign_in "$OFF_COOKIES" "$OWNER_USER" "$OWNERPW" "$API_OFF")" = 204 ] || fail "default-off sign-in"
OFF_HEALTH=$(curl -s -b "$OFF_COOKIES" -c "$OFF_COOKIES" "$API_OFF/api/v1/owner/omega/health")
echo "$OFF_HEALTH" | grep -q NOT_CONFIGURED || fail "default-off health: $OFF_HEALTH"
log "default-off instance health: $OFF_HEALTH"

log "RESULT: PASSED (exit 0)"
echo "evidence written to $EVID_FILE"
