# OM-27: master migration and historical identity import

**Status: DRAFT. Not run on master.** Nothing here may run against master until the review of PR #249 accepts the exact head and the owner gives an explicit go-ahead for the window (Jira OM-27, execution order 10955). Every step says what stops the run.

Design: `docs/research/2026-12-15-om27-historical-identity-design.md` (Option A).

Shell: Git Bash for `docker compose` and `pg_*` commands with redirects; PowerShell only where a command sets environment variables. Every block sets `set -o pipefail` (Git Bash) so a failing command fails the step. Every `psql` runs with `-v ON_ERROR_STOP=1`. Every write to the API goes through `scripts/dev/aura-curl.sh`, which exits non-zero on any HTTP error (4xx or 5xx).

The SQL lives in `scripts/om27/` and is used both for the pre-run digests and for the checks after it, so both sides run the same text:

- `scripts/om27/digests.sql`: pre-existing rows over the V78 columns (P4 and Step 5).
- `scripts/om27/live-reader.sql`: the live reader and exposure (after Step 1, Step 5 and Step 6).
- `scripts/om27/scoped-deltas.sql`: new rows and their scope (Step 5).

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
| Image | The exact commit and image id, recorded in `evidence/head.txt` at P5 |

The manifest is the authority for archive bytes; the database registration (`nse_bhavcopy_expected_hash`, immutable) is a second witness. A changed master (different reused mapping, different counts) refuses the run. Do not change a pin to make a run pass: stop and review.

Both `provision` and `importArchives` run the same preflight first: live and historical counts, and the reused-row mapping digest. `importArchives` also refuses unless all 836 historical identities are provisioned.

## Paths for the window

Every `evidence/` path in this runbook means `$OM27_EVIDENCE_DIR/` (Git Bash) or `$env:OM27_EVIDENCE_DIR\` (PowerShell): one pinned evidence directory, outside the repository, created before the first write. The cookie jar is `OM27_COOKIE_JAR`, a separate path that `scripts/dev/aura-curl.sh` uses when it is set (and refuses if it is a symbolic link or lies inside the evidence directory). `OM27_API_BASE` pins the backend the same way. Set these once, in the PowerShell session that starts the app (Step 1). Both are read-only inside the container through the override (`docker-compose.om27.yml`):

```powershell
$env:OM27_ARCHIVE_ROOT = "C:\WorkSpace\auratrade\data\nse-historical\import-root"
$env:OM27_ISIN_FILE = "C:\WorkSpace\auratrade\data\nse-historical\quarantine-unresolved-isin-2026-12-15.txt"
```

Compose stops and reports an error if either is missing. The override forces the jobs and the live feed off, turns the historical identity commands on, and sets the archive paths, whatever `.env` or the dev profile says.

## Digests

All digests cover the **V78 columns only**. `identity_scope` and `instrument_live` do not exist at V78, so they are not used before the migration. Candles are read from `candle_day` and `candle_intraday`: `candle_m1_*` and `candle_quality` are left out of the backup, as the nightly backup does (ADR 0078). `scripts/om27/digests.sql` computes them; `run_start` excludes rows stamped at or after the run start.

## Development-only recovery exception (comment 10976)

This exception applies to OM-27 development work only. It does not authorise a master window. A window is requested separately, as described at the end of this section.

- Not required for development: a full minute and quality backup, a new full restore rehearsal, a search for another drive, or storage expansion. Their absence is recorded as residual risk.
- Residual risk, recorded: about 166 GB of minute data, including indexes, and about 352 MB of `candle_quality` are excluded from the nightly dumps. No verified recoverable copy of them exists.
- Preserve every existing partial backup and all data. Do not delete, relocate or buy storage.
- **Development path, explicit.** Step P3 (a new restore into an alternate database) is not run. Its evidence is replaced by the existing partial-backup evidence and the accepted rehearsal oracle (`expected-keys.txt` and the restored-copy test), both already recorded. No provider restart is performed: Step 7 is not run, and the app stays stopped after Step 6 unless the owner decides otherwise and the ACTIVE_IMPORT guard passes with jobs and the feed off.
- **No automatic cutover or rollback.** The database renames in Recovery are never run by a script or by default. Each one is an owner decision taken at that moment, after the guard passes, and is recorded in the evidence.
- Production backup and restore certification remains mandatory before any production use. This exception does not change that gate.
- Before a master migration or import, the window request must state: the exact master target (the guard's PRE_START and ACTIVE_IMPORT output), quiescence (no writer running other than the approved app during the import), the existing partial backup and its availability, and operational free space for the migration, import and WAL. Free space is measured against that work, not against the roughly 170 GB a full restore would need. The request is submitted once, as a concise execution window, for explicit authorisation. It is submitted only after the guard and CI pass.

## Preconditions, in order

**P1. Quiesce the writers, then prove the target.** Git Bash.

```bash
set -o pipefail
export OM27_EVIDENCE_DIR=<existing evidence directory, outside the repository>
export OM27_COOKIE_JAR=<cookie jar path, outside OM27_EVIDENCE_DIR>
mkdir -p "$OM27_EVIDENCE_DIR"
# Every compose command names the project and the files. There is no implicit project.
COMPOSE="-p auratrade -f docker-compose.yml -f docker-compose.om27.yml"
DB_ID=$(docker compose $COMPOSE ps -q db)
BK_ID=$(docker compose $COMPOSE ps -q backup)
# Validate the backup before anything is stopped: it must belong to this project and be the backup service.
docker inspect -f '{{index .Config.Labels "com.docker.compose.project"}}|{{index .Config.Labels "com.docker.compose.service"}}' "$BK_ID"
# Stop only that container, by its validated id. Stop unless the line above printed auratrade|backup.
docker stop "$BK_ID"
# Prove the target and quiescence. The guard is read-only and refuses on any mismatch.
export OM27_PHASE=PRE_START OM27_COMPOSE_PROJECT=auratrade \
       OM27_COMPOSE_FILES=docker-compose.yml,docker-compose.om27.yml \
       OM27_DB_CONTAINER=auratrade-db-1 OM27_DB_CONTAINER_ID="$DB_ID" \
       OM27_DB_VOLUME=auratrade_pgdata OM27_DB_NAME=auratrade OM27_DB_USER=aura \
       OM27_SYSTEM_ID=7712023237386952742 OM27_EXPECT_SCHEMA=78
