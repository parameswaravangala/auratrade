# ADR 0057: Low-latency intraday market-data engine

- Status: accepted
- Date: 2026-12-01
- Scope: personal-use AuraTrade, NSE cash equities, NIFTY 500 initial universe; market data and paper research only

## Context

AuraTrade has provider-neutral historical candle ingestion and an independent EOD candle job. Upstox V3 WebSocket groundwork and the official protobuf schema exist, but live ticks are not yet connected to aggregation or discovery. Intraday opportunity detection must not wait for database polling or EOD jobs.

## Decisions

1. Keep one provider WebSocket connection and normalize feed messages into immutable LiveMarketTick observations. Strategies never subscribe directly to Upstox.
2. Use single-writer state per instrument. The hot path performs timestamp validation, OHLC updates, cumulative-volume delta calculation and in-memory aggregation only. No database, HTTP, LLM or blocking queue operation is allowed there.
3. Publish provisional 1m updates on accepted ticks. Finalize 1m candles when the next minute begins or the session closes. Derive 3m/5m/15m/30m bars from completed 1m bars, aligned to the NSE 09:15 IST session open.
4. Never synthesize missing minutes. Reject out-of-order events and expose counters; recover gaps from historical intraday REST data with explicit provenance.
5. Upstox vtt is cumulative session volume. The first observed value is a baseline, not the current minute's volume. Do not attribute the whole-session quantity to the first observed minute.
6. Persist completed bars asynchronously in bounded batches. Provisional updates remain in memory unless a detector creates an evidence snapshot. Backpressure must be bounded and observable.
7. Keep daily candles independent. The existing EodCandleJob and historical daily provider remain active. Reconcile the daily API candle with the intraday session after close; never replace an authoritative daily candle with a partial WebSocket bar.
8. Detect intrabar candidates from provisional 1m state; confirm with completed 1m/3m/5m bars. Signals carry event time, receive time, candle completeness, freshness and detector version.
9. Deterministic replay is a release gate: the same ordered normalized tick sequence must reproduce identical candle updates and detector decisions.

## Initial implementation slice

This change adds normalized tick/update contracts, a thread-safe per-instrument candle aggregator, interval definitions and migration support for 3m/30m. It does not yet claim that the Upstox socket is connected, that bars are durably persisted, or that detectors are live.

## Performance objectives

These are targets to measure, not current guarantees:
- Tick-to-in-memory-candle update p99 below 5 ms on the development laptop.
- No synchronous database calls in the tick callback.
- One bounded asynchronous persistence path for completed bars.
- Measure feed lag and processing lag separately using exchange, provider and local timestamps.

## Failure handling

- Reconnects re-authorize and re-subscribe; initial snapshots are required before declaring synchronization.
- Missing minutes trigger degraded coverage and historical repair, never synthetic OHLCV.
- Stale and out-of-order observations are rejected and counted.
- Volume baseline gaps and counter resets remain visible as data-quality metadata.
- Queue saturation marks data degraded; it must not block the WebSocket callback indefinitely.
