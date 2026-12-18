# OM-27: master migration and historical identity import

**Status: DRAFT. Not run on master.** Nothing here may run against master until the review of PR #249 accepts the exact head and the owner gives an explicit go-ahead for the window (Jira OM-27, execution order 10955). Every step says what stops the run.

Design: `docs/research/2026-12-15-om27-historical-identity-design.md` (Option A).

Shells: every block is Git Bash (`set -euo pipefail`) except the Docker build and the app create and start steps, which are PowerShell. A Git Bash block starts by loading the pins and running the guard for its phase, so it cannot run against an unproven target. Every container action names a full container id taken from the guard's enumeration, never a compose project. Every `psql` runs with `-v ON_ERROR_STOP=1`. Every write to the API goes through `scripts/dev/aura-curl.sh` with `OM27_WINDOW=1`, which refuses unless every OM-27 pin is set.

The SQL lives in `scripts/om27/` and is used both for the pre-run digests and for the checks after it, so both sides run the same text:

- `scripts/om27/digests.sql`: pre-existing rows over the V78 columns (P4 and Step 5).
- `scripts/om27/live-reader.sql`: the live reader and exposure (after Step 1, Step 5 and Step 6).
- `scripts/om27/scoped-deltas.sql`: new rows and their scope (Step 5).
- `scripts/om27/excluded-data-size.sql`: sizes of the data the backup leaves out (P1b).

The helpers are `scripts/om27/target-guard.sh` (the read-only guard, fixtures in `scripts/om27/target-guard.test.sh`), `scripts/om27/window-pins.sh` (pins, evidence path and the app and database helpers; fixtures in `scripts/om27/window-pins.test.sh`) and `scripts/dev/aura-curl.sh` (fixtures in `scripts/dev/aura-curl.test.sh`).

## What the run writes, and what it does not

- **Instruments:** 836 new `HISTORICAL_ONLY` rows. The 106 reused live rows (series BE or BZ) are unchanged.
- **Candles:** EQ rows only, `NSE_BHAVCOPY_RAW` DAY bars at IST midnight: 778,936 new rows. Rows in other series are **not candles**.
- **Selections and extractions:** each EQ selection for the 942 ISINs in `nse_bhavcopy_import_selection`, and an extraction marker per archive and ISIN in `historical_identity_extraction` (942 × 1,478 = 1,392,276).
- **Absences:** an allowlisted ISIN with no EQ row on a date is `NO_EQ_OBSERVATION`: 613,340 new rows in `nse_bhavcopy_absence`. An absence does not mean the share was unlisted.
- **Observations:** 882,074 rows in `historical_identity_observation` (EQ 778,936; BE 84,682; BZ 14,605; SM 3,053; IL 551; BL 247).
- **Registrations:** 1,478 rows in `nse_bhavcopy_expected_hash` (Step 2b). The master has none today.
- **Not written:** provider keys, watchlist rows, paper positions, paper orders, promotions. The V84 triggers refuse the first three and paper orders for a historical identity. Promotion is deferred (below).

**Master is not empty at V78.** The archive table already holds the 1,478 files of the earlier import, with 411,358 absences, 1,378,500 selections and 1,378,500 raw candles for other ISINs. On master every archive is an `EXTENDED` import, not `IMPORTED`. If a run reports `IMPORTED`, it is on the wrong database: stop.

## Pinned inputs

| Input | Pin |
|---|---|
| Archive manifest, `src/main/resources/om27/nse-archive-manifest.tsv` (1,478 lines) | SHA-256 `9af667e11de09d4b6142cde10108d61250a4c7d84cc600b1976a5bae10e0a2dd` (checked in code) |
| Quarantine ISIN list, `quarantine-unresolved-isin-2026-12-15.txt` (header `isin<TAB>reason`, 942 rows) | SHA-256 `30640a0ec318e586520c778bbd6078074c29acb4657576b7cbdf2f838b73e863` (checked in code) |
| Reused live rows, sorted `isin\|id\|series` lines (106) | SHA-256 `591d6b596b6bdb665963497f4436290c9799a8fd6869e02ba7905b2cfb3645d5` (checked in code) |
| Quarantine profile, `quarantine-profile-2026-12-15.json` | SHA-256 `a3d974fa8436f22f4ddf4f5ba761962a3db87d7d54f471c94b23acd23c719950`. **Operator record only: no code reads it.** |
| Image | The exact commit and image id, recorded in `head.txt` and `image-id.txt` in the evidence directory |

The manifest is the authority for archive bytes; the database registration (`nse_bhavcopy_expected_hash`, immutable) is a second witness. A changed master (different reused mapping, different counts) refuses the run. Do not change a pin to make a run pass: stop and review.

Both `provision` and `importArchives` run the same preflight first: live and historical counts, and the reused-row mapping digest. `importArchives` also refuses unless all 836 historical identities are provisioned.

## Pins for the window

Set every pin once, in the Git Bash session that runs the runbook, before P1. Nothing falls back to a default: `scripts/om27/window-pins.sh` refuses any missing pin, and the guard and `aura-curl.sh` refuse the same. The PowerShell steps set the first three again, to the same values, because PowerShell does not inherit them.