export OM27_MIN_FREE_BYTES=<owner's figure, in bytes>
bash scripts/om27/target-guard.sh
```

**Do not stop by compose project.** The label `auratrade` is also carried on this host by `aura-s24-replay-auth-app` (running, its own data, not part of the target). A project-wide `docker compose stop` would stop it. Its disposition is an owner decision; the guard refuses until it is decided.

The guard (`scripts/om27/target-guard.sh`, fixture tests in `scripts/om27/target-guard.test.sh`) refuses unless every value matches exactly: the compose project and database container with their identity labels, exactly one mount of the approved volume on the Postgres data path, the database name and login, the cluster system identifier (`7712023237386952742`, read from the master on 18 Dec 2026), the absence of the rehearsal sentinel, every running container is the approved database (PRE_START; ACTIVE_IMPORT adds only the pinned app), no unexpired `job_lock` lease, Flyway at the expected version, and free space at or above `OM27_MIN_FREE_BYTES`. Every Docker, Compose, psql and curl call is checked: a failed or partial enumeration refuses, and it is never read as "nothing running". It writes one new file, `evidence/target-guard-<phase>-<stamp>-<pid>.txt`, and never overwrites. A refusal names the failed check. The `om27op` disposable stack would have passed the old database-name check; the project and system identifier checks refuse it.

The guard has two phases, and each write or start runs the phase that matches it:

- **PRE_START** runs before the Step 1 start (the Flyway migration V79 to V84 runs on that start). It requires every running container to be the approved database, and Flyway at 78. The DB id is the one recorded above (`OM27_DB_CONTAINER_ID`); a changed id is a stale target.
- **ACTIVE_IMPORT** runs after Step 1 and before Steps 2b to 6. It requires Flyway at 84, the approved app running and pinned by container id, image id and configuration fingerprint (`OM27_APP_FINGERPRINT`, the sha256 of the inspected environment, network and port bindings, recorded at approval), its pinned API (`OM27_API_BASE`) answering `"status":"UP"`, the running containers to be exactly the approved database and app, and no unexpired job lease. A replay or unknown app, or a changed configuration, refuses.

Example for ACTIVE_IMPORT (Git Bash), with the approved app id, image id and fingerprint recorded at approval:

```bash
export OM27_PHASE=ACTIVE_IMPORT OM27_EXPECT_SCHEMA=84 \
       OM27_APP_CONTAINER_ID=<approved app id> OM27_APP_IMAGE_ID=<approved image id> \
       OM27_APP_FINGERPRINT=<approved sha256> OM27_API_BASE=<pinned API base>
