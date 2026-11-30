# ADR 0051: Strategy validation decision lifecycle

- Status: proposed implementation on `feature/discovery-intelligence-v1`
- Date: 2026-11-30

## Context

The Strategy Intelligence Lab previously ended at a validation report. A passing report needs a
governed next step, while a failed report needs to remain research-only. Approval must be explicit,
auditable and separate from deployment. A paper deployment registration must not be confused with
broker connectivity or live order execution.

## Decision

Add a persistent, human-controlled lifecycle after strategy validation:

1. Run validation as an execution job and inspect its measured report and caveats.
2. Allow approval only when the referenced job is completed, is a strategy-validation job, its
   report passed, and its strategy reference belongs to the selected strategy.
3. Record the approved strategy reference, validation job ID, reviewer, rationale and timestamp.
   Approval is unique per strategy reference; the record cannot be silently overwritten.
4. Allow paper-trading registration only from APPROVED. Record the actor, rationale and timestamp.
5. Keep all decisions in PostgreSQL. Lifecycle changes are appended to a separate event table.

The dev-only API is:

- `GET /dev/strategies/{id}/lifecycle`
- `POST /dev/strategies/{id}/approve`
- `POST /dev/strategies/lifecycle/{lifecycleId}/paper-deploy`

The Strategy Intelligence Lab shows approval controls only after a completed passing validation
report. It requires a reviewer and rationale. An approved version can then be explicitly registered
for paper trading.

## Safety boundaries and current limitations

- No approval is possible for a failed, incomplete, missing or mismatched validation job.
- Approval and paper registration do not place orders, connect to Zerodha/Upstox, create a paper
  account, or start a paper-execution worker.
- `PAPER_TRADING` currently means that the approved version has been registered in the lifecycle
  ledger. The paper signal/monitoring adapter and account binding remain a separate implementation.
- The validation engine currently emits its registered strategy reference (for example
  `momentum-breakout@1.1.0`). The Strategy Creation draft builder and evolution hypotheses are not
  yet persisted as executable parameter variants. A future versioned-strategy API must persist
  immutable definitions and parameters, bind each validation run to that exact definition, and
  compare parent/child variants before broadening this workflow.
- The endpoints remain dev-profile/loopback-only. Production requires authenticated reviewer
  identity, authorization, tenant ownership, CSRF protections and retention policies.
