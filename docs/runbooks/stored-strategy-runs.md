# Runbook: stored EOD strategy runs

Slice 3 records immutable, reproducible EOD evaluations. It does not create recommendations or
paper orders. The job uses the configured candle provider (`auratrade.marketdata.candles.provider`;
Upstox is the current provider), the active split/bonus-adjusted daily history, and each strategy's
registered default version and parameters.

## Job ordering and retries

Enable schedules with `auratrade.jobs.enabled=true`. `eod-strategy-runs` checks every five minutes
from 20:00 through 23:55 IST every day and after startup market-data catch-up. This includes
officially declared weekend special sessions. It waits until:

- the latest EOD candle window is terminal (`SUCCEEDED` or `PARTIAL`);
- the latest instrument-master run succeeded and its window is at least the EOD session; and
- the latest price-adjustment run succeeded and its window is at least the EOD session.

The shared `JobRunner` owns the lease and closes abandoned job records. Each strategy transaction
locks and validates that lease row until its complete run and evaluation batch commits. A failed
strategy transaction rolls back only that strategy. Previously committed peer strategies are
retained. The job records a `PARTIAL` result, and a later evening trigger retries only while a
currently registered strategy has no latest COMPLETED run for that session. Exact-key terminal runs
are reused. Once the morning instrument-master refresh has replaced the session's list of shares, no
trigger retries that session by itself: it could only fail closed with
`UNIVERSE_SNAPSHOT_AFTER_SESSION`, and that newer run would hide the stored result. A session never
tried in its own evening is still recorded once as `FAILED_CLOSED`. A manual re-run is useful only
before that refresh; input corrections create a new run that links to its prior run.

## Completeness and safety

Every available frozen-universe member receives one evaluation row. A per-instrument data gap in
the exact methodology lookback creates `NOT_EVALUATED`, with a required UNKNOWN condition listing
the missing expected NSE sessions. Missing expected benchmark sessions fail the strategy closed.
The 90% run-coverage gate is judged over the members listed on NSE long enough for the check (ADR 0093):
a member is left out of the count only when every session it lacks is before the listing date NSE gives.
It still gets its `NOT_EVALUATED` row. Gaps are not filled, inferred, tolerated,
or served from a different provider. Scores and diagnostics come from the shared
`StrategyEvaluator` contract.

`FAILED_CLOSED` means a global prerequisite blocks trustworthy evaluation (for example, the
universe is unavailable, the session calendar is uncovered, or a required benchmark/regime input is
invalid). An available empty universe is retained as an empty snapshot and becomes `PARTIAL`
because its coverage is zero; a NIFTY500 snapshot with no active instrument mappings is
`FAILED_CLOSED`. A NIFTY500 constituent snapshot must match the EOD session; stale, future, or
unavailable membership is `FAILED_CLOSED` without copying its members into the run. Do not add
`COVERS,2027` or calendar dates until the official NSE
calendar is verified; P-2 remains open.

All three V36 tables are append-only. Never update, delete, truncate, or manually repair strategy
history. Correct the source input or code, then create a new run through the normal job path.

## Inspecting job and result coverage

```sql
select id, status, window_from, window_to, items_ok, items_failed, detail, started_at, finished_at
from job_run
where job_name = 'eod-strategy-runs'
order by id desc
limit 20;
```

```sql
select id, strategy_id, strategy_version, session_date, status, provider,
       universe_count, evaluation_count, covered_count, coverage_pct,
       failure_code, failure_detail, input_hash, supersedes_run_id,
       started_at, completed_at
from strategy_run
where session_date = :session
order by strategy_id, id;
```

```sql
select evaluation_status, count(*)
from strategy_evaluation
where run_id = :run_id
group by evaluation_status
order by evaluation_status;
```

To inspect D5 gaps:

```sql
select instrument_id, symbol, explanation, condition_results
from strategy_evaluation
where run_id = :run_id and evaluation_status = 'NOT_EVALUATED'
order by symbol;
```

## Measuring runtime and storage

For a representative, production-like universe, record job elapsed time, per-strategy evaluation
and coverage counts, `strategy_evaluation` rows written, and PostgreSQL table/index sizes. Do this
before increasing the supported universe or lowering the atomic transaction boundary. No
production-sized measurement is asserted from an empty or synthetic local database. Retention,
partitioning, and archival need separate measurements and owner approval.

```sql
select pg_size_pretty(pg_total_relation_size('strategy_run')) as run_storage,
       pg_size_pretty(pg_total_relation_size('strategy_evaluation')) as evaluation_storage;
```

## AT-20 evidence capture (read-only)

From the repository root in PowerShell, with the existing local database running, choose an
explicit representative session range (up to 32 calendar days). This example is a sample range,
not a claim that data is present for those dates. Do not start jobs merely to populate the report.

```powershell
git rev-parse HEAD
git status --short
Get-Content scripts/research/strategy-run-evidence.sql -Raw | docker compose exec -T db psql -X -U aura -d auratrade -v from=2026-12-01 -v through=2026-12-07 | Tee-Object -FilePath strategy-run-evidence.txt
```

Keep the output local until reviewed for source-data licensing and sensitive metadata. Record the
actual running application build identity separately from the checkout SHA, environment, effective
provider and universe settings (no secrets), and whether the database is representative. A zero-row
report is NOT TESTED, not a successful measurement. The SQL uses a bounded read-only snapshot;
no jobs or orders are triggered. Recorded coverage uses the mapped run universe, not an independent
expected-constituent count. Stored hashes and MD5 identifiers are diagnostic identity evidence,
not proof of reconstructible source data or executable version provenance. The missing-window
query checks observed EOD window ends only; it cannot prove exchange-calendar coverage or that every
registered strategy was evaluated. Compare before/after storage and job attempts from controlled
representative runs to establish growth and recovery; do not infer those from a single snapshot.
Report discrepancies and attach reviewed evidence to AT-20. Keep the 90% threshold unchanged.
