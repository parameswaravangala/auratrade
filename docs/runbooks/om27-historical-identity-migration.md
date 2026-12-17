# OM-27: master migration and historical identity import

**Status: DRAFT. Not run on master.** Nothing here may run against master until the review of PR #249 accepts the exact head and the owner gives an explicit go-ahead for the window (Jira OM-27, execution order 10955). Every step says what stops the run.

Design: `docs/research/2026-12-15-om27-historical-identity-design.md` (Option A).

Shell: Git Bash for `docker compose exec` and `pg_*` commands with redirects; PowerShell where a command sets environment variables. Each block says which.

## What the run writes, and what it does not

- **Instruments:** 836 new `HISTORICAL_ONLY` rows. The 106 reused live rows (series BE or BZ) are unchanged.
- **Candles:** EQ rows only, `NSE_BHAVCOPY_RAW` DAY bars at IST midnight: 778,936 new rows. Rows in other series are **not candles**.
- **Selections and extractions:** each EQ selection for the 942 ISINs in `nse_bhavcopy_import_selection`, and an extraction marker per archive and ISIN in `historical_identity_extraction` (942 × 1,478 = 1,392,276).
- **Absences:** an allowlisted ISIN with no EQ row on a date is `NO_EQ_OBSERVATION`: 613,340 new rows in `nse_bhavcopy_absence`. An absence does not mean the share was unlisted.
- **Not written:** provider keys, watchlist rows, paper positions, paper orders, promotions. The V84 triggers refuse the first four for a historical identity. Promotion is deferred (below).

**Master is not empty at V78.** The archive table already holds the 1,478 files of the earlier import, with 411,358 absences, 1,378,500 selections and 1,378,500 raw candles for other ISINs. On master every archive is an `EXTENDED` import, not `IMPORTED`. If a run reports `IMPORTED`, it is on the wrong database: stop.

## Pinned inputs

| Input | Pin |
|---|---|
| Archive manifest, `src/main/resources/om27/nse-archive-manifest.tsv` (1,478 lines) | SHA-256 `9af667e11de09d4b6142cde10108d61250a4c7d84cc600b1976a5bae10e0a2dd` (checked in code) |
| Quarantine ISIN list, `quarantine-unresolved-isin-2026-12-15.txt` | SHA-256 `30640a0ec318e586520c778bbd6078074c29acb4657576b7cbdf2f838b73e863` (checked in code) |
| Reused live rows, sorted `isin\|id\|series` lines (106) | SHA-256 `591d6b596b6bdb665963497f4436290c9799a8fd6869e02ba7905b2cfb3645d5` (checked in code) |
| Quarantine profile, `quarantine-profile-2026-12-15.json` | SHA-256 `a3d974fa8436f22f4ddf4f5ba761962a3db87d7d54f471c94b23acd23c719950`. **Operator record only: no code reads it.** |

The manifest is the authority for archive bytes; the database registration (`nse_bhavcopy_expected_hash`, immutable) is a second witness. A changed master (different reused mapping, different counts) refuses the run. Do not change a pin to make a run pass: stop and review.

Both `provision` and `importArchives` run the same preflight first: live and historical counts, and the reused-row mapping digest. `importArchives` also refuses unless all 836 historical identities are provisioned.

## Digests

All digests cover the **V78 columns only**. `identity_scope` and `instrument_live` do not exist at V78, so they are not used before the migration. Candles are read from `candle_day` and `candle_intraday`: `candle_m1_*` and `candle_quality` are left out of the backup, as the nightly backup does (ADR 0078).

- `instrument`, columns `(id, exchange, trading_symbol, series, segment, instrument_type, name, exchange_token, tick_size, lot_size, first_seen_on, last_seen_on, isin)`, restricted to `id <= MAX_ID` (the largest id at V78).
- `instrument_provider_key` and `nse_bhavcopy_archive`, all rows.
- `nse_bhavcopy_absence` and `nse_bhavcopy_import_selection` rows stamped before `RUN_START`, and `candle_day` rows with `source = 'NSE_BHAVCOPY_RAW'` stamped before `RUN_START`.
- `candle_day` and `candle_intraday` rows that are not NSE raw: a count and an order-independent checksum, `sum(hashtext(row::text))`. The full digest is too large for these.

Each digest is `sha256` over the sorted text rows (one line per row), or the checksum above, so a changed or missing row changes it. `RUN_START` is `clock_timestamp()` read on master just before Step 3. Rows written by this run carry later timestamps, so the pre-existing rows can be checked without counting the new ones.