```bash
export OM27_EVIDENCE_DIR="<existing evidence directory, outside the repository>"
export OM27_COOKIE_JAR="<separate cookie jar, outside the repository and the evidence directory>"
export OM27_ARCHIVE_ROOT="C:/WorkSpace/auratrade/data/nse-historical/import-root"
export OM27_ISIN_FILE="C:/WorkSpace/auratrade/data/nse-historical/quarantine-unresolved-isin-2026-12-15.txt"
export OM27_API_BASE="http://127.0.0.1:8080"
export OM27_COMPOSE_PROJECT=auratrade
export OM27_DB_CONTAINER=auratrade-db-1
export OM27_DB_VOLUME=auratrade_pgdata
export OM27_DB_NAME=auratrade
export OM27_DB_USER=aura
export OM27_SYSTEM_ID=7712023237386952742
export OM27_MIN_FREE_BYTES=5368709120      # 5 GiB minimum, applied to both the host drive and the guest filesystem (the approval record goes into the window record)
export OM27_HOST_FREE_PATH=/c                # the drive holding the Docker data disk and the backups folder (C:); measured on the host, never in the guest
export OM27_WINDOW=1
```

`OM27_ARCHIVE_ROOT` and `OM27_ISIN_FILE` are read-only inside the container through `docker-compose.om27.yml`. The override forces the jobs and the live feed off, turns the historical identity commands on, and sets the archive paths, whatever `.env` or the dev profile says. `.env` is excluded from the image by `.dockerignore`, so the dev profile does not import it inside the container.

The database and the app are never addressed by compose project. The database id is taken from the enumeration in P1 and checked by the guard; the app id is taken from Step 1 and checked by the guard before it starts.

## Digests

All digests cover the **V78 columns only**. `identity_scope` and `instrument_live` do not exist at V78, so they are not used before the migration. Candles are read from `candle_day` and `candle_intraday`: `candle_m1_*` and `candle_quality` are left out of the backup, as the nightly backup does (ADR 0078). `scripts/om27/digests.sql` computes them; `run_start` excludes rows stamped at or after the run start.

## Development-only recovery exception (comment 10976)

This exception applies to OM-27 development work only. It does not authorise a master window. A window is requested separately, as described at the end of this section.

- Not required for development: a full minute and quality backup, a new full restore rehearsal, a search for another drive, or storage expansion. Their absence is recorded as residual risk.
- Residual risk, recorded: about 166 GB of minute data, including indexes, and about 352 MB of `candle_quality` are excluded from the nightly dumps. No verified recoverable copy of them exists.
- Preserve every existing partial backup and all data. Do not delete, relocate or buy storage.
- **Development path, explicit.** P3 (a restore into an alternate database) is not run on the development path. Its evidence is replaced by the existing partial-backup evidence and the accepted rehearsal oracle (`expected-keys.txt` and the restored-copy test), both already recorded. No provider restart is performed: Step 7 is not run, and the app stays stopped after Step 6 unless the owner decides otherwise and the ACTIVE_IMPORT guard passes with jobs and the feed off.
- **No executable cutover or rollback on the development path.** Recovery below stops and preserves; no rename, drop or restore is run from this runbook.
- Production backup and restore certification remains mandatory before any production use. This exception does not change that gate.
- Before a master migration or import, the window request must state: the exact master target, as read-only evidence before authorisation: the guard's DB_IDENTITY output, plus the identified backup and replay container dispositions. The request does not require PRE_START before the backup stop, because PRE_START requires the backup to be stopped. After the owner authorises quiescence: the backup stop, then PRE_START (passing after the stop and before Step 1a creates anything), then APP_STAGED before the app starts, and ACTIVE_IMPORT after the migration as the next gate. The replay container stays untouched until its disposition is authorised by the owner; PRE_START refuses while it exists. Quiescence (no writer running other than the approved app during the import), the existing partial backup and its availability, and operational free space for the migration, import and WAL. Free space is measured against that work, not against the roughly 170 GB a full restore would need. The request is submitted once, as a concise execution window, for explicit authorisation. It is submitted only after the guard and CI pass.

## Preconditions, in order

