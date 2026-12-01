# ADR 0053: Durable point-in-time paper signal evidence

- Status: Accepted
- Date: 2026-11-30

## Context

Historical backtests capture OHLCV features at signal time, but paper-trading proposals need durable evidence that survives approval, fill, position holding and closure. Reconstructing features later from current market data risks look-ahead bias and loses the exact evidence available when the decision was made.

## Decision

1. When the paper screener proposes a BUY, capture the existing versioned `SignalFeatures` snapshot using only candles available through the signal session close.
2. Persist one immutable JSONB snapshot per BUY proposal in `paper_signal_snapshot`, keyed by the originating `paper_order_id`. Store account, instrument, signal date, intended fill date, capture timestamp and schema version alongside the payload.
3. Keep the snapshot when the proposal is rejected, expires, or is unfilled. Such records are decision evidence, not executed trades.
4. When a filled paper position closes, link its entry snapshot to the resulting `paper_trade` using `paper_trade_id` and `linked_at`. Do not rewrite the feature payload.
5. Expose account snapshots through the dev-profile paper API at `GET /api/v1/paper/accounts/{id}/signal-snapshots`.
6. Missing benchmark history remains explicitly unavailable through null feature values and an UNKNOWN market regime. Never backfill with later observations.

## Consequences

- Entry evidence can be joined with realized paper-trade outcomes for later failure attribution.
- Existing paper orders, positions and trades remain compatible; the migration is additive.
- This first integration captures the current OHLCV/benchmark feature set only. Sector, institutional, fundamental and news context require separately sourced, point-in-time providers and later schema versions.
- The snapshot is immutable after proposal creation; the linkage columns are lifecycle metadata only.
- Paper snapshots are research evidence only; they do not authorize broker connectivity or live order placement.
- The API is available only in the existing dev profile, consistent with the current paper approval API security boundary.
