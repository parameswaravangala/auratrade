# ADR 0072: Opportunity board for the Intelligence Center

Status: Accepted (2026-12-03)

Numbered 0072: ADR 0071 (stored discovery ranking, PR #110) landed first. A follow-up can read
the stored ranking for the previous session instead of recomputing it.

## Context
The Intelligence Center design shows top-opportunity cards with price, sparkline, score, a
"confidence" percentage, tags and "+N ranks today", plus an opportunity engine (scanned,
qualified, high conviction, new breakouts, earnings catalysts). The page so far listed raw
`/dev/discovery` output: no price, no history, no rank change, and a dev-only endpoint.

We have no calibrated probability for any discovery tag. The 2026-12-02 tag backtest
(`docs/research/2026-12-02-discovery-tag-backtest.md`) measured how often each tag's signals beat
NIFTY over 20 sessions, next to an all-share control. We have no earnings calendar.

## Decision
- `GET /api/v1/market/opportunities` (`overview.OpportunityBoardService`), read-only.
- **Rank change without a new table.** Discovery is run for the latest session and for the
  previous trading day (from `TradingCalendar`); rank change is the previous rank minus today's.
  "New today" means it did not qualify in the previous session. If the calendar does not cover
  the previous day or no share could be scored, rank changes are left out with a caveat (fail
  closed), never guessed. Recomputing is point-in-time from stored candles, so no snapshot job or
  migration is needed. A stored snapshot becomes worth it once discovery rules change often enough
  that yesterday's rank under today's rules differs from what was shown yesterday.
- **Cards**: the best five overall plus the best five of each tag, so every tag filter has cards.
  Each card carries the end-of-day close (split- and bonus-adjusted, ADR 0068), change, 30 closes,
  factors and tags.
- **"Confidence" becomes "Tag hit rate"**: the highest measured hit rate among the card's tags,
  always shown next to the all-share control (for example 50.4% vs 46.1%). The numbers live in
  `src/main/resources/overview/discovery-tag-evidence.csv` with the study name, period, horizon,
  measure and research reference; a malformed file fails startup. It is updated only by rerunning
  the backtest and recording the run in `docs/research`. Recomputing it live takes about two minutes
  and the answer changes rarely.
- **Engine**: scanned, qualified, new today, breakouts (momentum-breakout tag), intraday signals.
  "High conviction" and "earnings catalysts" are dropped: we have no measure or data for either.
- Two discovery runs take 10 to 40 s on a normal database, so the result is reused for 10 minutes
  and refreshed in the background (`RefreshingCache`, shared with the market overview), and warmed
  at startup when jobs are on.

## Consequences
- The UI no longer calls `/dev/discovery` for the Intelligence Center.
- The footnote says the ranking is by discovery score, which the backtest found no better than the
  average share, and that past hit rates are not a forecast.
- With jobs off, the first request after startup waits for both runs.