**P1. Quiesce the writers, then prove the target.** Git Bash, from the repository root, with the pins above set in this session. This is the first write of the approved window: the backup stop. Everything before the stop is read-only.

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
# The database: exactly one container of this project and service, stopped or running. Its full id is pinned.
DBS=$(docker ps -aq --no-trunc --filter "label=com.docker.compose.project=$OM27_COMPOSE_PROJECT" --filter "label=com.docker.compose.service=db") || exit 1
[ "$(printf '%s\n' "$DBS" | grep -c .)" = 1 ] || { echo "expected exactly one db container; nothing stopped" >&2; exit 1; }
OM27_DB_CONTAINER_ID=$DBS; export OM27_DB_CONTAINER_ID
# Read-only identity of the database: name, labels, volume, login, cluster identifier, sentinel, Flyway 78.
om27_preflight DB_IDENTITY || exit 1
# The backup: exactly one. Its labels, its service and its connection to the approved database are checked before anything is stopped.
BKS=$(docker ps -aq --no-trunc --filter "label=com.docker.compose.project=$OM27_COMPOSE_PROJECT" --filter "label=com.docker.compose.service=backup") || exit 1
[ "$(printf '%s\n' "$BKS" | grep -c .)" = 1 ] || { echo "expected exactly one backup container; nothing stopped" >&2; exit 1; }
BK_LABELS=$(docker inspect -f '{{index .Config.Labels "com.docker.compose.project"}}|{{index .Config.Labels "com.docker.compose.service"}}' "$BKS") || exit 1
[ "$BK_LABELS" = "$OM27_COMPOSE_PROJECT|backup" ] || { echo "backup labels are '$BK_LABELS'; nothing stopped" >&2; exit 1; }
BK_ENV=$(docker inspect -f '{{range .Config.Env}}{{.}}{{"\n"}}{{end}}' "$BKS") || exit 1
printf '%s\n' "$BK_ENV" | grep -Fxq "PGHOST=db" || { echo "the backup does not connect to the db service; nothing stopped" >&2; exit 1; }
printf '%s\n' "$BK_ENV" | grep -Fxq "PGDATABASE=$OM27_DB_NAME" || { echo "the backup does not name the approved database; nothing stopped" >&2; exit 1; }
docker stop "$BKS" || exit 1
# Quiescence and the target, after the stop. Refuses on any mismatch, including a replay container.
om27_preflight PRE_START || exit 1
```

**Do not stop by compose project.** The label `auratrade` is also carried on this host by `aura-s24-replay-auth-app` (running, its own data, not part of the target). A project-wide `docker compose stop` would stop it. Its disposition is an owner decision; the guard refuses until it is decided. The guard counts containers by these labels, so a stopped copy of that container also refuses.

**What the guard proves.** `DB_IDENTITY` (read-only, may run while the backup still runs) proves the database: the single `db` container of the project and its pinned full id, its name and labels, its only data mount being the approved volume on the Postgres data path, the database name, login and cluster system identifier, the absence of the rehearsal sentinel, Flyway at 78, no unexpired job lease, and free space at or above `OM27_MIN_FREE_BYTES` on both readings: the host drive at `OM27_HOST_FREE_PATH` (C:, read with `df` on the host) and the database container's own filesystem (the virtual disk, which can run out separately). `PRE_START` adds quiescence: every running container is the approved database, and no app container of the project exists in any state. Every Docker, psql and curl call is checked: a failed or partial enumeration refuses, and it is never read as "nothing running". Each guard run writes one new evidence file, `target-guard-<phase>-<stamp>-<pid>.txt`, and never overwrites. It records identifiers and counts, never environment values.

The guard has four phases. Each write runs the phase that precedes it:

- **DB_IDENTITY** (P1, before the backup stop): the database, read-only.
- **PRE_START** (P1, after the backup stop, and again before P4 and the other reads that follow): the database and quiescence.
- **APP_STAGED** (Step 1c, after the app is created and before it starts): the app is the single created container of the project's `app` service, its full id is the pinned one, it is not running, its image id and its revision label equal the pins, and its effective environment is checked by name: each required setting appears exactly once with the approved value (`SPRING_PROFILES_ACTIVE`, `DB_URL` naming the pinned database, `AURATRADE_JOBS_ENABLED=false`, `AURATRADE_MARKETDATA_UPSTOX_STREAM_ENABLED=false`, `AURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ENABLED=true`, the archive and ISIN paths). No setting may override the datasource, Flyway, the config or the JVM. The app sits on the project network, and the approved database is the only container there that holds the `db` alias. The app publishes only `127.0.0.1:8080`, and its configuration fingerprint equals the owner-approved value. Flyway is at 78.
- **ACTIVE_IMPORT** (after the migration, as the next gate, before Step 2): the same app checks, with the app running; the only running containers are the approved database and app; its API answers `"status":"UP"` at the address its published port maps to; Flyway is at 84; no job lease is unexpired.

**The fingerprint is approved, not computed by the guard.** `om27_fingerprint` prints the sha256 of the app's environment, network mode and port bindings. The owner checks the printed value against the Step 1 review and records it in the window request; the operator saves that value to `app-fingerprint-approved.txt` in the evidence directory. The guard refuses any other value, so a changed configuration needs a new approval.

**P1b. Measure the data the backup leaves out (read-only).** Git Bash. `scripts/om27/excluded-data-size.sql` reads catalogue sizes and planner estimates only, so it scans no minute data. It writes `excluded-data.txt` in the evidence directory:

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_preflight PRE_START || exit 1
om27_db psql -v ON_ERROR_STOP=1 -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -At < scripts/om27/excluded-data-size.sql > "$EV/excluded-data.txt"
cat "$EV/excluded-data.txt"
```

The sizes are for the partitions `candle_m1_*` and `candle_quality`, the same set the backup excludes. The row counts are estimates. Master is measured only in the owner's window, after the owner has been told what it reads.

**P2. Backup, with every failure fatal.** Git Bash. The flags match the nightly backup (`scripts/backup/backup-loop.sh`):

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_preflight PRE_START || exit 1
TS=$(date -u +%Y%m%dT%H%M%SZ)
mkdir -p backups
om27_db pg_dump -U "$OM27_DB_USER" -d "$OM27_DB_NAME" --format=custom --no-owner --no-privileges \
  --exclude-table-data='candle_m1_*' --exclude-table-data=candle_quality > "backups/om27-pre-$TS.dump"
test -s "backups/om27-pre-$TS.dump"
om27_db pg_restore --list < "backups/om27-pre-$TS.dump" > "backups/om27-pre-$TS.list"
test -s "backups/om27-pre-$TS.list"
sha256sum "backups/om27-pre-$TS.dump" | tee "$EV/backup-sha256.txt"
echo "$TS" > backups/om27-pre-latest.txt
```

**Backup scope (owner acceptance required).** The dump leaves out `candle_m1_*` and `candle_quality`, as the nightly backup does. A restore therefore has no 1-minute history, and the recovery point is the time of this dump. Intraday history can be rebuilt with the backfill in `docs/runbooks/always-on.md`. Before Step 1 the owner records acceptance here, or the minute data is preserved by a separate, reviewed backup:

`Owner acceptance of the backup scope: ____________________ (name, date)`

**P3. Production and recovery branch: restore the backup into an alternate database, and compare it with master. Not run on the development path.** Git Bash:

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_preflight PRE_START || exit 1
TS=$(cat backups/om27-pre-latest.txt)
om27_db createdb -U "$OM27_DB_USER" "auratrade_restore_$TS"
if ! om27_db sh -c "PGOPTIONS='-c max_parallel_maintenance_workers=0' pg_restore -U $OM27_DB_USER -d auratrade_restore_$TS --no-owner --exit-on-error" < "backups/om27-pre-$TS.dump"; then
  # Remove only the target this step created, so a failed restore cannot be mistaken for a recovery copy.
  om27_db dropdb -U "$OM27_DB_USER" "auratrade_restore_$TS"
  echo "restore failed: auratrade_restore_$TS dropped" >&2
  exit 1
fi
```