## Preconditions, in order

**P1. Quiesce the writers first.** Git Bash:

```bash
docker compose stop app backup
docker compose ps
docker compose exec -T db psql -U aura -d auratrade -At -c "select * from job_lock"
```

Stop unless `app` and `backup` are stopped and `job_lock` holds no unexpired lease.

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
sha256sum "backups/om27-pre-$TS.dump"
echo "$TS" > backups/om27-pre-latest.txt
```

**P3. Restore the backup into an alternate database, and compare it with master.** Git Bash:

```bash
set -euo pipefail
TS=$(cat backups/om27-pre-latest.txt)
docker compose exec -T db createdb -U aura "auratrade_restore_$TS"
docker compose exec -T db pg_restore -U aura -d "auratrade_restore_$TS" --no-owner --exit-on-error < "backups/om27-pre-$TS.dump"
```

Then run the P4 queries against **both** `auratrade` and `auratrade_restore_$TS`. The outputs must be identical. If they differ, stop: the backup is not a recovery. The restored database is kept until the run is accepted; it is the recovery target.

**P4. Pre-run digests on master.** Git Bash, saved to `evidence/pre.txt`. Stop unless the Flyway version is 78:

```bash
docker compose exec -T db psql -U aura -d auratrade -At -c "select max(version::int) from flyway_schema_history where success" > evidence/flyway-pre.txt
test "$(cat evidence/flyway-pre.txt)" = "78"
docker compose exec -T db psql -U aura -d auratrade -At -c "select max(id) from instrument" > evidence/max-id.txt
MAX_ID=$(cat evidence/max-id.txt)
docker compose exec -T db psql -U aura -d auratrade -At > evidence/pre.txt <<SQL
select 'instrument', count(*), encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select (id, exchange, trading_symbol, series, segment, instrument_type, name, exchange_token, tick_size, lot_size, first_seen_on, last_seen_on, isin)::text as x from instrument where id <= $MAX_ID) s;
select 'provider_keys', count(*), encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select (provider, provider_key, instrument_id, first_seen_on, last_seen_on)::text as x from instrument_provider_key) s;
select 'archives', count(*), encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select (id, trading_date, file_name, file_sha256, file_bytes, data_rows)::text as x from nse_bhavcopy_archive) s;
select 'absences', count(*), encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select (archive_id, isin, reason, recorded_at)::text as x from nse_bhavcopy_absence) s;
select 'selections', count(*), encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select (archive_id, instrument_id, isin, bar_interval, source, ts, origin, selected_at)::text as x from nse_bhavcopy_import_selection) s;
select 'raw_candles', count(*), encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select (instrument_id, bar_interval, ts, open, high, low, close, volume, source, ingested_at, history_confirmed_at)::text as x from candle_day where source = 'NSE_BHAVCOPY_RAW') s;
select 'other_day_count', count(*) from candle_day where source <> 'NSE_BHAVCOPY_RAW';
select 'other_intraday_count', count(*) from candle_intraday;
select 'other_candles_checksum', coalesce(sum(hashtext(x)::bigint), 0)::text from (
  select (instrument_id, bar_interval, ts, open, high, low, close, volume, source, ingested_at, history_confirmed_at)::text as x from candle_day where source <> 'NSE_BHAVCOPY_RAW'
  union all
  select (instrument_id, bar_interval, ts, open, high, low, close, volume, source, ingested_at, history_confirmed_at)::text from candle_intraday) s;