bash scripts/om27/target-guard.sh
```

`evidence/` is created here, before any file is written to it.

**P1b. Measure the data the backup leaves out (read-only).** Git Bash. `scripts/om27/excluded-data-size.sql` reads catalogue sizes and planner estimates only, so it scans no minute data. It writes `evidence/excluded-data.txt`, which records what the backup scope (below) leaves out of the dump:

```bash
set -euo pipefail
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U aura -d auratrade -At < scripts/om27/excluded-data-size.sql > evidence/excluded-data.txt
cat evidence/excluded-data.txt
```

The sizes are for the partitions `candle_m1_*` and `candle_quality`, the same set the backup excludes. The row counts are estimates. Master is measured only in the owner's window, after the owner has been told what it reads.

**P2. Backup, with every failure fatal.** Git Bash. The flags match the nightly backup (`scripts/backup/backup-loop.sh`):

```bash
set -euo pipefail
TS=$(date -u +%Y%m%dT%H%M%SZ)
mkdir -p backups
docker compose exec -T db pg_dump -U aura -d auratrade --format=custom --no-owner --no-privileges \
  --exclude-table-data='candle_m1_*' --exclude-table-data=candle_quality > "backups/om27-pre-$TS.dump"
test -s "backups/om27-pre-$TS.dump"
docker compose exec -T db pg_restore --list < "backups/om27-pre-$TS.dump" > "backups/om27-pre-$TS.list"
test -s "backups/om27-pre-$TS.list"
sha256sum "backups/om27-pre-$TS.dump" | tee evidence/backup-sha256.txt
echo "$TS" > backups/om27-pre-latest.txt
```

**Backup scope (owner acceptance required).** The dump leaves out `candle_m1_*` and `candle_quality`, as the nightly backup does. A restore therefore has no 1-minute history, and the recovery point is the time of this dump. Intraday history can be rebuilt with the backfill in `docs/runbooks/always-on.md`. Before Step 1 the owner records acceptance here, or the minute data is preserved by a separate, reviewed backup:

`Owner acceptance of the backup scope: ____________________ (name, date)`

**P3. Restore the backup into an alternate database, and compare it with master.** Git Bash:

```bash
set -euo pipefail
TS=$(cat backups/om27-pre-latest.txt)
docker compose exec -T db createdb -U aura "auratrade_restore_$TS"
if ! docker compose exec -T -e PGOPTIONS='-c max_parallel_maintenance_workers=0' db pg_restore -U aura -d "auratrade_restore_$TS" --no-owner --exit-on-error < "backups/om27-pre-$TS.dump"; then
  # Remove only the target this step created, so a failed restore cannot be mistaken for a recovery copy.
  docker compose exec -T db dropdb -U aura "auratrade_restore_$TS"
  echo "restore failed: auratrade_restore_$TS dropped" >&2
  exit 1