The restore sets `max_parallel_maintenance_workers=0` for its own session only, which is the setting the restores that completed used (no persistent server configuration is changed). **Unresolved:** during the rehearsal run of 2026-12-17, three restores of this dump ended with exit code 2, the backend terminated during an `ALTER TABLE ... ADD CONSTRAINT ... PRIMARY KEY`. The same dump restored cleanly when run alone and with the setting above. The cause is not confirmed: the container was not OOM-killed (`OOMKilled=false`). Treat a restore that exits 2 as a failed restore, not a recovery, and do not proceed past P3 until a clean restore and the digests in P3 match.

Then run the digests on both databases and compare them (P4 shows the command). The outputs must be identical. If they differ, stop: the backup is not a recovery.

**P4. Pre-run digests on master.** Git Bash, saved to the evidence directory as `pre.txt`. Stop unless the Flyway version is 78:

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_preflight PRE_START || exit 1
om27_db psql -v ON_ERROR_STOP=1 -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -At -c "select max(version::int) from flyway_schema_history where success" > "$EV/flyway-pre.txt"
[ "$(tr -d '\r\n ' < "$EV/flyway-pre.txt")" = 78 ] || { echo "flyway is not 78; stop" >&2; exit 1; }
om27_db psql -v ON_ERROR_STOP=1 -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -At -c "select max(id) from instrument" > "$EV/max-id.txt"
MAX_ID=$(tr -d '\r\n ' < "$EV/max-id.txt")
om27_db psql -v ON_ERROR_STOP=1 -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -At -v max_id="$MAX_ID" -v run_start=infinity < scripts/om27/digests.sql > "$EV/pre.txt"
test -s "$EV/pre.txt"
```

**P5. The exact head, a clean build of it, and the effective configuration.** PowerShell, from the repository root. The first three lines set the same pins as P1.

```powershell
$env:OM27_EVIDENCE_DIR = "<same as P1>"
$env:OM27_ARCHIVE_ROOT = "C:\WorkSpace\auratrade\data\nse-historical\import-root"
$env:OM27_ISIN_FILE = "C:\WorkSpace\auratrade\data\nse-historical\quarantine-unresolved-isin-2026-12-15.txt"
$head = (git rev-parse HEAD).Trim()
$dirty = git status --porcelain --untracked-files=no
if ($LASTEXITCODE -ne 0 -or $dirty) { throw "git status failed or a tracked file is changed: nothing built" }
$env:OM27_GIT_REVISION = $head
$head | Set-Content -Encoding ascii "$env:OM27_EVIDENCE_DIR\head.txt"
docker compose -p auratrade -f docker-compose.yml -f docker-compose.om27.yml --profile app build --no-cache app
if ($LASTEXITCODE -ne 0) { throw "build failed" }
# The image this build produced. Step 1a refuses any app created from another image.
(docker image inspect --format '{{.Id}}' auratrade-app:latest).Trim() | Set-Content -Encoding ascii "$env:OM27_EVIDENCE_DIR\built-image-id.txt"
if ($LASTEXITCODE -ne 0) { throw "the built image could not be read" }
docker compose -p auratrade -f docker-compose.yml -f docker-compose.om27.yml --profile app config --format json |
  Select-String -Pattern "JOBS_ENABLED|UPSTOX_STREAM_ENABLED|HISTORICAL_IDENTITY|DB_URL|GIT_REVISION" |
  Set-Content -Encoding ascii "$env:OM27_EVIDENCE_DIR\config-effective.txt"
```

Expect `JOBS_ENABLED` and `UPSTOX_STREAM_ENABLED` to be `"false"`, `HISTORICAL_IDENTITY_ENABLED` to be `"true"`, `DB_URL` to be `jdbc:postgresql://db:5432/auratrade`, and `GIT_REVISION` to be the head in `head.txt`. Stop on any other value, or if the build fails. The config file holds only the listed keys; no secret value is written to it.

## The window

Runs only after P1 to P5 pass. The app is created in Step 1a, validated and started in Step 1c, checked in Step 1d, and stays up through Step 4. Sign in once, when Step 2b asks.

**Step 1a. Create the app, do not start it.** Git Bash. Creation is gated by PRE_START, not DB_IDENTITY: PRE_START refuses while any app container of the project exists in any state, so a stale app or the replay app is never replaced or touched by Compose. Compose creates the app with `--no-deps`, so it cannot create or recreate the database. The created app must be the one container of the project's `app` service, and it must use the built image recorded at P5:

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_preflight PRE_START || exit 1
OM27_GIT_REVISION=$(om27_read "$EV/head.txt") || exit 1; export OM27_GIT_REVISION
docker compose -p auratrade -f docker-compose.yml -f docker-compose.om27.yml --profile app up --no-start --no-build --no-deps app || exit 1
APPS=$(docker ps -aq --no-trunc --filter "label=com.docker.compose.project=$OM27_COMPOSE_PROJECT" --filter "label=com.docker.compose.service=app") || exit 1
[ "$(printf '%s\n' "$APPS" | grep -c .)" = 1 ] || { echo "expected exactly one app container; nothing started" >&2; exit 1; }
BUILT=$(om27_read "$EV/built-image-id.txt") || exit 1
IMGID=$(docker inspect -f '{{.Image}}' "$APPS") || exit 1
[ "$IMGID" = "$BUILT" ] || { echo "the created app uses image $IMGID, not the built image $BUILT; nothing started" >&2; exit 1; }
printf '%s\n' "$APPS" > "$EV/app-id.txt"
printf '%s\n' "$IMGID" > "$EV/image-id.txt"
```

**Step 1b. Print the app's fingerprint for the owner's approval.** Git Bash. Read-only; nothing starts here:

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_pins_check || exit 1
APP_ID=$(om27_read "$EV/app-id.txt") || exit 1
om27_fingerprint "$APP_ID" || exit 1
```

