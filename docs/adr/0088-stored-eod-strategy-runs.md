# ADR 0088: Stored EOD strategy runs

- **Status:** Accepted
- **Date:** 2026-12-05
- **Decision owners:** AuraTrade owner
- **Scope:** Slice 3 implementation; does not include Slice 4 recommendations, Slice 5 strategy configuration, or Slice 6 UI.

## Context

AuraTrade needs a durable, reproducible record of what each registered daily strategy evaluated for each EOD session. Recomputing signals in a persistence layer would risk diverging from the established strategy contracts, while rewriting old results would weaken auditability.

## Decision

- Reuse `StrategyEvaluator` and the registered descriptor/default parameter contract. Strategy calculation stays independent of Spring, persistence, and job orchestration.
- Persist immutable strategy versions, one immutable run per strategy version/session/input identity, and one outcome per instrument in the captured universe. V36 protects all three tables against update, delete, and truncate.
- Evaluate each strategy in its own repeatable-read transaction. Store its run header and complete evaluation batch atomically. A failure rolls back only that strategy; peer runs remain committed and the job reports `PARTIAL`.
- Compute an input hash from the sorted universe membership, exact daily OHLCV inputs, provider, adjustment mode, benchmark inputs, strategy descriptor and parameters, session, and regime read sequence/snapshot IDs. Exact-key retries reuse the committed run; corrected inputs create a superseding run.
- Reuse the existing job runner, lease owner, heartbeat, and abandoned-run handling. After market-data reads and signal calculation, each strategy transaction locks and checks the active lease row immediately before persistence; the row lock fences another owner until the atomic commit ends without blocking the heartbeat during evaluation.
- Require every expected NSE session in each strategy's lookback window. Missing dates produce `NOT_EVALUATED` with an explicit UNKNOWN completeness condition and date list. Missing expected benchmark sessions fail the strategy closed. No stale, forward-filled, inferred, or provider-mixed bars are accepted.
- Do not fabricate or backfill the 2027 NSE calendar. An uncovered year blocks evaluation; P-2 remains open until official calendar evidence is verified.
- Keep the job behind `auratrade.jobs.enabled`. It waits for successful instrument-master and price-adjustment runs plus a completed EOD candle run, retries missing strategy transactions during its evening schedule, and reports all per-strategy results in the existing job history and alert channel.

## Consequences

- Run and evaluation history grows by one row per evaluated instrument per strategy/session. This slice keeps append-only history and adds no retention or partitioning policy.
- An atomic transaction and in-memory evaluation batch bound the implementation to the current supported universe size. Capture elapsed time, coverage, and row count from representative production-like data before raising that size; do not split commits without a separately reviewed design.
- Existing strategy outputs, recommendations, paper trading, and UI remain unchanged.

## Verification

The Slice 3 runbook documents readiness checks, retry behavior, D5 gaps, and the measurement query.

On 2026-12-05, the focused daily-window and existing strategy descriptor/evaluator suite passed
(30 tests, with main and test sources compiled); `ArchitectureTest` passed (4 tests); and
`spotless:check` passed. The full `mvn verify` path could not complete because Testcontainers could
not access the local Docker Engine named pipe. PostgreSQL migration, idempotency, append-only, and
lease-fence integration tests therefore remain unverified locally. Production-like execution time
and storage growth were not measured because no representative database was available; the runbook
defines the evidence to collect before increasing the supported universe.