fi
```

The restore sets `max_parallel_maintenance_workers=0` for its own session only, which is the setting the restores that completed used (no persistent server configuration is changed). **Unresolved:** during the rehearsal run of 2026-12-17, three restores of this dump ended with exit code 2, the backend terminated during an `ALTER TABLE ... ADD CONSTRAINT ... PRIMARY KEY`. The same dump restored cleanly when run alone and with the setting above. The cause is not confirmed: the container was not OOM-killed (`OOMKilled=false`). Treat a restore that exits 2 as a failed restore, not a recovery, and do not proceed past P3 until a clean restore and the digests in P3 match.

Then run the digests on both databases and compare them (P4 shows the command). The outputs must be identical. If they differ, stop: the backup is not a recovery. The restored database is kept until the run is accepted; it is the recovery target.

**P4. Pre-run digests on master.** Git Bash, saved to `evidence/pre.txt`. Stop unless the Flyway version is 78:

```bash
set -euo pipefail
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U aura -d auratrade -At -c "select max(version::int) from flyway_schema_history where success" > evidence/flyway-pre.txt
test "$(cat evidence/flyway-pre.txt)" = "78"
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U aura -d auratrade -At -c "select max(id) from instrument" > evidence/max-id.txt
MAX_ID=$(cat evidence/max-id.txt)
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U aura -d auratrade -At -v max_id="$MAX_ID" -v run_start=infinity < scripts/om27/digests.sql > evidence/pre.txt
test -s evidence/pre.txt
```

Run the same script against the restore for P3 (`-d "auratrade_restore_$TS"`) and compare with `diff`. Keep both outputs.

**P5. The exact head, a clean build of it, and the effective configuration.** PowerShell, from the repository root, with the two paths above set. The build is of the committed head only: the image carries the commit in its `org.opencontainers.image.revision` label, and Step 1 checks that label.

```powershell
$head = git rev-parse HEAD
git status --porcelain --untracked-files=no
if ($LASTEXITCODE -ne 0) { throw "git status failed" }
```

Stop unless the `git status` line printed nothing (no tracked change). Then build and record:

```powershell
$env:OM27_GIT_REVISION = $head
$head | Tee-Object -FilePath evidence\head.txt
docker compose -f docker-compose.yml -f docker-compose.om27.yml --profile app build --no-cache app
docker compose -f docker-compose.yml -f docker-compose.om27.yml --profile app config --format json | Select-String -Pattern "JOBS_ENABLED|UPSTOX_STREAM_ENABLED|HISTORICAL_IDENTITY|DB_URL|GIT_REVISION" | Tee-Object -FilePath evidence\config-effective.txt
```

Expect `JOBS_ENABLED` and `UPSTOX_STREAM_ENABLED` to be `"false"`, `HISTORICAL_IDENTITY_ENABLED` to be `"true"`, `DB_URL` to be `jdbc:postgresql://db:5432/auratrade`, and `GIT_REVISION` to be the head in `evidence/head.txt`. Stop on any other value, or if the build fails.

## The window

Runs only after P1 to P5 pass. The app is started once in Step 1 and stays up through Step 4. Sign in once, when Step 2b asks.

**Step 1. Migrations V79 to V84, with the app started under the override.** PowerShell, with the paths from "Paths for the window" set. The image is checked **before** the app starts, because Flyway runs on startup and would write to master first:

```powershell
$env:OM27_GIT_REVISION = (Get-Content evidence\head.txt)
$compose = @("-f", "docker-compose.yml", "-f", "docker-compose.om27.yml", "--profile", "app")
docker compose @compose up --no-start --no-build app
$cid = docker compose @compose ps -a -q app
$rev = docker inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' $cid
if ($rev -ne (Get-Content evidence\head.txt)) { throw "the app image is revision $rev, not the head: nothing has started" }
docker inspect --format '{{.Image}}' $cid | Tee-Object -FilePath evidence\image-id.txt
# Run the PRE_START guard now, from Git Bash, with the P1 variables: bash scripts/om27/target-guard.sh
# (OM27_PHASE=PRE_START, OM27_EXPECT_SCHEMA=78). A refusal stops the run here, before the start below.
docker compose @compose start db app
$running = docker inspect --format '{{.Image}}' $cid
if ($running -ne (Get-Content evidence\image-id.txt)) { throw "the running app image is not the checked image" }
docker compose logs app | Select-String "Successfully applied|Current version"
```