The owner approves the printed value. The operator then records it, once:

```bash
printf '%s\n' '<the owner-approved fingerprint>' > "$EV/app-fingerprint-approved.txt"
```

**Step 1c. Guard the created app, then start it.** Git Bash. The start is the next command after the APP_STAGED gate, in the same block. A refusal stops the block before anything starts:

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_preflight APP_STAGED || exit 1
docker start "$OM27_APP_CONTAINER_ID" || exit 1
[ "$(docker inspect -f '{{.Image}}' "$OM27_APP_CONTAINER_ID")" = "$OM27_APP_IMAGE_ID" ] \
  || { echo "the running app image is not the checked image" >&2; exit 1; }
```

Flyway runs when the app starts. Save the migration lines for the evidence, and expect `Successfully applied 6 migrations` and `Current version of schema "public": 84`. Any other result goes to Recovery.

**Step 1d. Guard the running app before any write.** Wait until the health check reports `healthy` (the start period is 120 seconds): `docker inspect --format '{{.State.Health.Status}}' <app id>`, with the id from `app-id.txt`. If it reports `unhealthy`, go to Recovery. Then, Git Bash. If the API is not UP yet, the guard refuses: wait for the health check and run this block again.

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_preflight ACTIVE_IMPORT || exit 1
docker logs "$OM27_APP_CONTAINER_ID" > "$EV/migration-log.txt" 2>&1 || exit 1
grep -E 'Successfully applied|Current version' "$EV/migration-log.txt"
```

**Step 2. Pre-existing rows and live readers after the migration.** Git Bash:

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_preflight ACTIVE_IMPORT || exit 1
MAX_ID=$(tr -d '\r\n ' < "$EV/max-id.txt")
om27_db psql -v ON_ERROR_STOP=1 -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -At -v max_id="$MAX_ID" -v run_start=infinity < scripts/om27/digests.sql > "$EV/post-migrate.txt"
diff "$EV/pre.txt" "$EV/post-migrate.txt"
om27_db psql -v ON_ERROR_STOP=1 -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -At -v max_id="$MAX_ID" < scripts/om27/live-reader.sql > "$EV/live-pre.txt"
grep '^instrument|' "$EV/live-pre.txt" | diff - <(grep '^instrument|' "$EV/pre.txt")
```

Both `diff` commands must print nothing. `live-pre.txt` also holds the exposure counts, which must all be `0` (the `historical_only_rows` count is `0` here, before provisioning). The live reader reads the whole `instrument_live` view, so a row added later with any id reaches the comparison.

Then check the import tables start empty, because the Step 5 key checks assume it:

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_preflight ACTIVE_IMPORT || exit 1
om27_db psql -v ON_ERROR_STOP=1 -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -At -c "select (select count(*) from historical_identity_observation) || '|' || (select count(*) from historical_identity_extraction)" > "$EV/import-baseline.txt"
[ "$(tr -d '\r\n ' < "$EV/import-baseline.txt")" = "0|0" ] || { echo "import tables are not empty; stop" >&2; exit 1; }
```

**Step 2b. Register the pinned archive hashes.** The importer refuses any archive without exactly one row in `nse_bhavcopy_expected_hash`, and the master has none today. Sign in first, as the owner (this prompts for the password in the terminal):

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_preflight ACTIVE_IMPORT || exit 1
scripts/dev/aura-curl.sh signin "<owner-username>"
scripts/dev/aura-curl.sh GET /api/v1/auth/me
```

A successful sign-in prints `Signed in as <owner-username>.` and exits 0. A refusal prints the HTTP status and the server's body and exits 1. `scripts/dev/aura-curl.test.sh` checks both against a local stand-in, with the real curl. The script passes the password as a curl argument, so it is visible to other programs on this machine while the request runs: sign in only on the operator's own machine. Then check that `/api/v1/auth/me` names the owner. Then register the 1,478 hashes, one call per file, through the campaign's registration endpoint. The run stops unless the table is empty before and holds exactly 1,478 rows after, and every response says it was newly registered:

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_preflight ACTIVE_IMPORT || exit 1
om27_db psql -v ON_ERROR_STOP=1 -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -At -c "select count(*) from nse_bhavcopy_expected_hash" > "$EV/registrations-pre.txt"
[ "$(tr -d '\r\n ' < "$EV/registrations-pre.txt")" = 0 ] || { echo "registrations already present; stop" >&2; exit 1; }
: > "$EV/registrations.jsonl"
while IFS=$'\t' read -r name sha; do
  iso=$(date -d "$(echo "$name" | sed -E 's/^cm([0-9]{2})([A-Z]{3})([0-9]{4})bhav.*/\1 \2 \3/')" +%F)
  scripts/dev/aura-curl.sh POST /dev/marketdata/nse-bhavcopy/campaign/expected-hash "{\"date\":\"$iso\",\"sha256\":\"$sha\",\"sourceRef\":\"nse-archive-manifest\"}" \
    | tee -a "$EV/registrations.jsonl" \
    | node -e 'const j=JSON.parse(require("fs").readFileSync(0,"utf8")); if (j.newlyRegistered!==true) { console.error("not newly registered"); process.exit(1); }'
done < src/main/resources/om27/nse-archive-manifest.tsv
om27_db psql -v ON_ERROR_STOP=1 -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -At -c "select count(*) from nse_bhavcopy_expected_hash" > "$EV/registrations-post.txt"
[ "$(tr -d '\r\n ' < "$EV/registrations-post.txt")" = 1478 ] || { echo "registrations are not 1478; stop" >&2; exit 1; }
[ "$(wc -l < "$EV/registrations.jsonl" | tr -d ' ')" = 1478 ] || { echo "response count is not 1478; stop" >&2; exit 1; }
```

