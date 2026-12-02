# ADR 0065: Bounded asynchronous live-candle persistence and recovery

- Status: Accepted (initial implementation)
- Renumbered: was a second ADR 0059 (2026-12-02); ADR 0059 is "Deterministic intraday signal candidates".
- Date: 2026-12-01

## Context

Live WebSocket callbacks must not block on PostgreSQL. Completed intraday bars must be persisted asynchronously, but an unbounded queue can exhaust memory and a bounded queue can overflow during a database outage or traffic burst. A process restart can also interrupt the in-memory write queue or the WebSocket connection.

## Decision

Introduce a bounded ArrayBlockingQueue between candle events and JDBC persistence:
- only completed candles enter the persistence queue; provisional candle updates remain in memory for real-time consumers;
- queue capacity and batch size are configurable (auratrade.marketdata.persistence.queue-capacity, auratrade.marketdata.persistence.batch-size);
- a single background worker drains bounded batches and groups them by instrument and interval;
- batches are idempotently upserted into the existing candle table with source UPSTOX_LIVE;
- per-candle quality metadata is stored separately in candle_quality; volume completeness is explicit, and a missing quality row means unknown rather than complete;
- a failed in-flight batch is retained and retried with exponential backoff (250 ms to 30 seconds);
- queue saturation never blocks the publisher: the overflow counter increments and the instrument is marked for REST reconciliation;
- /actuator/health reports a degraded health status when failures, overflow or outstanding gaps exist.

A gap registry records instruments requiring reconciliation. On every WebSocket open (including process restart/reconnect) and on socket close/error, the active subscription set is marked for repair. A scheduled reconciler fetches current-session 1-minute candles from Upstox V3 and upserts completed bars only. It handles at most 50 instruments per minute, below the documented Upstox historical-candle limits. Reconciliation is idempotent and clears an instrument's gap only after a successful database upsert.

## Recovery semantics and limitations

- REST reconciliation is authoritative for current-session 1-minute OHLCV. It repairs candle rows after a disconnect, restart, queue overflow, or database recovery.
- It intentionally excludes the currently forming minute.
- REST-recovered volume is marked complete; streamed volume remains incomplete when the cumulative-volume baseline was unavailable or reset.
- Derived 3m/5m/15m/30m bars are not rebuilt by this initial recovery service; that is follow-up work.
- Queue overflow is observable and triggers repair; the live feed callback does not wait for REST.
- A prolonged database outage can fill the bounded queue. New events then create explicit gap markers; the recovery worker repairs the affected instrument's 1m series after service recovery.
- An abrupt process kill can lose an in-memory batch before it is committed. Startup reconciliation of every active subscription repairs the current trading session, provided the provider still exposes that session's intraday candles and the instrument remains subscribed.
- The implementation does not yet provide a disk-backed WAL. Do not describe it as zero-loss durable messaging; the current guarantee is bounded memory, observable overflow, retry of the in-flight batch, and provider-based reconciliation.

## Operational defaults

- Queue capacity: 20,000 completed candle updates.
- Batch size: 250 updates.
- REST recovery: 50 instruments per minute.
- Source identity: UPSTOX_LIVE.
- No strategy, LLM, or real-order calls are made by this persistence path.