`--no-build` uses the image built in P5 and nothing else. The label check happens while the container is created but not started, so a stale or wrong image stops the run before any migration runs. The image id is recorded in `evidence/image-id.txt`, and the running container must use the same id. Expect `Successfully applied 6 migrations` and `Current version of schema "public": 84`. Any failure goes to Recovery. The app stays up for Steps 2b to 4, and **before Step 2b** run the ACTIVE_IMPORT guard (`OM27_PHASE=ACTIVE_IMPORT`, `OM27_EXPECT_SCHEMA=84`, with the approved app id, image id, fingerprint and pinned API). A refusal stops the run; a replay or unknown app refuses there too.

**Step 2. Pre-existing rows and live readers after the migration.** Git Bash:

```bash
set -euo pipefail
MAX_ID=$(cat evidence/max-id.txt)
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U aura -d auratrade -At -v max_id="$MAX_ID" -v run_start=infinity < scripts/om27/digests.sql > evidence/post-migrate.txt
diff evidence/pre.txt evidence/post-migrate.txt
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U aura -d auratrade -At -v max_id="$MAX_ID" < scripts/om27/live-reader.sql > evidence/live-pre.txt
grep '^instrument|' evidence/live-pre.txt | diff - <(grep '^instrument|' evidence/pre.txt)
```

Both `diff` commands must print nothing. `live-pre.txt` also holds the exposure counts, which must all be `0` (the `historical_only_rows` count is `0` here, before provisioning). The live reader reads the whole `instrument_live` view, so a row added later with any id reaches the comparison.

Then check the import tables start empty, because the Step 5 key checks assume it (Git Bash):

```bash
set -euo pipefail
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U aura -d auratrade -At -c "select (select count(*) from historical_identity_observation) || '|' || (select count(*) from historical_identity_extraction)" > evidence/import-baseline.txt
test "$(cat evidence/import-baseline.txt)" = "0|0"
```

Stop unless the output is `0|0`.

**Step 2b. Register the pinned archive hashes.** The importer refuses any archive without exactly one row in `nse_bhavcopy_expected_hash`, and the master has none today. Sign in first, as the owner (this prompts for the password in the terminal):

```bash
scripts/dev/aura-curl.sh signin <owner-username>
scripts/dev/aura-curl.sh GET /api/v1/auth/me
```

A successful sign-in prints `Signed in as <owner-username>.` and exits 0. A refusal prints the HTTP status and the server's body and exits 1. `scripts/dev/aura-curl.test.sh` checks both against a local stand-in, with the real curl. The script passes the password as a curl argument, so it is visible to other programs on this machine while the request runs: sign in only on the operator's own machine. Then check that `/api/v1/auth/me` names the owner. Then register the 1,478 hashes, one call per file, through the campaign's registration endpoint. Git Bash, from the repository root. The run stops unless the table is empty before and holds exactly 1,478 rows after, and every response says it was newly registered:

```bash
set -euo pipefail
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U aura -d auratrade -At -c "select count(*) from nse_bhavcopy_expected_hash" > evidence/registrations-pre.txt
test "$(cat evidence/registrations-pre.txt)" = "0"
: > evidence/registrations.jsonl
while IFS=$'\t' read -r name sha; do
  iso=$(date -d "$(echo "$name" | sed -E 's/^cm([0-9]{2})([A-Z]{3})([0-9]{4})bhav.*/\1 \2 \3/')" +%F)
  scripts/dev/aura-curl.sh POST /dev/marketdata/nse-bhavcopy/campaign/expected-hash "{\"date\":\"$iso\",\"sha256\":\"$sha\",\"sourceRef\":\"nse-archive-manifest\"}" \
    | tee -a evidence/registrations.jsonl \
    | node -e 'const j=JSON.parse(require("fs").readFileSync(0,"utf8")); if (j.newlyRegistered!==true) { console.error("not newly registered"); process.exit(1); }'
done < src/main/resources/om27/nse-archive-manifest.tsv
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U aura -d auratrade -At -c "select count(*) from nse_bhavcopy_expected_hash" > evidence/registrations-post.txt
test "$(cat evidence/registrations-post.txt)" = "1478"
test "$(wc -l < evidence/registrations.jsonl)" = "1478"
```

The endpoint refuses a different hash for a date already registered, and every refusal stops the loop. `evidence/registrations.jsonl` keeps the body of every response, one line each, so the registrations are evidence and not only a count.