The endpoint refuses a different hash for a date already registered, and every refusal stops the loop. `registrations.jsonl` keeps the body of every response, one line each, so the registrations are evidence and not only a count.

**Step 3. Provision the historical identities.** Git Bash. Each response is saved before it is checked, and the step stops on any value other than the expected one:

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_preflight ACTIVE_IMPORT || exit 1
om27_db psql -v ON_ERROR_STOP=1 -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -At -c "select clock_timestamp()::text" > "$EV/run-start.txt"
scripts/dev/aura-curl.sh POST /dev/marketdata/historical-identities/provision '{"dryRun": true}' | tee "$EV/provision-dry-run.json" \
  | node -e 'const j=JSON.parse(require("fs").readFileSync(0,"utf8")); if (!(j.archives===1478 && j.report.isins===942 && j.report.liveRows===106 && j.report.newHistorical===836)) { console.error(JSON.stringify(j)); process.exit(1); }'
om27_preflight ACTIVE_IMPORT || exit 1
scripts/dev/aura-curl.sh POST /dev/marketdata/historical-identities/provision '{"dryRun": false}' | tee "$EV/provision-write.json" \
  | node -e 'const j=JSON.parse(require("fs").readFileSync(0,"utf8")); if (!(j.report.newHistorical===836 && j.report.historicalAfter===836)) { console.error(JSON.stringify(j)); process.exit(1); }'
om27_preflight ACTIVE_IMPORT || exit 1
scripts/dev/aura-curl.sh POST /dev/marketdata/historical-identities/provision '{"dryRun": false}' | tee "$EV/provision-replay.json" \
  | node -e 'const j=JSON.parse(require("fs").readFileSync(0,"utf8")); if (!(j.report.newHistorical===0 && j.report.alreadyHistorical===836)) { console.error(JSON.stringify(j)); process.exit(1); }'
```

**Step 4. Import the archives** (writes candles; `confirm` is required). Git Bash. The response must match exactly:

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_preflight ACTIVE_IMPORT || exit 1
scripts/dev/aura-curl.sh POST /dev/marketdata/historical-identities/import '{"confirm": true}' > "$EV/import.json"
node -e 'const j=JSON.parse(require("fs").readFileSync(process.argv[1],"utf8")); if (!(j.files===1478 && j.outcomes.EXTENDED===1478 && !j.outcomes.IMPORTED && j.inserted===778936 && j.alreadyPresent===0 && j.noEqObservations===613340)) { console.error(JSON.stringify(j)); process.exit(1); }' "$EV/import.json"
```

The importer's refusals ("historical identities are not all provisioned", "pinned (ISIN, id, series) mapping", or any file refusal) stop the run: `aura-curl.sh` exits non-zero on them.

**Step 5. Scoped deltas, pre-existing rows, and the live reader.** Git Bash. The scope is the pinned quarantine list (942 ISINs, read from `OM27_ISIN_FILE` and sent to psql as SQL), so every count covers the approved import scope and not only the 836 new rows. `RUN_START` is the time recorded in Step 3:

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_preflight ACTIVE_IMPORT || exit 1
RUN_START=$(tr -d '\r\n' < "$EV/run-start.txt")
MAX_ID=$(tr -d '\r\n ' < "$EV/max-id.txt")
{
  echo "create temp table om27_scope(isin text primary key);"
  tr -d '\r' < "$OM27_ISIN_FILE" | tail -n +2 | cut -f1 | grep -E '^[A-Z0-9]{12}$' | sed "s/.*/('&')/" | paste -sd, - | sed 's/^/insert into om27_scope values /; s/$/;/'
  cat scripts/om27/scoped-deltas.sql
} | om27_db psql -v ON_ERROR_STOP=1 -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -At -v run_start="$RUN_START" > "$EV/scoped-deltas.txt"
cat "$EV/scoped-deltas.txt"
grep '^observation_rows_sum|' "$EV/scoped-deltas.txt" | cut -d'|' -f3 | grep -qx 882074
grep '^key_' "$EV/scoped-deltas.txt" | diff - "$EV/expected-keys.txt"
om27_db psql -v ON_ERROR_STOP=1 -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -At -v max_id="$MAX_ID" -v run_start="$RUN_START" < scripts/om27/digests.sql > "$EV/post-run.txt"
diff "$EV/pre.txt" "$EV/post-run.txt"
om27_db psql -v ON_ERROR_STOP=1 -U "$OM27_DB_USER" -d "$OM27_DB_NAME" -At -v max_id="$MAX_ID" < scripts/om27/live-reader.sql > "$EV/live-post-run.txt"
grep '^instrument|' "$EV/live-post-run.txt" | diff - <(grep '^instrument|' "$EV/pre.txt")
```

Expected in `scoped-deltas.txt`: `scope_rows 942`, `scope_historical_only 836`, `scope_live_master 106`, `new_selections 778936` with all of them in scope, `new_absences 613340` with all in scope, `new_raw_candles 778936` with all in scope, `new_extractions 1392276` with all in scope, and `observation_rows_sum` of 882074. The four `key_` lines are the exact key sets of the rows this run wrote (selection, absence, extraction and observation keys, each with its count and a SHA-256 of the sorted keys). They must equal `expected-keys.txt` line for line, which is the restored rehearsal's independent reading of the same archives for this head: copy it from the rehearsal's evidence folder into the window's evidence directory before the window. Then the pre-existing digests must match `pre.txt` line for line (`diff` prints nothing), and the live reader must match, show `live_not_live_master` at `0`, and show every exposure count at `0`. Stop on any difference.

**Step 6. Replay.** Run the Step 4 import again and check the replay (Git Bash):

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_preflight ACTIVE_IMPORT || exit 1
scripts/dev/aura-curl.sh POST /dev/marketdata/historical-identities/import '{"confirm": true}' > "$EV/replay.json"
node -e 'const j=JSON.parse(require("fs").readFileSync(process.argv[1],"utf8")); if (!(j.files===1478 && j.outcomes.REPLAYED===1478 && j.inserted===0)) { console.error(JSON.stringify(j)); process.exit(1); }' "$EV/replay.json"
om27_preflight ACTIVE_IMPORT || exit 1
scripts/dev/aura-curl.sh POST /dev/marketdata/historical-identities/provision '{"dryRun": false}' \
  | node -e 'const j=JSON.parse(require("fs").readFileSync(0,"utf8")); if (!(j.report.newHistorical===0 && j.report.alreadyHistorical===836)) { console.error(JSON.stringify(j)); process.exit(1); }'
```

