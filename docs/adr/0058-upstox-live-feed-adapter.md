# ADR 0058: Upstox V3 live feed adapter

- Status: Accepted (initial adapter implementation)
- Date: 2026-12-01

## Context

AuraTrade needs a continuous intraday stream for the initial NSE cash-equity universe. The existing
intraday candle aggregator accepts normalized `LiveMarketTick` values, but no provider connection
existed. The feed callback must not perform database writes, strategy evaluation, or network calls.

## Decision

Add an opt-in Upstox Market Data Feed V3 adapter. It obtains the one-use authorized WebSocket URI
from `GET /v3/feed/market-data-feed/authorize`, connects to the returned `wss://` URI, sends
binary subscription requests, and decodes binary `FeedResponse` protobuf messages. It publishes
provider-neutral `LiveMarketTick` Spring events. `LiveMarketTickIngestion` forwards those ticks
to the existing in-memory `IntradayCandleAggregator` and publishes candle-update events.

The adapter:
- uses `UPSTOX_ACCESS_TOKEN`; it never logs the token or authorized URI;
- is disabled by default and requires `auratrade.marketdata.upstox.stream.enabled=true`;
- supports dynamic replacement of the desired provider-key -> AuraTrade instrument-id map;
- uses FULL mode so the stream includes cumulative traded volume;
- limits one connection to 2,000 FULL-mode instruments;
- reconnects after authorization, connection, close, or socket errors and resubscribes desired keys;
- skips unknown instrument keys and malformed protobuf frames rather than poisoning the stream;
- publishes normalized events only; it does not write to the database or invoke strategies.

The protobuf decoder is a small wire-format reader scoped to the fields AuraTrade currently consumes
(LTPC last traded price/time and FULL feed cumulative volume). Unknown protobuf fields are skipped.
It is not a generated full-schema object model; when AuraTrade begins consuming more fields, prefer
generated classes from the official Upstox proto schema and add compatibility fixtures.

## Deliberate boundaries / follow-up

This commit does not yet populate the subscription map. A separate universe loader must resolve the
effective NIFTY 500 constituents to current Upstox instrument keys and AuraTrade instrument IDs.
Do not subscribe every EQ instrument in the NSE master as a substitute for the NIFTY 500 universe.

The event bridge currently runs synchronously on Spring's event publisher thread and only performs
in-memory candle aggregation. The next increment must introduce a bounded asynchronous handoff for
persistence and downstream detector work, with explicit overflow/backpressure metrics and replay
recovery. Do not attach blocking persistence or LLM calls to this event path.

The adapter has not yet been validated against a live Upstox account in this environment. Unit tests
for protobuf fixtures, reconnect behavior, subscription delta handling, and candle event routing are
required before enabling the feed in a live session.

## Consequences

- Live streaming can be enabled independently of EOD candle ingestion.
- Existing daily candles remain the historical source of truth; derived intraday bars are a separate
  interval series.
- A missing or stale live feed must be surfaced as unavailable/stale, never interpreted as zero
  activity or as a negative signal.
- No real orders are placed by this integration.
