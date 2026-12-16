# OM-27: master migration and historical identity import

**Status: DRAFT. Not run on master.** Nothing here may run against master until the rehearsal evidence on the exact head is accepted independently (Jira OM-27, execution order 10955). Review corrections on PR #249 are reflected here. Every step says what stops the run.

Design: `docs/research/2026-12-15-om27-historical-identity-design.md` (Option A).

Shell: the commands are for Git Bash where they use redirects (`pg_dump`, `pg_restore`), and for PowerShell where they set environment variables. Each block says which.

## What the migration writes, and what it does not

- **Candles:** EQ rows only. `NSE_BHAVCOPY_RAW` DAY bars, one per (ISIN, IST trading day): 778,936 rows.
- **Observations:** every row the archives hold for the 942 ISINs, in every series, kept as evidence in `historical_identity_observation`: 882,074 rows (`sum(row_count)`). Of these, 778,936 are EQ and 103,138 are non-EQ (BE 84,682, BZ 14,605, SM 3,053, IL 551, BL 247). **Non-EQ rows are not candles.** They are not imported as bars.
- **Absences:** an allowlisted ISIN with no EQ row in an archive is `NO_EQ_OBSERVATION`: 613,340 rows in `nse_bhavcopy_absence`. An absence does not mean the share was unlisted.
- **Instruments:** 836 new `HISTORICAL_ONLY` rows. The 106 reused live rows (series BE or BZ) are unchanged.
- **Not written:** provider keys, watchlist rows, paper positions, paper orders, promotions. The V84 triggers refuse the first four for historical identities.

## Pinned inputs

| Input | Pin |
|---|---|
| Archive manifest, `src/main/resources/om27/nse-archive-manifest.tsv` (1,478 lines: file name, SHA-256) | SHA-256 `9af667e11de09d4b6142cde10108d61250a4c7d84cc600b1976a5bae10e0a2dd` (checked in code) |
| Quarantine ISIN list, `quarantine-unresolved-isin-2026-12-15.txt` | SHA-256 `30640a0ec318e586520c778bbd6078074c29acb4657576b7cbdf2f838b73e863` (checked in code) |
| Reused live rows, sorted `isin|id|series` lines (106) | SHA-256 `591d6b596b6bdb665963497f4436290c9799a8fd6869e02ba7905b2cfb3645d5` (checked in code) |
| Quarantine profile, `quarantine-profile-2026-12-15.json` | SHA-256 `a3d974fa8436f22f4ddf4f5ba761962a3db87d7d54f471c94b23acd23c719950`. **Operator record only: no code reads or checks it.** |
| Counts | 942 ISINs; 1,478 archives (2014-01-01 to 2019-12-31); 106 reused; 836 new |

The manifest pin is the authority for archive bytes. The database registration (`nse_bhavcopy_expected_hash`, immutable) is a second witness; a file must match both. A changed master (different reused mapping, different counts) refuses the run. Do not update a pin to make a run pass: stop and review.

## Preconditions

**P1. Backup, verified before any write.** Git Bash:

```bash
mkdir -p backups
docker compose exec -T db pg_dump -U aura -d auratrade --format=custom > backups/om27-pre-$(date -u +%Y%m%dT%H%M%SZ).dump
ls -l backups/om27-pre-*.dump
sha256sum backups/om27-pre-*.dump
docker compose exec -T db pg_restore --list < backups/om27-pre-<UTC>.dump | tail -3
```

Restore it into a check database and compare the pre-run digests (P3) there. Git Bash:

```bash
docker compose exec -T db createdb -U aura om27_restore_check
docker compose exec -T db pg_restore -U aura -d om27_restore_check --no-owner < backups/om27-pre-<UTC>.dump
docker compose exec -T db psql -U aura -d om27_restore_check -At -c "select count(*) from instrument"
docker compose exec -T db dropdb -U aura om27_restore_check
```

Do not continue unless the restored counts equal the live counts recorded in P3.

**P2. Writers quiesced.** Git Bash / PowerShell (the same command):

```bash
docker compose stop app backup
docker compose ps
```

Stop if `app` or `backup` is still running. Confirm in the Operations Center that no job is running and no lease is held. The `ollama` and `db` services can stay up.

**P3. Pre-run digests and counts.** Git Bash, saved to `evidence/pre.txt`:

