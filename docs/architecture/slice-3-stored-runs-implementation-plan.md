# Slice 3 implementation plan: stored strategy runs and evaluations

- **Status:** Draft for owner review; this document does not authorize implementation.
- **Roadmap:** [Issue #157](https://github.com/parameswaravangala/auratrade/issues/157), Slice 3.
- **Accepted decisions:** [ADR 0086](../adr/0086-multi-strategy-intelligence.md) and [accepted design](multi-strategy-intelligence-design.md).
- **Baseline:** Slice 2 merged in PR #160. The repository has the pure strategy domain and StrategyEvaluator, the regime module, V35, and existing EOD/job infrastructure.

## Goal

Persist reproducible EOD strategy runs and every instrument-level evaluation outcome, while preserving current strategy behavior. Each run must show what it evaluated, which version and data it used, the outcome for every instrument, and whether it completed, was partial, or failed closed.

This slice is for research and operational traceability. It does not publish recommendations or create paper orders.

## Scope

1. Add the intelligence orchestration/persistence module, depending on existing strategy contracts, market-data readers and regime read services. Preserve module boundaries: strategy stays deterministic and independent of persistence and orchestration.
2. Add V36, an additive migration for:
   - immutable strategy version records tied to the existing descriptor/version contract;
   - append-only strategy run records with session, version, terminal status, input provenance, coverage/counts, failure details, idempotency key, supersession link, timestamps and app version;
   - append-only strategy evaluation records for every member of the run's frozen universe, including non-passing, incomplete, skipped and failed outcomes, with applicable existing diagnostics, conditions and plan.
3. Store reproducibility inputs: the sorted universe snapshot count and hash, candle source, data-as-of date, regime snapshot identifiers/read sequence, and a deterministic hash of canonical run inputs. Persist the exact descriptor/version and evaluation parameters used. Strategy configuration lifecycle and management stay in Slice 5.
4. Add an EOD runner using existing job execution and lease conventions. Run only after required EOD candles, adjustments and universe inputs are ready. Keep outcomes from unaffected strategies if another strategy fails; record the failure and represent affected strategy results and the overall job result accurately.
5. Make retries safe with a database uniqueness constraint over the logical run identity/idempotency key. Retry semantics are defined below. A deliberate rerun after corrected inputs creates a new immutable run linked through supersedes_run_id.
6. Add run/job observability and a concise runbook section. Measure representative execution time and row/storage volume; report observations without inventing acceptance thresholds.

## Status model and failure semantics

The accepted design defines strategy_run as one strategy version evaluated for one EOD session. Its persisted terminal statuses are exactly:

- **COMPLETED:** required inputs are valid and coverage meets the accepted design's configured threshold (90% by default).
- **PARTIAL:** the strategy produced a usable, auditable outcome set but coverage is below threshold or one or more instrument evaluations failed. Retain every known outcome and report missing instruments/data sources.
- **FAILED_CLOSED:** a global prerequisite or safety gate prevents trustworthy evaluation (for example, required market data or a required regime snapshot is unavailable or invalid). Record the failure reason; do not represent the result as completed.

Do not add persisted RUNNING, FAILED or SUPERSEDED strategy_run statuses without a separate design decision. The existing job_run infrastructure records orchestration execution states (RUNNING, SUCCEEDED, PARTIAL, FAILED); its lease and abandoned-run behavior track active work and process crashes. This keeps strategy_run and its evaluations append-only.

A multi-strategy EOD job may contain successful runs and a failed strategy run. Preserve successful strategy outcomes and finish the existing job_run as PARTIAL, with per-strategy counts and failure detail. A process-level failure before any trustworthy outcome is committed is recorded by job_run; it does not erase or rewrite completed strategy_run records.

## Retry and idempotency semantics

- The logical key is deterministic from strategy version, EOD session, canonical input hash and run identity. The canonical inputs include the exact universe membership, candle source/data-as-of, regime snapshot IDs/read sequence and evaluation parameters. Strategy logic changes require a new strategy version; application build/version is recorded for provenance.
- If an exact-key terminal strategy_run exists, return that same run and run ID without writing duplicate evaluations. This applies to COMPLETED, PARTIAL and FAILED_CLOSED outcomes; terminal run records are immutable.
- If the same key is actively being processed, the existing job lease prevents concurrent execution. The duplicate trigger reports/records a locked or already-running job outcome and does not start another evaluation.
- Do not resume a partially persisted strategy_run. Persist each strategy_run header and its complete evaluation set atomically. A crash before commit leaves no strategy_run/evaluation rows for that attempt; after the lease expires, retry that strategy from the beginning with the same key. It receives a run ID only when the transaction commits.
- If the database committed but the caller lost its acknowledgement, retry finds and returns the committed run ID by its unique key. If a multi-strategy job crashed after some per-strategy transactions committed, those exact-key runs are reused and only missing strategy runs are executed.
- Corrected market data, universe membership, regime snapshot or parameters changes the canonical hash and creates a new run ID linked to the prior run via supersedes_run_id. Do not mutate the prior run or set a SUPERSEDED status. A code/logic change must bump strategy version.
- A transient failure before strategy_run commit is handled as a job retry, not frozen as a strategy result. A deterministic fail-closed result tied to exact inputs is terminal for that key; after its prerequisite is corrected, the changed inputs create a superseding run.

## Frozen universe and evaluation rows

Persist the exact universe membership through the strategy_evaluation instrument rows: one row per instrument in the frozen universe, including skipped or not-evaluated outcomes with an explicit reason. Store the symbol as observed for the run. The universe count and hash are computed over sorted stable instrument IDs and can be reconstructed and checked against those rows. This makes a duplicate membership table unnecessary while preserving historical answers to “why was instrument X included or omitted?”

If the universe snapshot was available but empty, distinguish that from a missing/unavailable universe input. If the universe itself could not be obtained, do not invent membership; persist a FAILED_CLOSED run with an explicit missing-universe reason and no fabricated evaluation rows.

## Run and data rules

- Use the existing evaluator and its status/diagnostic semantics. Do not duplicate signal calculations in the persistence layer.
- Apply the strategy version's regime policy using exact stored Slice 2 inputs. Missing, stale or incomplete required regime data fails closed for the affected evaluation. Under D5, any missing expected session remains UNKNOWN and missing dates are reported; do not tolerate gaps, forward-fill, infer bars or silently fall back to another provider.
- Missing global prerequisites—such as incomplete EOD candles, unavailable universe data or a failed required job—must not be represented as a completed run. Record reason and counts so prerequisite failures can be distinguished from instrument-level outcomes.
- Persist each strategy run and its evaluations atomically. If sizing shows that a full evaluation set cannot fit one transaction, first propose a staged design and prove retry safety; do not silently introduce chunk commits or partial run rows.
- Do not add 2027 calendar rows or a COVERS,2027 marker here. P-2 stays open until the official calendar is verified.

## Proposed code areas

Confirm exact names against the merged checkout before coding. Expected areas:
- src/main/java/com/auratrade/intelligence/: run orchestration, immutable run/evaluation models, repositories and EOD job integration.
- src/main/resources/db/migration/V36__strategy_runs.sql: additive schema, constraints, indexes and append-only triggers following established V30/V35 patterns.
- src/test/java/com/auratrade/intelligence/: unit and PostgreSQL integration coverage.
- Architecture/module-boundary tests, existing job/operations visibility where current conventions allow, and a runbook update.

Do not add REST or UI routes in this slice unless the accepted Slice 3 scope explicitly requires them during implementation review. User-facing run history belongs in a later, separately approved scope.

## Test and review plan

- **Migration/integration:** a fresh database applies V36; constraints reject duplicate logical runs and invalid references; UPDATE, DELETE and TRUNCATE are rejected for append-only run/evaluation records.
- **Idempotency/retry:** duplicate scheduler delivery, concurrent triggers, process crash before commit, lost acknowledgement after commit, partial multi-strategy job retry, and corrected-input supersession. Assert run IDs, statuses and row counts.
- **Completeness:** every instrument in an available frozen universe gets exactly one outcome; diagnostics remain available for passing and non-passing cases; stored count/hash reconstruct exactly. Empty universe and missing universe input remain distinguishable.
- **Failure paths:** missing EOD prerequisites; missing, uncovered or stale regime input; instrument evaluation error; one strategy failure while peers succeed; and failure after some strategies committed. Assert per-strategy outcomes and an overall PARTIAL job result where appropriate.
- **Parity/boundaries:** existing strategy golden outputs remain unchanged; ArchUnit verifies pure strategy code does not depend on persistence, jobs, Spring or intelligence orchestration.
- **Full verification:** format check and ./mvnw verify, including Docker-backed PostgreSQL/Testcontainers tests. Run against merged main and the feature branch; report environment limits and require green CI before calling the PR ready.
- **Operational evidence:** record representative elapsed time, instrument/evaluation counts and database row/storage growth; document inspection and safe retry of failed/partial work.

## Storage and long-term operations

V36 persists one evaluation per instrument per strategy run, so row volume grows with each session and strategy. Measure realistic growth and keep indexes aligned with actual lookups (run/session, run ID, instrument ID and status as justified by query plans). Avoid a key or index design that would prevent later time-based partitioning; validate PostgreSQL's partitioned uniqueness constraints against proposed keys. Partitioning, archival and retention/deletion are deferred pending measurements and a separate owner-approved policy; this slice does not prune append-only history.

## Compatibility, rollback and risks

- V36 is additive; do not change Radar, existing V1/V2 behavior, paper trading, recommendations or strategy scoring.
- Keep application startup compatible with the additive schema. Do not fabricate historical runs.
- Append-only history is durable. Correct production issues through a forward fix and a new run, never by truncating or rewriting results.
- Review transaction size and memory use for the largest supported universe. If a single atomic evaluation transaction is too large, bring a reviewed staged-persistence design before implementation.
- Verify job ordering and shared lease behavior against the actual EOD chain; timing alone does not guarantee prerequisites.

## Delivery and exit gate

Deliver one implementation PR for Slice 3 only, on a dedicated feature branch, with one squashed commit before opening the PR. Include migration/rollback notes, tests, measurements and needed runbook/ADR changes. Exclude Slice 4 recommendations, Slice 5 configuration management, Slice 6 UI and all later work.

The owner reviews and explicitly approves this plan before implementation. After approval, run the full feasible test suite, address independent review findings, and require green CI before asking for merge.
