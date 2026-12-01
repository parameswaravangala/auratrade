# ADR 0059: Deterministic intraday signal candidates

- Status: Proposed implementation
- Date: 2026-12-01

## Context

AuraTrade now receives normalized live ticks and derives completed one-minute candles. The first
intraday detectors must be deterministic, cheap, replayable and independent of broker execution.
They must not interpret missing volume as zero or infer an opening range when the application
started after the opening window.

## Decision

Add `IntradaySignalEngine`, which consumes completed `MINUTE_1` candle events and publishes
immutable `IntradaySignal` candidate events. The first candidate types are:

- `OPENING_RANGE_BREAKOUT`: close above the first 15 contiguous one-minute candles' high, above
  the observed intraday VWAP proxy, and relative volume at least 1.8x the preceding 20 completed
  one-minute candles.
- `VWAP_RECLAIM`: previous close at/below the previously observed VWAP, current close above the
  updated observed VWAP, and relative volume at least 1.2x the preceding 20 candles.
- `FAILED_BREAKOUT`: after an opening-range breakout candidate, close returns below the opening
  range high and observed VWAP.

The opening range is considered valid only when all 15 candles from 09:15 through 09:29 IST are
present and contiguous. This intentionally suppresses ORB candidates after a late process start
until the next session; it does not manufacture a range from partial data.

The volume baseline uses up to 20 preceding completed candles. A signal requiring volume is
suppressed unless the current candle's `volumeComplete` flag is true. The engine emits at most one
candidate of each type per instrument per session.

## Important measurement caveat

The current feed exposes cumulative traded volume and last traded price, not a complete trade tape.
The upstream aggregator derives per-candle volume deltas from cumulative-volume snapshots. The
engine's `observedVwap` is therefore a live-feed-derived approximation, not an exchange-certified
VWAP. It may omit the first candle when the initial cumulative-volume baseline is unknown. It must
be labelled as observed/approximate in UI and must not be used as an execution guarantee.

Relative volume is a simple rolling baseline, not seasonality-adjusted. It should later be compared
with time-of-day historical volume distributions before being used in strategy ranking.

## Safety and boundaries

- Signals are research candidates, not recommendations, probabilities or expected returns.
- No broker API or order-placement code is called.
- Candidates do not automatically create paper trades; a separate opportunity qualification and
  human approval lifecycle must consume them.
- Sector/index relative strength, market-regime filters, alert routing and strategy-weighted scoring
  are subsequent increments.
- Historical replay and parameterized backtests are required before production strategy activation.

## Persistence and shutdown recovery

The live persistence queue remains bounded and asynchronous. On shutdown, the worker no longer gets
forcibly interrupted after its grace period, avoiding deliberate abandonment of its in-flight batch.
This is not a durable message queue: a process or host crash can still lose in-memory work. On feed
startup/reconnect, subscribed instruments are marked for current-session REST reconciliation. That
repair path is best-effort and limited to data available from the provider's intraday endpoint; it is
not a substitute for a durable WAL/outbox. A database-backed ingest journal or brokered durable
stream is still required before claiming crash-proof ingestion.
