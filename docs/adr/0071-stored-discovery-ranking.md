# ADR 0071: Stored discovery ranking, one snapshot per session

- Status: Accepted
- Date: 2026-12-03
- Related: ADR 0017 (scheduled jobs), ADR 0049 (OHLCV opportunity discovery), ADR 0067 (discovery
  qualification), ADR 0068 (corporate actions), ADR 0024 (paper trading job)

## Context

`GET /dev/discovery` (`OpportunityDiscoveryService.run`) scores the whole universe on every call.
On 2026-12-02 one call took 158 s against the dev database, and several concurrent calls used up
the Hikari pool (10 connections), so unrelated endpoints returned HTTP 500. The V2 stock detail
screen (`/v2/stocks/$symbol`) shows a share's discovery rank by fetching the top 100 and searching
it, and wants "yesterday's rank" for its "What Changed Today?" panel. Nothing keeps yesterday's
ranking, and recomputing it costs another full pass.

The result for a finished session does not change during the evening or the next day: it depends
only on stored daily candles up to that session (and the ACTIVE price adjustments, ADR 0068).

## Options

1. **Table filled by a scheduled job (chosen).** A job after the EOD candles and price
   adjustments scores the universe once per session and stores every scored share. The endpoint
   reads the table.
   - Plus: reads take milliseconds; one heavy pass a day, at a time nothing else is busy; history
     builds up by itself, so "yesterday" and later trend views are free; survives restarts; the
     job framework already gives run history, locking and catch-up.
   - Minus: a migration and a job to maintain; about 3,000 rows a session (well under 1 GB a
     year with factors); a stored ranking is a snapshot and is not recomputed when a split is
     confirmed later.
2. **In-memory cache keyed by asOf** (for example a `ConcurrentHashMap` with single-flight).
   - Plus: a few lines, no schema.
   - Minus: the first call of each day still takes minutes; lost on restart; no history unless
     each past session is recomputed (another 158 s each); memory grows with every asOf asked for.
3. **Make the pass itself fast** (parallel scoring, smaller lookback, incremental indicators).
   - Worth doing later, but it changes no behaviour above: even at 10 s, recomputing on every
     page view and every yesterday lookup is waste, and history still needs storing.

## Decision

1. **Migration V23**: `discovery_run` (one row per session and candle source: counts, skip
   reasons, when computed) and `discovery_ranking` (one row per scored share: instrument id,
   symbol, rank by score among all scored shares, score, pattern tags, factors and the six
   metrics the endpoint returns). Scores and metrics are `NUMERIC`, read into `BigDecimal`.
   Every scored share is stored, not only qualified ones, so a share below the ADR 0067 cut still
   has a rank and any `minScore` can be applied when reading. Pattern tags include the
   cross-sectional relative-strength tag, which needs the whole universe.
2. **Job `discovery-ranking`** at 20:10 IST (after `price-adjustments` 20:00, before
   `paper-trading` 20:15) and at startup. Like the paper job, it owes only sessions the EOD job
   has completed, so it never ranks a half-loaded day. On its first run, and after a long gap, it
   ranks at most `auratrade.jobs.discovery-ranking.max-catch-up-sessions` sessions (default 2,
   so the previous session exists from day one). Re-ranking a session replaces it in one
   transaction (idempotent).
3. **`GET /dev/discovery`** serves the stored run for the session asked for (default: the latest
   candle session). If that session is not stored it computes live as before, but only one live
   pass runs at a time; a second caller gets HTTP 409 instead of taking more connections. The
   response says `origin` (`stored` or `live`) and `computedAt`. `live=true` forces a live pass.
4. **`GET /dev/discovery/rank?symbol=&asOf=`** returns a share's entry in the latest stored session
   (on or before `asOf`) and in the trading session before it, each with rank, number scored,
   discovery rank (position among qualified shares at the default minimum score, or null),
   score and tags. A session that is not stored is null, never replaced by an older one, so
   "yesterday" always means the previous trading session.

## Consequences

- The stock detail screen and the radar read discovery in milliseconds; the pool is no longer
  exhausted by page views.
- Rankings are point-in-time snapshots: what discovery said that evening. A split confirmed later
  does not rewrite earlier rankings. `POST /dev/discovery/rankings?asOf=` ranks and stores (or
  replaces) one session by hand, under the same one-at-a-time guard; it is also how a session from
  before the job existed gets stored.
- A session that is not stored still computes live on `GET /dev/discovery?asOf=`, one at a time.
- No tag or score has been validated (ADR 0067); storing them does not change that.