Then repeat the Step 5 comparisons (the scoped deltas must be unchanged, the digests and the live reader must match) and save them as `post-replay.txt` in the evidence directory. Expect the same numbers as Step 5.

**Step 7. Not run on the development path.** Restarting the app with the dev profile starts the provider jobs and the live feed, which the development exception does not allow. After Step 6, stop the app by the id the guard validated, and leave it stopped (Git Bash):

```bash
set -euo pipefail
. scripts/om27/window-pins.sh || exit 1
om27_preflight ACTIVE_IMPORT || exit 1
docker stop "$OM27_APP_CONTAINER_ID"
```

A restart needs the owner's decision first. If it is authorised, the restart is checked with the ACTIVE_IMPORT guard, with jobs and the feed confirmed off, before anything else starts.

## Promotion: deferred, fails closed

This run never promotes a `HISTORICAL_ONLY` row to `LIVE_MASTER`. Promotion needs the transaction flag `auratrade.promote_instrument`, which nothing sets outside tests. There is no validated promotion path yet. Until one is reviewed, no row may be promoted; the `instrument_live` comparison in Step 2 and Step 5 fails if one is.

## Recovery

**Stop and preserve. Do not drop master as the first action.** Master keeps every row it had, which is the evidence.

- **A failure before Step 4:** stop the app by its validated id (`docker stop "$OM27_APP_CONTAINER_ID"`, after the guard). The backup stays stopped until the owner decides; if the owner authorises it, it is started by its validated id. Investigate on master. The migrations are forward-only: do not edit them or their history rows.
- **A failure at or after Step 4, or any discrepancy in the comparisons:** stop the app by its validated id, keep every file and every database, and escalate with the evidence folder. No rename, drop or restore runs from this runbook on the development path, and the app is not restarted here: a restart with the dev profile starts provider jobs and the feed, which needs the owner's decision (Step 7).
- **A rollback, if the owner decides on one:** it is a separate, owner-approved procedure, not a step of this runbook. It needs a verified restore (the alternate database checked against master at P3 on the production and recovery branch, with the production backup gate passed), a PRE_START guard against the database that would be renamed, the owner's decision recorded in the evidence, and its own evidence folder. The accepted rehearsal oracle does not make a restored copy verified on the development path. The restored database has no 1-minute candle data, because `candle_m1_*` is excluded from the backup (see the backup scope above).

## Rehearsal (scratch only, never master)

Two rehearsals run on the exact head. Each refuses to start unless `Om27RehearsalGuard` passes: the datasource is the scratch URL (localhost port 5444), the login is the dedicated role `om27_rehearsal`, the sentinel matches, and the baseline matches. The datasource is fixed in each test's annotation, so Spring cannot use another one.

- **Isolated** (`HistoricalIdentityRehearsalIT`, database `auratrade_om27_rehearsal`, empty archive baseline at V84): 836 instruments, 1,478 `IMPORTED`, 778,936 candles, 613,340 absences, 1,392,276 extractions, 882,074 observations, a replay with zero inserts, and an independent reading of the zip files, matched by key and value: selection keys (ISIN and trading day), absence keys, extraction keys, observation keys (archive date, ISIN, series, symbol, row count), OHLCV digest, absences per day, and series totals.
- **Restored copy** (`HistoricalIdentityRestoredCopyIT`, database `auratrade_om27_v78`, a restore of the V78 dump of the dev database, which holds no registrations): it requires zero registrations at baseline and registers the 1,478 pinned hashes itself (Step 2b). It then migrates forward and checks: the pre-existing rows are unchanged; every file is `EXTENDED`; the new selections, absences, candles, extractions and observations match the independent reading exactly by key and value (the same four key sets as Step 5); the observation row sum is 882,074; the replay leaves a digest of every new row unchanged; and the live reader (the whole `instrument_live` view, not only the pre-run ids) and exposure are unchanged after the import and after the replay. It writes `expected-keys.txt`, the four key sets in the form `scoped-deltas.sql` prints them; copy it into the window's evidence for Step 5.