**Step 3. Provision the historical identities.** Git Bash. Each response is parsed, and the step stops on any value other than the expected one:

```bash
set -euo pipefail
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U aura -d auratrade -At -c "select clock_timestamp()::text" > evidence/run-start.txt
scripts/dev/aura-curl.sh POST /dev/marketdata/historical-identities/provision '{"dryRun": true}' | tee evidence/provision-dry-run.json \
  | node -e 'const j=JSON.parse(require("fs").readFileSync(0,"utf8")); if (!(j.archives===1478 && j.report.isins===942 && j.report.liveRows===106 && j.report.newHistorical===836)) { console.error(JSON.stringify(j)); process.exit(1); }'
scripts/dev/aura-curl.sh POST /dev/marketdata/historical-identities/provision '{"dryRun": false}' | tee evidence/provision-write.json \
  | node -e 'const j=JSON.parse(require("fs").readFileSync(0,"utf8")); if (!(j.report.newHistorical===836 && j.report.historicalAfter===836)) { console.error(JSON.stringify(j)); process.exit(1); }'
scripts/dev/aura-curl.sh POST /dev/marketdata/historical-identities/provision '{"dryRun": false}' | tee evidence/provision-replay.json \
  | node -e 'const j=JSON.parse(require("fs").readFileSync(0,"utf8")); if (!(j.report.newHistorical===0 && j.report.alreadyHistorical===836)) { console.error(JSON.stringify(j)); process.exit(1); }'
```

Each response is saved to `evidence/provision-*.json` before it is checked, so a failing check still leaves the body in evidence.

**Step 4. Import the archives** (writes candles; `confirm` is required). Git Bash. The response must match exactly:

```bash
set -euo pipefail
scripts/dev/aura-curl.sh POST /dev/marketdata/historical-identities/import '{"confirm": true}' > evidence/import.json
node -e 'const j=JSON.parse(require("fs").readFileSync("evidence/import.json","utf8")); if (!(j.files===1478 && j.outcomes.EXTENDED===1478 && !j.outcomes.IMPORTED && j.inserted===778936 && j.alreadyPresent===0 && j.noEqObservations===613340)) { console.error(JSON.stringify(j)); process.exit(1); }'
```

The importer's refusals ("historical identities are not all provisioned", "pinned (ISIN, id, series) mapping", or any file refusal) stop the run: `aura-curl.sh` exits non-zero on them.

**Step 5. Scoped deltas, pre-existing rows, and the live reader.** Git Bash. The scope is the pinned quarantine list (942 ISINs, read from the host file and sent to psql as SQL), so every count covers the approved import scope and not only the 836 new rows. `RUN_START` is the time recorded in Step 3:

```bash
set -euo pipefail
RUN_START=$(cat evidence/run-start.txt)
MAX_ID=$(cat evidence/max-id.txt)
ISIN_FILE="C:/WorkSpace/auratrade/data/nse-historical/quarantine-unresolved-isin-2026-12-15.txt"
{
  echo "create temp table om27_scope(isin text primary key);"
  tr -d '\r' < "$ISIN_FILE" | tail -n +2 | cut -f1 | grep -E '^[A-Z0-9]{12}$' | sed "s/.*/('&')/" | paste -sd, - | sed 's/^/insert into om27_scope values /; s/$/;/'
  cat scripts/om27/scoped-deltas.sql
} | docker compose exec -T db psql -v ON_ERROR_STOP=1 -U aura -d auratrade -At -v run_start="$RUN_START" > evidence/scoped-deltas.txt
cat evidence/scoped-deltas.txt
grep '^observation_rows_sum|' evidence/scoped-deltas.txt | cut -d'|' -f3 | grep -qx 882074
grep '^key_' evidence/scoped-deltas.txt | diff - evidence/expected-keys.txt
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U aura -d auratrade -At -v max_id="$MAX_ID" -v run_start="$RUN_START" < scripts/om27/digests.sql > evidence/post-run.txt
diff evidence/pre.txt evidence/post-run.txt
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U aura -d auratrade -At -v max_id="$MAX_ID" < scripts/om27/live-reader.sql > evidence/live-post-run.txt
grep '^instrument|' evidence/live-post-run.txt | diff - <(grep '^instrument|' evidence/pre.txt)
```