SQL
```

Run the same queries against the restore for P3 and compare. Keep both outputs.

**P5. Effective configuration.** PowerShell:

```powershell
docker compose config --format json | Select-String -Pattern "SPRING_DATASOURCE_URL|AURATRADE_JOBS_ENABLED|AURATRADE_MARKETDATA_UPSTOX_STREAM_ENABLED"
```

The `app` service must point at the `auratrade` database and the jobs and feed must be off for the window. If the compose file does not pass these through, stop and make a reviewed change first.

## The window

Runs only after P1 to P5 pass.

**Step 1. Migrations V79 to V84.** PowerShell:

```powershell
$env:AURATRADE_JOBS_ENABLED = "false"
$env:AURATRADE_MARKETDATA_UPSTOX_STREAM_ENABLED = "false"
docker compose --profile app up -d app
docker compose logs app | Select-String "Successfully applied|Current version"
docker compose stop app
```

Expect `Successfully applied 6 migrations` and `Current version of schema "public": 84`. Any failure goes to Recovery.

**Step 2. Pre-existing rows and live readers after the migration.** Git Bash. Repeat the P4 queries with the same `MAX_ID`, save to `evidence/post-migrate.txt`, and compare with `pre.txt`: every line must match. Then the live readers, which see only `LIVE_MASTER` rows through `instrument_live`:

```bash
MAX_ID=$(cat evidence/max-id.txt)
docker compose exec -T db psql -U aura -d auratrade -At -c "select count(*), encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex') from (select (id, exchange, trading_symbol, series, segment, instrument_type, name, exchange_token, tick_size, lot_size, first_seen_on, last_seen_on, isin)::text as x from instrument_live where id <= $MAX_ID) s"
```

Its output must equal the `instrument` line of `pre.txt`. Stop on any difference.

**Step 2b. Register the pinned archive hashes.** The importer refuses any archive that does not have exactly one row in `nse_bhavcopy_expected_hash`, and the master has none today (the earlier import did not register them). Register the 1,478 hashes from the pinned manifest through the campaign's registration endpoint, one call per file. The table is append-only and sits outside the P4 digests. Git Bash, from the repository root. The run stops unless the table is empty before and holds exactly 1,478 rows after:

```bash
set -euo pipefail
docker compose exec -T db psql -U aura -d auratrade -At -c "select count(*) from nse_bhavcopy_expected_hash" > evidence/registrations-pre.txt
test "$(cat evidence/registrations-pre.txt)" = "0"
while IFS=$'\t' read -r name sha; do
  iso=$(date -d "$(echo "$name" | sed -E 's/^cm([0-9]{2})([A-Z]{3})([0-9]{4})bhav.*/\1 \2 \3/')" +%F)
  scripts/dev/aura-curl.sh POST /dev/marketdata/nse-bhavcopy/campaign/expected-hash "{\"date\":\"$iso\",\"sha256\":\"$sha\",\"sourceRef\":\"nse-archive-manifest\"}"