```bash
docker compose exec -T db psql -U aura -d auratrade -At <<'SQL' > evidence/pre.txt
select 'instrument', count(*) from instrument;
select 'live_master_digest', encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select t::text as x from instrument t where identity_scope = 'LIVE_MASTER') s;
select 'provider_keys_digest', encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select t::text as x from instrument_provider_key t) s;
select 'other_candles_digest', encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select t::text as x from candle t where source <> 'NSE_BHAVCOPY_RAW') s;
select 'instrument_live_digest', encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select t::text as x from instrument_live t) s;
select 'paper_order', count(*) from paper_order;
select 'paper_position', count(*) from paper_position;
select 'watchlist_item', count(*) from watchlist_item;
SQL
```

**P4. Flyway state.** Record the current version before starting: `docker compose exec -T db psql -U aura -d auratrade -At -c "select max(version::int) from flyway_schema_history where success"`. Expect 78 on a master that has not applied OM-27. Stop if it is above 78 without an explanation.

## Steps

**Step 1. Migrations V79 to V84.** Start the app once with the jobs and the live feed off. Both are set through the environment, so the compose file must pass them through. Confirm before the window with `docker compose config` (the `app` environment must show the overrides, or the compose file needs a reviewed change). PowerShell:

```powershell
$env:AURATRADE_JOBS_ENABLED = "false"
$env:AURATRADE_MARKETDATA_UPSTOX_STREAM_ENABLED = "false"
docker compose --profile app up -d app
docker compose logs app | Select-String "Successfully applied|Current version|Started "
```

Expect `Successfully applied 6 migrations` and `Current version of schema "public": 84`. Then `docker compose stop app`.

Stop if any migration fails: restore the P1 backup (Recovery).

**Step 2. Archive check and dry run.** Feature flag on for the window only: `AURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ENABLED=true`, with the paths `AURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ARCHIVE_ROOT` and `..._ISIN_FILE` set. Start the app with the jobs off as in Step 1.

```bash
curl -s -X POST -H "Content-Type: application/json" -d '{"dryRun": true}' http://localhost:8080/dev/marketdata/historical-identities/provision
```

(Owner sign-in first: `scripts/dev/aura-curl.sh signin <owner>`, then the same path through `aura-curl.sh POST`.)

Expect `archives: 1478`, `firstDate: 2014-01-01`, `lastDate: 2019-12-31`, `isins: 942`, `liveRows: 106`, `newHistorical: 836`, `alreadyHistorical: 0`. Stop on any other value, or on any refusal message.

**Step 3. Write the instruments.**

```bash
curl -s -X POST -H "Content-Type: application/json" -d '{"dryRun": false}' http://localhost:8080/dev/marketdata/historical-identities/provision
curl -s -X POST -H "Content-Type: application/json" -d '{"dryRun": false}' http://localhost:8080/dev/marketdata/historical-identities/provision
```

First run: `newHistorical: 836`, `historicalAfter: 836`. Second run: `newHistorical: 0`, `alreadyHistorical: 836`.

**Step 4. Import the archives** (writes candles; the confirm flag is required):

```bash
curl -s -X POST -H "Content-Type: application/json" -d '{"confirm": true}' http://localhost:8080/dev/marketdata/historical-identities/import > evidence/import.json
```

Expect `files: 1478`, `outcomes: {"IMPORTED": 1478}`, `inserted: 778936`, `alreadyPresent: 0`, `noEqObservations: 613340`. Any other outcome stops the run.

**Step 5. Reconciliation.** Every line must match. Git Bash:

```bash
docker compose exec -T db psql -U aura -d auratrade -At <<'SQL'
select 'eq_candles', count(*) from candle where source = 'NSE_BHAVCOPY_RAW' and bar_interval = 'DAY';
select 'selection', count(*) from nse_bhavcopy_import_selection;
select 'observations_rows', coalesce(sum(row_count), 0) from historical_identity_observation;
select 'extraction_markers', count(*) from historical_identity_extraction;
select 'absences', count(*) from nse_bhavcopy_absence;
select 'historical_instruments', count(*) from instrument where identity_scope = 'HISTORICAL_ONLY';
SQL
```

Expected: `eq_candles 778936`, `selection 778936`, `observations_rows 882074`, `extraction_markers 1392276` (942 × 1,478), `absences 613340`, `historical_instruments 836`.