Expected in `scoped-deltas.txt`: `scope_rows 942`, `scope_historical_only 836`, `scope_live_master 106`, `new_selections 778936` with all of them in scope, `new_absences 613340` with all in scope, `new_raw_candles 778936` with all in scope, `new_extractions 1392276` with all in scope, and `observation_rows_sum` of 882074. The four `key_` lines are the exact key sets of the rows this run wrote (selection, absence, extraction and observation keys, each with its count and a SHA-256 of the sorted keys). They must equal `evidence/expected-keys.txt` line for line, which is the restored rehearsal's independent reading of the same archives for this head: copy it from the rehearsal's evidence folder before the window. Then the pre-existing digests must match `pre.txt` line for line (`diff` prints nothing), and the live reader must match, show `live_not_live_master` at `0`, and show every exposure count at `0`. Stop on any difference.

**Step 6. Replay.** Run the Step 4 import again and check the replay (Git Bash):

```bash
set -euo pipefail
scripts/dev/aura-curl.sh POST /dev/marketdata/historical-identities/import '{"confirm": true}' > evidence/replay.json
node -e 'const j=JSON.parse(require("fs").readFileSync("evidence/replay.json","utf8")); if (!(j.files===1478 && j.outcomes.REPLAYED===1478 && j.inserted===0)) { console.error(JSON.stringify(j)); process.exit(1); }'
scripts/dev/aura-curl.sh POST /dev/marketdata/historical-identities/provision '{"dryRun": false}' \
  | node -e 'const j=JSON.parse(require("fs").readFileSync(0,"utf8")); if (!(j.report.newHistorical===0 && j.report.alreadyHistorical===836)) { console.error(JSON.stringify(j)); process.exit(1); }'
```

Then repeat the Step 5 comparisons (the scoped deltas must be unchanged, the digests and the live reader must match) and save them as `evidence/post-replay.txt`. Expect the same numbers as Step 5.

**Step 7. Not run on the development path.** Restarting the app with the dev profile starts the provider jobs and the live feed, which the development exception does not allow. After Step 6, stop the app by its validated id and leave it stopped:

```bash
docker stop "$APP_ID"   # the id validated at the ACTIVE_IMPORT guard
```

A restart needs the owner's decision first. If it is authorised, the restart is checked with the ACTIVE_IMPORT guard, with jobs and the feed confirmed off, before anything else starts.

## Promotion: deferred, fails closed

This run never promotes a `HISTORICAL_ONLY` row to `LIVE_MASTER`. Promotion needs the transaction flag `auratrade.promote_instrument`, which nothing sets outside tests. There is no validated promotion path yet. Until one is reviewed, no row may be promoted; the `instrument_live` comparison in Step 2 and Step 5 fails if one is.

## Recovery

**Do not drop master as the first action.** Master keeps every row it had, which is the evidence.

- **A failure before Step 4 is accepted:** stop `app` and `backup` by their validated ids (never by compose project), and investigate on master. The migrations are forward-only: do not edit them or their history rows.
- **A rollback is needed:** the alternate database `auratrade_restore_<TS>` is the rollback target only if it was checked against master at P3 (or, on the development path, against the accepted rehearsal oracle). The cutover is an owner decision taken at that moment. Nothing runs it by default, and no script runs it. Before it, record the owner's decision in the evidence and run the PRE_START guard against the database being renamed. Cut over by renaming, never dropping; the containers are stopped by their validated ids, not by compose project:

  ```bash
  set -euo pipefail
  docker stop "$APP_ID" "$BK_ID"   # validated ids from P1 and the ACTIVE_IMPORT guard
  docker compose -p auratrade -f docker-compose.yml -f docker-compose.om27.yml exec -T db psql -v ON_ERROR_STOP=1 -U aura -d postgres -c "alter database auratrade rename to auratrade_om27_failed_$TS"
  docker compose -p auratrade -f docker-compose.yml -f docker-compose.om27.yml exec -T db psql -v ON_ERROR_STOP=1 -U aura -d postgres -c "alter database auratrade_restore_$TS rename to auratrade"
  ```

  The app is **not** restarted here. A restart with the dev profile starts provider jobs and the feed, so it needs the owner's decision (Step 7). The failed database is kept and can be renamed back. **Cost:** the restored database has no 1-minute candle data, because `candle_m1_*` is excluded from the backup (see the backup scope above). Use the cutover only when master cannot be repaired.