done < src/main/resources/om27/nse-archive-manifest.tsv > evidence/registrations.txt
docker compose exec -T db psql -U aura -d auratrade -At -c "select count(*) from nse_bhavcopy_expected_hash" > evidence/registrations-post.txt
test "$(cat evidence/registrations-post.txt)" = "1478"
```

Expect every line of `evidence/registrations.txt` to report `"newlyRegistered": true` and `"verification"` to be present. A different value for a date is refused by the endpoint; any refusal stops the run.

**Step 3. Provision the historical identities.** Feature flag on for the window: `AURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ENABLED=true`, with `AURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ARCHIVE_ROOT` and `..._ISIN_FILE` set. Start the app as in Step 1, sign in as the owner, then (Git Bash):

```bash
docker compose exec -T db psql -U aura -d auratrade -At -c "select clock_timestamp()::text" > evidence/run-start.txt
scripts/dev/aura-curl.sh POST /dev/marketdata/historical-identities/provision '{"dryRun": true}'
scripts/dev/aura-curl.sh POST /dev/marketdata/historical-identities/provision '{"dryRun": false}'
scripts/dev/aura-curl.sh POST /dev/marketdata/historical-identities/provision '{"dryRun": false}'
```

Expect the dry run: `archives: 1478`, `isins: 942`, `liveRows: 106`, `newHistorical: 836`. The first write: `newHistorical: 836`, `historicalAfter: 836`. The second write: `newHistorical: 0`, `alreadyHistorical: 836`. Any other value stops the run.

**Step 4. Import the archives** (writes candles; `confirm` is required):

```bash
scripts/dev/aura-curl.sh POST /dev/marketdata/historical-identities/import '{"confirm": true}' > evidence/import.json
```

Expect `files: 1478`, no `IMPORTED` in `outcomes`, `inserted: 778936`, `alreadyPresent: 0`, `noEqObservations: 613340`. The importer's refusals ("historical identities are not all provisioned", "pinned (ISIN, id, series) mapping", or any file refusal) stop the run.

**Step 5. Scoped deltas and pre-existing rows.** Git Bash. The new rows are exactly those stamped at or after `RUN_START`:

```bash
RUN_START=$(cat evidence/run-start.txt)
docker compose exec -T db psql -U aura -d auratrade -At -v run="$RUN_START" <<'SQL'
select 'new_selections', count(*), count(*) filter (where isin in (select isin from instrument where identity_scope = 'HISTORICAL_ONLY')) from nse_bhavcopy_import_selection where selected_at >= :'run'::timestamptz;
select 'new_absences', count(*), count(*) filter (where isin in (select isin from instrument where identity_scope = 'HISTORICAL_ONLY')) from nse_bhavcopy_absence where recorded_at >= :'run'::timestamptz;
select 'new_raw_candles', count(*) from candle_day where source = 'NSE_BHAVCOPY_RAW' and ingested_at >= :'run'::timestamptz;
select 'new_extractions', count(*) from historical_identity_extraction where extracted_at >= :'run'::timestamptz;
SQL
```

Expected: `new_selections 778936` (all in scope), `new_absences 613340` (all in scope), `new_raw_candles 778936`, `new_extractions 1392276`. Then repeat the pre-existing digests of P4, filtered to rows stamped before `RUN_START`, and compare with `pre.txt`: every line must match.

**Step 6. Replay.** Run Step 4 again. Expect only `REPLAYED` in `outcomes`, `inserted: 0`, and the Step 5 counts unchanged.

**Step 7. Restart as normal.** PowerShell:

```powershell
Remove-Item Env:AURATRADE_JOBS_ENABLED, Env:AURATRADE_MARKETDATA_UPSTOX_STREAM_ENABLED, Env:AURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ENABLED
docker compose --profile app up -d
```

Confirm in the Operations Center that no job failed and that the next EOD run completes.

## Promotion: deferred, fails closed

This run never promotes a `HISTORICAL_ONLY` row to `LIVE_MASTER`. Promotion needs the transaction flag `auratrade.promote_instrument`, which nothing sets outside tests. There is no validated promotion path yet. Until one is reviewed, no row may be promoted; Step 2's `instrument_live` comparison fails if one is.

## Recovery

**Do not drop master as the first action.** Master keeps every row it had, which is the evidence.

- **A failure before Step 4 is accepted:** stop `app` and `backup`, and investigate on master. The migrations are forward-only: do not edit them or their history rows.
- **A rollback is needed:** the alternate database `auratrade_restore_<TS>` was checked against master at P3. Cut over by renaming, not dropping:

  ```bash
  docker compose stop app backup
  docker compose exec -T db psql -U aura -d postgres -c "alter database auratrade rename to auratrade_om27_failed_$TS"
  docker compose exec -T db psql -U aura -d postgres -c "alter database auratrade_restore_$TS rename to auratrade"
  docker compose --profile app up -d
  ```

  The failed database is kept and can be renamed back. **Cost:** the restored database has no 1-minute candle data, because `candle_m1_*` is excluded from the backup. Intraday history is empty until the backfill in `docs/runbooks/always-on.md` has run. Use the cutover only when master cannot be repaired.

## Rehearsal (scratch only, never master)

Two rehearsals run on the exact head. Each refuses to start unless `Om27RehearsalGuard` passes: the datasource is the scratch URL (localhost port 5444), the login is the dedicated role `om27_rehearsal`, the sentinel matches, and the baseline matches. The datasource is fixed in each test's annotation, so Spring cannot use another one.

- **Isolated** (`HistoricalIdentityRehearsalIT`, database `auratrade_om27_rehearsal`, empty archive baseline at V84): 836 instruments, 1,478 `IMPORTED`, 778,936 candles, 613,340 absences, 1,392,276 extractions, a replay with zero inserts, and an independent check of the EQ prices against the zip files.
- **Restored copy** (`HistoricalIdentityRestoredCopyIT`, database `auratrade_om27_v78`, a restore of the V78 dump of the dev database, which holds no registrations): it requires zero registrations at baseline, registers the 1,478 pinned hashes itself (Step 2b on master), then Flyway migrates it forward, the pre-existing rows are checked, and the new rows are checked by scope. Its outcomes are `EXTENDED`, as on master.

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

The isolated baseline is built the same way from an empty database: `create database auratrade_om27_rehearsal owner om27_rehearsal`, then start the app once against it with `SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5444/auratrade_om27_rehearsal` (jobs and feed off) so Flyway reaches V84, stop the app, copy `instrument` and `instrument_provider_key` read-only from the dev database into it, register the 1,478 hashes from the pinned manifest into `nse_bhavcopy_expected_hash`, then run the ownership block above.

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

The P2 dump SHA-256 and `pg_restore --list` output; the P3 comparison; `evidence/pre.txt`, `evidence/post-migrate.txt` and the Step 5 output; the responses of Steps 2 to 6; the rehearsal `summary.txt` and per-file CSVs for each head. Keep them with the OM-27 execution report.