The rehearsal (below) also reads every archive independently and compares the EQ OHLCV, the per-series counts and the per-date absences. Run the same comparison here before Step 6 if the rehearsal evidence is not available for this exact head.

**Step 6. Replay.** `POST /dev/marketdata/historical-identities/import` again with `{"confirm": true}`. Expect `outcomes: {"REPLAYED": 1478}` and `inserted: 0`.

**Step 7. Post-run digests and reader comparison.** Git Bash, saved to `evidence/post.txt`. Run the same SQL as P3, then diff:

```bash
diff evidence/pre.txt evidence/post.txt
```

Expected differences: `instrument` count +836 only. `live_master_digest`, `provider_keys_digest`, `other_candles_digest`, `instrument_live_digest`, `paper_order`, `paper_position`, `watchlist_item` must be identical. Any other difference stops the run and triggers Recovery.

Live readers: the screener, paper trading and discovery read `instrument_live`, which holds `LIVE_MASTER` only. Its digest must not change (above). No historical exposure exists: `select count(*) from paper_position p join instrument i on i.id = p.instrument_id where i.identity_scope = 'HISTORICAL_ONLY'` returns 0, and the same for `paper_order`, `watchlist_item` and `instrument_provider_key`.

**Step 8. Restart as normal.** Remove the overrides, then start the app and the backup:

```powershell
Remove-Item Env:AURATRADE_JOBS_ENABLED, Env:AURATRADE_MARKETDATA_UPSTOX_STREAM_ENABLED, Env:AURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ENABLED
docker compose --profile app up -d
```

Confirm the Operations Center shows no failed job, and the next EOD run completes for the latest session.

## Promotion: deferred, fails closed

This migration never promotes a `HISTORICAL_ONLY` row to `LIVE_MASTER`. Promotion needs the V79 transaction flag `auratrade.promote_instrument`, and nothing in this change sets it outside tests. There is no validated promotion path yet. Until one is reviewed, no row may be promoted, and the Step 7 digest check fails if one is.

## Recovery

- **Before Step 6 is accepted, or on any failed check:** stop the app. Restore the P1 backup over the live database, then start the app again with the previous image:

  ```bash
  docker compose stop app backup
  docker compose exec -T db dropdb -U aura auratrade
  docker compose exec -T db createdb -U aura auratrade
  docker compose exec -T db pg_restore -U aura -d auratrade --no-owner < backups/om27-pre-<UTC>.dump
  ```

  Then rerun P3 and diff it against `evidence/pre.txt`. It must be identical. Flyway history comes back with the dump, so the app applies V79 to V84 again on the next start.
- **Restore tested first:** the P1 restore check is the proof that the backup restores. A recovery that has not been rehearsed is not a recovery.
- **Migrations are forward-only.** Do not drop or edit a migration row to recover. The backup is the rollback.

## Rehearsal (scratch database only, never master)

The rehearsal (`HistoricalIdentityRehearsalIT`) is disabled unless `OM27_REHEARSAL=true`. Before any Spring context or write, a static guard refuses unless the datasource is `localhost` or `127.0.0.1`, names exactly `auratrade_om27_rehearsal`, holds the launcher's sentinel token, and has the pristine baseline (10,153 instruments, none historical, 10,153 provider keys, no import rows, 1,478 registered hashes, Flyway at 84). Jobs and the feed are off for that context.

Build the scratch baseline (PowerShell, scratch container `om27-scratch` on port 5444; the dev database is read, never written):