## Rehearsal (scratch only, never master)

Two rehearsals run on the exact head. Each refuses to start unless `Om27RehearsalGuard` passes: the datasource is the scratch URL (localhost port 5444), the login is the dedicated role `om27_rehearsal`, the sentinel matches, and the baseline matches. The datasource is fixed in each test's annotation, so Spring cannot use another one.

- **Isolated** (`HistoricalIdentityRehearsalIT`, database `auratrade_om27_rehearsal`, empty archive baseline at V84): 836 instruments, 1,478 `IMPORTED`, 778,936 candles, 613,340 absences, 1,392,276 extractions, 882,074 observations, a replay with zero inserts, and an independent reading of the zip files, matched by key and value: selection keys (ISIN and trading day), absence keys, extraction keys, observation keys (archive date, ISIN, series, symbol, row count), OHLCV digest, absences per day, and series totals.
- **Restored copy** (`HistoricalIdentityRestoredCopyIT`, database `auratrade_om27_v78`, a restore of the V78 dump of the dev database, which holds no registrations): it requires zero registrations at baseline and registers the 1,478 pinned hashes itself (Step 2b). It then migrates forward and checks: the pre-existing rows are unchanged; every file is `EXTENDED`; the new selections, absences, candles, extractions and observations match the independent reading exactly by key and value (the same four key sets as Step 5); the observation row sum is 882,074; the replay leaves a digest of every new row unchanged; and the live reader (the whole `instrument_live` view, not only the pre-run ids) and exposure are unchanged after the import and after the replay. It writes `expected-keys.txt`, the four key sets in the form `scoped-deltas.sql` prints them; copy it into the window's evidence for Step 5.

**Disposable operational run (2026-12-17, head `9d7eafee`).** The window sequence ran end to end on a disposable stack, not master: Compose project `om27op`, database on 127.0.0.1:5455, app on 127.0.0.1:8091, with `scripts/om27/scratch/compose.om27-scratch.yml` added to the two compose files, and `OP_OWNER_HASH` set in the shell. Its database was named `auratrade` and held no scratch sentinel, so the P1 target guard passed for it. Steps 1 to 6 passed there. Step 7 was not run, because restarting with the dev profile starts provider jobs. The Step 1 order above (label check before start) is the corrected order; the run itself checked the label before startup, then started the app with `up -d --no-build`. The run's evidence is in `evidence-op-9d7eafee`, outside git, with a SHA-256 list.

Scratch runs of the rehearsal tests use their own database and sentinel, and the P1 guard refuses any database that holds the scratch sentinel, so they cannot pass for master.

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

The head commit (`evidence/head.txt`), the image revision label and image id checked before start (`evidence/image-id.txt`, and Step 1's check), `evidence/excluded-data.txt` (P1b), the target guard (`evidence/target.txt`); the P2 dump SHA-256 (`evidence/backup-sha256.txt`) and `pg_restore --list` output; the P3 comparison; `evidence/pre.txt`, `evidence/post-migrate.txt`, `evidence/live-pre.txt`, `evidence/import-baseline.txt`, `evidence/registrations-pre.txt`, `evidence/registrations.jsonl` (every response), `evidence/registrations-post.txt`, `evidence/scoped-deltas.txt` (with the key lines checked against `evidence/expected-keys.txt`), `evidence/post-run.txt`, `evidence/live-post-run.txt` and `evidence/post-replay.txt`; the JSON responses of Steps 3, 4 and 6 (`evidence/provision-*.json`, `evidence/import.json`, `evidence/replay.json`); the owner's acceptance of the backup scope; the rehearsal `summary-*.txt`, `expected-keys.txt` and per-file CSVs for each head. Keep them with the OM-27 execution report.
