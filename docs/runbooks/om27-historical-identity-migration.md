# OM-27: master migration and historical identity import

**Status: DRAFT.** Not run on master. Nothing here may run against master until the rehearsal evidence is accepted independently (Jira OM-27, execution order 10955). Each step below names the command, the expected result, and what stops the run.

Design: `docs/research/2026-12-15-om27-historical-identity-design.md` (Option A).

## Pinned inputs

| Input | Pinned value |
|---|---|
| Quarantine ISIN list (`quarantine-unresolved-isin-2026-12-15.txt`) | SHA-256 `30640a0ec318e586520c778bbd6078074c29acb4657576b7cbdf2f838b73e863` |
| Quarantine profile (`quarantine-profile-2026-12-15.json`) | SHA-256 `a3d974fa8436f22f4ddf4f5ba761962a3db87d7d54f471c94b23acd23c719950` |
| ISINs | 942, all reason `NO_NSE_EQ_INSTRUMENT_ROW` |
| Live rows reused (series BE/BZ) | 106 |
| New `HISTORICAL_ONLY` rows | 836 |
| NSE archives | 1,478 files, 2014-01-01 to 2019-12-31 |
| Expected import | 882,074 raw rows; 778,936 EQ pairs; 103,138 non-EQ rows |

The loader refuses to run if any of these differ. `HistoricalIdentityLoader.PINNED` holds the counts.

## Preconditions

1. **Backup.** `pg_dump --format=custom --file <dir>/auratrade-pre-om27-<UTC timestamp>.dump` from the master database. Record its SHA-256 and restore it into a scratch database and run `pg_restore --list` before any write. Do not continue without a restorable backup.
2. **Writers quiesced.** Stop the application that owns the scheduled jobs. The compose service name and how to disable jobs for the migration start are not verified yet: confirm them against `docs/runbooks/always-on.md` before the window. Confirm no `job_lock` lease is held and no `paper_order` is in flight. The nightly backup must not run during the window.
3. **Flyway state recorded.** `flyway info` (or the application's Flyway log) before the start. Expect the master version below V79 and apply V79 to V84 in order. Migrations are forward-only: a failed step is recovered by restoring the backup, not by a down-migration.
4. **Archive folder and ISIN file** are present, read-only, and match the pinned hashes (see Step 2).
5. **Feature flag off.** `auratrade.marketdata.historical-identity.enabled` stays `false` except during Steps 3 to 5.

## Step 1: apply migrations V79 to V84

Start the application once with the migrations and with its jobs disabled (setting to confirm, see Precondition 2). Expect Flyway to report `Successfully applied 6 migrations` and the current version to be 84.

Stop if any migration fails. Restore the backup from Precondition 1.

## Step 2: verify the archives

With the feature flag on, `POST /dev/marketdata/historical-identities/provision` takes a body `{"dryRun": true}`. The archive check runs first:

- exactly 1,478 files named `cmDDMMMYYYYbhav.csv.zip`, all dates in the window, no duplicate date;
- each file's SHA-256 equals its row in `nse_bhavcopy_expected_hash` (the registration table is immutable).

Stop if the count, a date, or a hash differs. Do not register hashes to make a check pass; investigate the file.

## Step 3: dry run

Same endpoint, `{"dryRun": true}`. Expect a report with `isins 942`, `liveRows 106`, `newHistorical 836`, `alreadyHistorical 0` (before the write).

Stop if `liveRows` or `newHistorical` differs. A count drift means the master data changed since the list was made.

## Step 4: write

`POST /dev/marketdata/historical-identities/provision` with `{"dryRun": false}`. Expect `historicalAfter 836` and `newHistorical 836`.

Run it a second time. Expect `newHistorical 0` (idempotent).

## Step 5: import the archives

Use the NSE bhavcopy campaign (`/dev/marketdata/nse-bhavcopy/campaign/*`) over the 1,478 archives. The importer accepts EQ, BE, SM, ST, BZ and HISTORICAL_ONLY series, one row per ISIN, and writes candles with source `NSE_BHAVCOPY_RAW` (DAY bars at IST midnight).

Record for each file: outcome (INSERTED or PRESENT), inserted rows, rows already present, and non-EQ observations.

Reconciliation after the import (all must hold before Step 6):

- total data rows: 882,074;
- EQ pairs: 778,936;
- non-EQ rows: 103,138;
- no ISIN outside the 942 list gains a `HISTORICAL_ONLY` row;
- no `HISTORICAL_ONLY` instrument has a provider key, a watchlist row, a paper position, or a BUY order (the database refuses these, so a count above zero means a bypass).

Run the importer again over the same files. It must insert zero candle rows.

Stop on any mismatch. Record the digests and the first mismatching file, and do not continue.

## Step 6: validation

- `select identity_scope, count(*) from instrument group by 1` changes only by the 836 new rows.
- `select count(*) from instrument_live` is unchanged from before Step 4 (historical rows are never live).
- Live readers (`instrument_live`, the screener, paper, discovery) return the same results as before the window for a sample of live shares. Record the sample and the comparison.

## Step 7: restart and checks

Turn the feature flag off. Start the application with its normal profile and jobs. Confirm the dashboard shows no failed jobs and the EOD run for the latest session completes.

## Rollback

- Before Step 6 is accepted: restore the Precondition 1 backup into the master database (drop and restore, not a partial delete). Then stop.
- Flyway history is not rolled back. A restored database has the pre-window version, so re-apply migrations after the fix.

## Evidence to keep

Migration log, archive check result, both provision reports, import counts per file, reconciliation query output, the second-run result, the live-reader comparison, the backup SHA-256 and `pg_restore --list` output. Keep them with the OM-27 execution report. Do not commit exchange data.
