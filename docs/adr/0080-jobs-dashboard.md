# ADR 0080: Jobs dashboard read model

- Status: Accepted; page layout replaced by ADR 0094
- Date: 2026-12-03
- Related: ADR 0017 (scheduled jobs), 0018 and 0078 (backfill), 0050 (execution jobs with SSE),
  0070 (computed read models for the UI)
- Number: 0079 is taken by the account-management proposal (PR #132), so this is 0080.

## Context

The owner wants to see every job in one place: the scheduled jobs run by `JobRunner`, the
long-running execution jobs (strategy validation and other SSE jobs) and the history backfills.
Until now the V2 Data Health screen showed a backfill panel that worked out progress and pace in
the browser from two dev endpoints, and nothing showed schedules, locks, catch-up owed or the
outcome of a trigger that ran nothing (nothing due, lease held elsewhere, or a plan that threw,
for example for an uncovered calendar year). Those outcomes were only logged.

## Options

1. **The UI stitches existing endpoints** (`/dev/jobs/runs`, `/dev/marketdata/backfills`,
   execution job snapshots). No backend work, but status rules, rates and estimates live in
   TypeScript; lock state, schedules and catch-up owed are not exposed at all.
2. **One aggregated read model computed in Java** (chosen). One request per refresh, every rule
   unit-tested in Java, the UI only displays it.

Transport: **polling** (chosen) versus SSE. Only execution jobs publish events; `job_run` and the
backfill tables have none, and adding them would mean instrumenting every job. Jobs run for
minutes, so polling every 5 s while anything runs and every 30 s otherwise is enough and costs a
few indexed queries.

## Decision

1. `GET /api/v1/jobs/dashboard` (module `operations`, dev profile until auth) returns:
   - **scheduled jobs**, one per `ScheduledJob` bean: name, purpose, schedule (cron in words, IST,
     next fire time, or "schedules off" when `auratrade.jobs.enabled` is false), status, lock
     (holder, lease expiry, whether it is this process), catch-up owed (the job's own `plan()`
     result, which every job computes read-only), last run, the last ten runs, durations of the
     last twenty finished runs, and the median duration of the last ten that completed;
   - **execution jobs**: the 15 most recent `execution_job` rows with stage k of n, the current
     stage's progress and an estimate for the current stage only;
   - **backfills**: open requests in work order and the ten most recently finished, with item
     counts, the pace (items finished in the last 60 minutes) and the queue's estimated finish.
2. Status rules: RUNNING (a RUNNING row and a live lease), STALE (a RUNNING row whose lease has
   lapsed: it will be closed as abandoned on the next trigger), then the most recent of the last
   run and the last trigger seen by this process: SUCCEEDED, PARTIAL, FAILED, SKIPPED (nothing
   due), WAITING_ON_LOCK (lease held elsewhere); DISABLED when schedules are off and nothing runs;
   NEVER_RAN otherwise.
3. **Honest progress.** A percentage and an estimate appear only where progress is counted:
   backfill items, and an execution job's current stage. Stages are not weighted, so there is no
   overall percentage for execution jobs. Other scheduled jobs report no progress; the dashboard
   says "not measurable" and shows the typical duration as history, not as an estimate.
4. `JobRunner` keeps the last trigger outcome per job in memory (trigger, result, time, message),
   so skipped, lock-blocked and plan-failure triggers become visible. It is lost on restart; the
   response says so.
5. Each job declares its cron as one constant (for example `EodCandleJob.CRON`), used by its
   `@Scheduled` annotation and by the dashboard, so the two cannot drift. `ScheduledJob.purpose()`
   gives the plain-language purpose.
6. Controls (dev profile): run now (`POST /api/v1/jobs/{name}/run`, started on a virtual thread,
   202, 409 if it is already running in this process: the old `POST /dev/jobs/{name}/run` holds
   the request for the whole run), cancel an open backfill, cancel an execution job. All three
   only call existing, guarded service methods.
7. The browser-side backfill panel and its progress helpers are replaced by the read model.

## Not built

- Upstox rate-limit pauses (429 waits) are only in the log; counting them needs a hook in the
  provider. A later step.
- Freshness of each job's output beyond "covered through" (the end of the last completed window)
  and the catch-up owed: the Data Freshness card already shows candle freshness.

## Consequences

- One more read model to keep in step with new jobs: a job without `purpose()` or `CRON` shows
  "no description" or "no schedule" rather than failing.
- The in-memory trigger outcomes are per process; with two instances each shows its own.

## Addendum, 24 December 2026: history and re-runs for past dates

- `GET /api/v1/jobs/{name}/history?from&to[&outcome][&limit]` gives one job's recorded runs between
  two IST dates (both included, at most 366 days), totals and outcomes per day, and the audited
  actions on it. Totals count every run of the period, whatever outcome or limit is asked for.
- A trigger that finds nothing to do is normal. The job then keeps the status of its last run, with
  "Last check found nothing to do"; it is no longer shown as skipped and no longer needs a look.
- `POST /api/v1/jobs/{name}/rerun` with `{from, to}` repeats a job for past dates, and is audited as
  `JOB_RERUN_REQUESTED`. Allowed only where the work reads history: missing daily candles and
  one-minute candles (queued through the ordinary backfill, with its limits and hours) and the
  regime snapshot (only dates it has already reached, so its cursor cannot jump ahead).
- Refused for strategy runs, the discovery ranking, paper trading, shadow accounts and the automatic
  watchlist: repeated today for an old date they would know what happened next, and their records
  would look like decisions made at the time. Refused for jobs without a date.
