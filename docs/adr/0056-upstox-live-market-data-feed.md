# ADR 0056: Upstox Market Data Feed V3 for live intraday data

- Status: accepted
- Date: 2026-12-01
- Scope: personal-use AuraTrade deployment; market data only, no order placement

## Context

AuraTrade already has a provider-neutral historical candle interface (`MarketDataProvider`), an Upstox REST candle provider, a provider-key instrument mapping, candle validation/storage, and scheduled historical/EOD ingestion. It does not yet have a live streaming adapter.

Upstox Market Data Feed V3 uses a WebSocket connection and Protobuf-encoded `FeedResponse` messages. The V3 authorization endpoint returns a one-use WebSocket redirect URI. Subscription messages are binary UTF-8 JSON frames. The provider sends market status, an initial snapshot, then live updates.

## Decision

1. Add a separate `UpstoxMarketDataStreamer` lifecycle component. Do not add streaming methods to `MarketDataProvider`: that interface is for historical candles and synchronous backfills.
2. Use the Upstox V3 authorization endpoint and the account's OAuth access token. Keep this credential separate from `UPSTOX_ANALYTICS_TOKEN` until an account-level smoke test confirms which token type Upstox accepts for the WebSocket authorization endpoint. Never log tokens or the one-use redirect URI.
3. Start with `full` mode for the NIFTY 500 equity universe plus NSE benchmark indices. Upstox documents a 2,000-instrument individual limit for Full mode and a 1,500 combined limit across feed modes; do not subscribe to the entire NSE cash master in Full mode.
4. Decode the official V3 Protobuf schema. Preserve provider instrument key, exchange event timestamp, feed current timestamp, local receive timestamp, feed type and raw/normalized payload provenance.
5. Treat WebSocket OHLC updates as provisional intraday observations. Do not overwrite validated historical/EOD candles with live feed data. Finalized minute bars must be reconciled against the historical candle endpoint and stored with an explicit source/quality distinction.
6. Reconnect with bounded exponential backoff, re-authorize for each new connection, and re-send the current subscription set after reconnect. Expose connection state, last message time, subscribed count, reconnect count and last error without exposing secrets.
7. Keep the streamer disabled by default. Enable explicitly in the local development profile after credentials are configured. No live order or portfolio action is permitted by this integration.
8. Apply backpressure and bounded buffering. Coalesce latest quote state by instrument; persist finalized minute bars and sampled/meaningful quote observations rather than blindly writing every tick to PostgreSQL.

## Feed and limits

- `ltpc`: lightweight last-trade updates; Upstox documents up to 5,000 individual instrument keys.
- `full`: LTPC, five-level market depth, extended feed metadata, option Greeks and market OHLC; up to 2,000 individual keys.
- `full_d30`: 30-level depth; Upstox Plus only, up to 50 individual keys.
- Normal account connection limit: 2 WebSocket connections.
- The Full feed includes live 1-minute, 30-minute and daily OHLC updates; index feed payloads have a distinct Protobuf union branch.
- Market status and initial snapshots must be handled before treating the stream as synchronized.

## Consequences

- The existing REST historical/EOD provider remains the source for backfills and reconciliation.
- Live signal evaluation can consume streaming observations without changing the strategy's historical candle contract.
- Point-in-time snapshots must distinguish exchange event time, provider current time and AuraTrade receive/ingest time. Late or stale messages must not be treated as current.
- A WebSocket connection is not proof of complete coverage: health checks must include subscription acknowledgements/snapshot coverage and per-instrument freshness.
- An integration smoke test requires a valid Upstox credential and a live market session. Until that test passes, token compatibility and end-to-end feed availability remain unverified.

## References

- https://upstox.com/developer/api-documentation/v3/get-market-data-feed/
- https://upstox.com/developer/api-documentation/get-market-data-feed-authorize-v3/
- https://upstox.github.io/upstox-java/examples/websocket/market_data/v3/
- https://github.com/upstox/upstox-java/blob/master/src/main/java/MarketDataFeedV3.proto
