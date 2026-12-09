# Q-006 — EOD history repair integrity

This increment closes three false-readiness cases in the existing EOD and backfill pipeline:

- A share without the requested last-session candle is reported as failed even when the
  universe meets the minimum coverage threshold. A PARTIAL run is not evidence of a complete
  universe. Current coverage thresholds and benchmark hard failures are retained.
- A single verified trading-day historical correction with an empty or wrong-day response
  remains pending until retry budget is exhausted, then records DONE_WITH_FAILURES. Holidays
  and generic multi-day requests retain existing semantics.
- A provisional quote update cannot overwrite a DAY candle already confirmed by a historical
  response; validated historical corrections can still update it in place.

Regression tests use a disposable PostgreSQL database and scripted provider. No exchange data
or production data is changed.

Remaining Q-006 acceptance: a bounded independent persisted repair scheduler for recent missing
or unconfirmed DAY sessions (including previous skipped correction due to an open backfill),
target-level multi-day completeness evidence, restart recovery, required benchmark coverage,
source readiness reporting and owner-environment provider validation. Do not change the global
PARTIAL checkpoint contract merely to retry EOD; isolate repair from current-session readiness.
