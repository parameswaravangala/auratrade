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
