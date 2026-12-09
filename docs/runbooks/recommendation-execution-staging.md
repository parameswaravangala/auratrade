# Recommendation-driven autonomous execution — P0 staging

Existing accounts default to SWING / LEGACY_SCREEN; no account is silently migrated.
The existing master/account switches retain authority over legacy automatic approvals.
The owner-only execution policy supports SWING or INTRADAY with RECOMMENDATION_PREVIEW.
Opting in disables legacy strategy BUY proposals and automatic BUY approvals, not exit management.
A change requires an active flat account, no outstanding orders and autonomy off.
Manual paper actions still have existing swing semantics; preview is not an intraday broker.

- GET/POST /api/v1/owner/accounts/{id}/execution-policy (expectedRevision on POST).
- POST /api/v1/owner/accounts/{id}/execution-policy/preview records an audited bounded rehearsal
  from latest recommendation revisions. No recommendation order is inserted or approved.
- Preview inspects up to 100 recommendations from the last seven calendar days of the selected
  style; blocks terminal, expired, future, incomplete, non-top-five, warned, held/pending
  and duplicate candidates. Rank is deterministic, not a calibrated cross-strategy score.
- Preview is not authorization to trade. Current regime, strategy allowlist, market-session
  freshness, trigger evidence, risk/cash reservation and protective exits are required before
  enabling a recommendation-to-order path. No live broker execution.
- Follow-up: durable order lineage, atomic idempotent approval and fill gates, position protection,
  intraday square-off, kill-switch race tests, UI and end-to-end paper acceptance.

## Consolidated priority backlog: autonomous execution and market readiness

Historical planning snapshot; live ordering and progress are maintained in [the execution queue](../execution-queue.md).

All priorities below are implementation priorities, not permission to activate live trading.
Committed changes require CI and runtime acceptance; historical coverage requires independent NSE
evidence. Do not restart calendar-blocked jobs with guessed holiday dates.

| Priority | Work item | Status / acceptance gate |
| --- | --- | --- |
| P0 | Extend verified NSE historical calendar coverage to 2014 | Candidate 2014–2017 data and reconciliation scripts committed in 9293adb; production coverage remains 2018–2026. Reconcile each missing year with official capital-market circulars, amendments, special sessions and actual session records; only then add COVERS and regression tests. |
| P0 | Correct regime engine historical lookback handling | Boundary-aware lookback committed in f1e9842; verify sufficient and insufficient warm-up, missing calendar versus missing candles, and deterministic UNKNOWN behavior in integration tests. |
| P0 | Account execution policy and audited eligibility preview | Committed in c5cfbbc; verify policy persistence, legacy compatibility, account authorization and preview-only guarantees. |
| P0 | Recommendation-to-paper-order integration | Pending; pin immutable recommendation revision and strategy version, check current eligibility and trigger, reserve cash and risk atomically, enforce idempotency, and never submit live orders. |
| P0 | Portfolio risk, capital allocation and emergency stop | Pending; exposure caps, duplicate/conflicting positions, order reservation, drawdown gates and kill-switch race tests. |
| P0 | Protective exits and intraday square-off | Pending; stop-loss, target, session deadline, stale data, gap handling, restart recovery; required before autonomous paper entry activation. |
| P0 | End-to-end autonomous paper acceptance | Pending; exercise selected and rejected decisions, fills, cancellations, invalidation, protective exits, audit and recovery for both styles. |
| P1 | Automatically monitor and maintain future calendar coverage | Daily coverage checks and Operations Center health panel committed in 9293adb and 0395643; official publication monitoring and verified ingestion/review workflow remain distinct. Do not activate 2027 until official equity calendar is verified. |
| P1 | Decouple historical regime catch-up from current market readiness | Separate regime-current and regime-snapshot jobs committed in 494f423; validate independent cursors, latest-session priority, shared writer lease, failure isolation and restart recovery. |
| P1 | Multi-strategy decision quality and account UI | Pending; explicit strategy allowlist, comparable evidence and conflict handling, transparent decision reasons, account settings and operator controls. |
| P1 | News-driven position management and daily feedback | Pending; evidence-based warnings, decision attribution, realised outcomes and reviewable policy improvements. |
| P2 | Controlled strategy optimization and live broker readiness | Deferred; paper validation and explicit authorization required before any separate live execution project. |

Historical recovery must not block current trading readiness where current-session evidence is
complete. Conversely, missing calendar coverage for a required session must always fail closed.
Future-calendar monitoring must surface publication evidence and coverage expiry without
automatically activating unverified dates. See [calendar runbook](trading-calendar.md).