```powershell
# 1. Empty scratch database.
docker exec om27-scratch psql -U postgres -c "drop database if exists auratrade_om27_rehearsal" -c "create database auratrade_om27_rehearsal"

# 2. Schema: start the app once against it with jobs and the feed off (Step 1 above, with the
#    datasource pointed at localhost:5444/auratrade_om27_rehearsal). Flyway applies V1 to V84.
#    Stop the app afterwards.

# 3. Instrument master and provider keys, read from the dev database (read-only export).
docker exec auratrade-db-1 psql -U aura -d auratrade -c "COPY (select id, exchange, trading_symbol, series, segment, instrument_type, name, exchange_token, tick_size, lot_size, first_seen_on, last_seen_on, isin from instrument order by id) TO STDOUT WITH CSV HEADER" > evidence\instrument.csv
docker exec auratrade-db-1 psql -U aura -d auratrade -c "COPY (select provider, provider_key, instrument_id, first_seen_on, last_seen_on from instrument_provider_key) TO STDOUT WITH CSV HEADER" > evidence\ipk.csv
docker cp evidence\instrument.csv om27-scratch:/tmp/instrument.csv
docker cp evidence\ipk.csv om27-scratch:/tmp/ipk.csv
docker exec om27-scratch psql -U postgres -d auratrade_om27_rehearsal -c "\copy instrument (id, exchange, trading_symbol, series, segment, instrument_type, name, exchange_token, tick_size, lot_size, first_seen_on, last_seen_on, isin) from '/tmp/instrument.csv' with csv header" -c "\copy instrument_provider_key (provider, provider_key, instrument_id, first_seen_on, last_seen_on) from '/tmp/ipk.csv' with csv header" -c "select setval(pg_get_serial_sequence('instrument','id'), (select max(id) from instrument))"

# 4. Registrations from the manifest, not from any other table: one row per archive.
Get-Content src\main\resources\om27\nse-archive-manifest.tsv | ForEach-Object {
  $name, $sha = $_ -split "`t"
  $date = [datetime]::ParseExact($name.Substring(2, 9), 'ddMMMyyyy', [Globalization.CultureInfo]::InvariantCulture).ToString('yyyy-MM-dd')
  "$date,$sha"
} | Set-Content -Encoding ascii evidence\reg.csv
docker cp evidence\reg.csv om27-scratch:/tmp/reg.csv
docker exec om27-scratch psql -U postgres -d auratrade_om27_rehearsal -c "create temp table reg_in (trading_date date, file_sha256 text)" -c "\copy reg_in from '/tmp/reg.csv' with csv" -c "insert into nse_bhavcopy_expected_hash (trading_date, file_sha256, source_ref, registered_at) select trading_date, file_sha256, 'nse-archive-manifest', now() from reg_in"
```

Note: step 3 reads the dev database and writes nothing to it. Step 4 registers hashes from the pinned manifest, so the registry does not depend on any earlier table. The `docker exec` steps write to the scratch database only.

Sentinel and launcher (PowerShell):

```powershell
$token = [guid]::NewGuid().ToString()
docker exec om27-scratch psql -U postgres -d auratrade_om27_rehearsal -c "create table om27_rehearsal_sentinel (id int primary key, token text not null)" -c "insert into om27_rehearsal_sentinel values (1, '$token')"

$env:OM27_REHEARSAL = "true"
$env:OM27_EXPECTED_DATABASE = "auratrade_om27_rehearsal"
$env:OM27_SENTINEL = $token
$env:SPRING_DATASOURCE_URL = "jdbc:postgresql://localhost:5444/auratrade_om27_rehearsal"
$env:SPRING_DATASOURCE_USERNAME = "postgres"
$env:SPRING_DATASOURCE_PASSWORD = "scratch"
$env:OM27_ARCHIVE_ROOT = "C:\WorkSpace\auratrade\data\nse-historical\import-root"
$env:OM27_ISIN_FILE = "C:\WorkSpace\auratrade\data\nse-historical\quarantine-unresolved-isin-2026-12-15.txt"
$env:OM27_EVIDENCE_DIR = "C:\WorkSpace\auratrade\data\nse-historical\evidence-<exact head sha>"
.\mvnw.cmd -B verify -Dtest=NONE -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=HistoricalIdentityRehearsalIT -Dfailsafe.failIfNoSpecifiedTests=false
```

Run the sentinel step after the baseline loads, so the guard sees the sentinel and the pristine baseline together. The rehearsal checks every count above, the EQ OHLCV set (read from the zip files, not from the importer), the per-series counts, the per-date absences, the replay, and the digests of every row that existed before the window. Its evidence is `summary.txt` and `per-file.csv` in `OM27_EVIDENCE_DIR`. Evidence stays outside git: it holds exchange data.

A rehearsal run is evidence only for the commit it ran on. Record the head SHA in the evidence folder name.

## Evidence to keep

Backup SHA-256 and `pg_restore --list` output; P1 restore-check counts; `evidence/pre.txt` and `evidence/post.txt` with the diff; the Step 2 to 6 responses; the rehearsal `summary.txt` and `per-file.csv` for the exact head; the Operations Center status after Step 8. Keep them with the OM-27 execution report. Do not commit exchange data.