**Disposable operational run (2026-12-17, head `9d7eafee`).** The window sequence ran end to end on a disposable stack, not master: Compose project `om27op`, database on 127.0.0.1:5455, app on 127.0.0.1:8091, with `scripts/om27/scratch/compose.om27-scratch.yml` added to the two compose files, and `OP_OWNER_HASH` set in the shell. Its database was named `auratrade` and held no scratch sentinel, so the PRE_START checks by name passed for it. Steps 1 to 6 passed there under the earlier guard. Step 7 was not run, because restarting with the dev profile starts provider jobs. That run predates the APP_STAGED phase and the effective-environment checks; it is not evidence for the current guard. The run's evidence is in `evidence-op-9d7eafee`, outside git, with a SHA-256 list.

Scratch runs of the rehearsal tests use their own database and sentinel, and the PRE_START guard refuses any database that holds the scratch sentinel, so they cannot pass for master.

Each run consumes its baseline: rebuild before every run. PowerShell, from the repository root, with the scratch container `om27-scratch` on port 5444:

```powershell
# 1. Dedicated role (once). It owns the scratch databases and nothing else.
docker exec om27-scratch psql -U postgres -c "do `$`$ begin if not exists (select 1 from pg_roles where rolname='om27_rehearsal') then create role om27_rehearsal login password 'om27-rehearsal-local'; end if; end `$`$"

# 2. Restored copy: create the empty database owned by the role. The restore follows in Git Bash.
docker exec om27-scratch psql -U postgres -c "drop database if exists auratrade_om27_v78" -c "create database auratrade_om27_v78 owner om27_rehearsal"
```

Git Bash, restoring the V78 dump into it:

```bash
docker exec -i om27-scratch pg_restore -U postgres -d auratrade_om27_v78 --no-owner --no-privileges --exit-on-error < "C:/WorkSpace/auratrade/data/nse-historical/v78-restore-copy.dump"
```

Then, for the restored copy and for the isolated database (each separately), hand the public tables to the role and add the sentinel (Git Bash, `$DB` set to the database name):

```bash
docker exec -i om27-scratch psql -U postgres -d "$DB" -v ON_ERROR_STOP=1 <<'SQL'
do $$
declare r record;
begin
  for r in select c.relname, c.relkind from pg_class c join pg_namespace n on n.oid = c.relnamespace
           where n.nspname = 'public' and c.relkind in ('r','p','v','m') and pg_get_userbyid(c.relowner) = 'postgres' loop
    if r.relkind = 'v' then execute format('alter view public.%I owner to om27_rehearsal', r.relname);
    elsif r.relkind = 'm' then execute format('alter materialized view public.%I owner to om27_rehearsal', r.relname);
    else execute format('alter table public.%I owner to om27_rehearsal', r.relname);
    end if;
  end loop;
  alter schema public owner to om27_rehearsal;
end $$;
create table if not exists om27_rehearsal_sentinel (id int primary key, token text not null);
insert into om27_rehearsal_sentinel values (1, 'om27-rehearsal-sentinel-2026-12-16') on conflict (id) do nothing;
alter table om27_rehearsal_sentinel owner to om27_rehearsal;
SQL
```

The isolated baseline is built the same way from an empty database: `create database auratrade_om27_rehearsal owner om27_rehearsal`, then start the app once against it with `SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5444/auratrade_om27_rehearsal` (jobs and feed off) so Flyway reaches V84, stop the app, copy `instrument` and `instrument_provider_key` read-only from the dev database into it, then run the ownership block above. It does not need the registrations copied: the isolated test registers them itself, as the restored test does.

Environment for each run (PowerShell):

```powershell
$env:OM27_REHEARSAL = "true"                # or OM27_RESTORED_REHEARSAL = "true" for the restored copy
$env:OM27_DB_USER = "om27_rehearsal"
$env:OM27_DB_PASSWORD = "om27-rehearsal-local"
$env:OM27_SENTINEL = "om27-rehearsal-sentinel-2026-12-16"
$env:OM27_ARCHIVE_ROOT = "C:\WorkSpace\auratrade\data\nse-historical\import-root"
$env:OM27_ISIN_FILE = "C:\WorkSpace\auratrade\data\nse-historical\quarantine-unresolved-isin-2026-12-15.txt"
$env:OM27_EVIDENCE_DIR = "C:\WorkSpace\auratrade\data\nse-historical\evidence-<head sha>"
.\mvnw.cmd -B verify -Dtest=NONE -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=HistoricalIdentityRehearsalIT -Dfailsafe.failIfNoSpecifiedTests=false
```

Use `-Dit.test=HistoricalIdentityRestoredCopyIT` with `OM27_RESTORED_REHEARSAL`. Evidence stays outside git: it holds exchange data.

## Evidence to keep

Everything below is in the window's evidence directory (`$OM27_EVIDENCE_DIR`), outside the repository: the head (`head.txt`), the built image id (`built-image-id.txt`, P5), the image id of the created app (`image-id.txt`, Step 1a), the migration log (`migration-log.txt`, Step 1c), the approved app fingerprint (`app-fingerprint-approved.txt`), the effective-configuration keys (`config-effective.txt`), every guard evidence file (`target-guard-<phase>-<stamp>-<pid>.txt`, one per guard run), `excluded-data.txt` (P1b), the P2 dump SHA-256 (`backup-sha256.txt`) and `pg_restore --list` output; the P3 comparison if it was run; `pre.txt`, `post-migrate.txt`, `live-pre.txt`, `import-baseline.txt`, `registrations-pre.txt`, `registrations.jsonl` (every response), `registrations-post.txt`, `scoped-deltas.txt` (with the key lines checked against `expected-keys.txt`), `post-run.txt`, `live-post-run.txt` and `post-replay.txt`; the JSON responses of Steps 3, 4 and 6 (`provision-*.json`, `import.json`, `replay.json`); the owner's acceptance of the backup scope; the rehearsal `summary-*.txt`, `expected-keys.txt` and per-file CSVs for each head. Keep them with the OM-27 execution report.
