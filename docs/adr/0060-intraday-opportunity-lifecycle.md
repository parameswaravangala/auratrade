# ADR 0060: Durable intraday opportunity lifecycle

- Status: Proposed implementation
- Date: 2026-12-01

## Context

ADR 0059 (intraday signal candidates) introduced deterministic one-minute signal candidates. Those events were in-memory only:
they were not queryable after emission and had no review lifecycle. Paper trading has a separate
human-approval workflow and must not be triggered by an intraday signal.

## Decision

1. Persist each emitted signal with its original candle timestamp, instrument, type, prices,
   observed VWAP, relative volume, score and rationale.
2. Deduplicate on instrument, signal type and candle timestamp.
3. Start in DISCOVERED. Allowed transitions:
   DISCOVERED -> QUALIFIED | INVALIDATED | EXPIRED;
   QUALIFIED -> CONFIRMED | INVALIDATED | EXPIRED;
   CONFIRMED -> INVALIDATED | EXPIRED.
4. Require an actor for each transition. Compare-and-set the expected state and write an audit row
   in the same transaction. Terminal states cannot be reopened.
5. Expose listing and transition endpoints only under the existing dev profile.
6. Persist events through a bounded asynchronous executor; saturation applies caller-runs
   backpressure rather than silently dropping events.

## Boundaries

- The record is durable after the asynchronous listener commits. The Spring in-memory event handoff
  is not a transactional outbox; a process crash before persistence can still lose a candidate.
  A durable broker/WAL handoff remains necessary for crash-proof delivery.
- This increment provides the lifecycle and audit trail; it does not automatically qualify signals.
- No paper orders or broker orders are created. A future paper-trade integration must consume only
  explicitly human-approved opportunities and pass existing account risk controls.
- Sector, institutional, fundamental, news and market-regime context are not yet attached.
- Observed VWAP remains feed-derived and approximate; relative volume is not time-of-day adjusted.
- Transition audit reads are exposed separately from the current opportunity state.
