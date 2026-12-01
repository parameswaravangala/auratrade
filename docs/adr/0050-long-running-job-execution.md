# ADR 0050: Reusable long-running execution jobs

- Status: proposed implementation on `feature/discovery-intelligence-v1`
- Date: 2026-11-30

## Context

Strategy validation and backtests can take minutes. Holding the initiating HTTP request open gives
the UI no reliable stage-level progress and makes refresh/reconnect behavior fragile. Each feature
must not invent its own progress protocol.

## Decision

Introduce a shared execution-job platform capability:

- Submit work through an HTTP endpoint and return a job ID immediately.
- Persist job state and ordered progress events in PostgreSQL.
- Publish live server-to-browser updates using Server-Sent Events (SSE).
- Replay persisted events after reconnect using SSE event IDs and `Last-Event-ID`.
- Expose a shared job snapshot API and cancellation endpoint.
- Let feature services report named stages, progress counters and messages through a transport-neutral
  reporter interface.
- Render stages through the shared React `ExecutionStageRibbon` and subscribe through
  `useExecutionJobStream`; feature screens do not implement SSE themselves.
- Keep WebSocket optional for future bidirectional interactive agent sessions; SSE is the default
  for server-to-UI progress.

## Initial implementation

Strategy Validation is the first consumer. Backtest Studio is the second consumer, submitting up to four independent portfolio simulations as separate jobs. Its stages are:

1. Prepare historical data
2. Replay signals across the share universe
3. Load candidate price histories
4. Simulate parameter combinations
5. Evaluate validation checks

The existing synchronous GET gate endpoint remains for compatibility. Backtest Studio submits a portfolio run through `POST /dev/backtest/portfolio/jobs`; each strategy has an independent job ID and its own SSE stream. The portfolio simulator reports progress through share-universe replay, candidate-history loading and trading-session simulation. Strategy Lab submits a
background job through `POST /dev/strategies/{id}/gate/jobs`, subscribes to
`GET /dev/execution-jobs/{id}/events`, and retrieves the job snapshot from
`GET /dev/execution-jobs/{id}`. Cancellation uses
`POST /dev/execution-jobs/{id}/cancel`.

## Operational and security constraints

- The first worker implementation is a bounded, in-process executor (three workers); PostgreSQL
  persists state/events but is not yet a distributed durable queue.
- Jobs left queued or running when the process restarts are marked failed with an explicit restart
  message. Arbitrary Java task lambdas are not automatically resumed.
- SSE sends keepalive comments while subscribers are connected. Browsers reconnect automatically;
  missed events are replayed from persisted event IDs.
- Cancellation is cooperative. A worker checks its cancellation token at stage/progress boundaries;
  a long inner computation may not stop immediately.
- Current endpoints are dev-profile only and protected by the existing loopback Host/Origin guard.
  Production use requires authenticated tenant ownership and authorization on submit, read, stream,
  and cancel operations.
- Add retention/cleanup, queue admission limits, distributed worker leasing, metrics and trace
  propagation before scaling to multi-instance production.

## Consequences

- Strategy Validation no longer needs to keep a long-running HTTP request open.
- Stage ribbon status is derived from backend job state; no progress is fabricated in the browser.
- Backtest Studio, market scans, ingestion and AI agent tasks can adopt the same job contract without
  implementing another progress transport.
- WebSocket can be added later without changing job lifecycle or stage reporting contracts.
