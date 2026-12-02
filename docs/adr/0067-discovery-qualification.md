# ADR 0067: Discovery returns only qualifying shares

- Status: Proposed
- Date: 2026-12-02
- Related: ADR 0049 (OHLCV opportunity discovery), ADR 0040 (strategy gate)

## Context

`/dev/discovery` (ADR 0049) scored every liquid share and returned them all, best score first. On
2026-12-01 1,364 shares were evaluated and 1,364 became "candidates". Its pattern tags were loose:
`relative-strength-leadership` meant any 60-session outperformance of NIFTY (99 of the top 100
had it), `momentum-breakout` fired up to 3% below the 52-week high, and `volume-expansion` counted
heavy selling. The Opportunity Radar showed this list as "opportunities", which overstated it.

## Decision

1. Discovery still scores every eligible share, but returns only shares that **qualify**: a
   discovery score of at least `minScore` (default 60, request parameter `minScore`, 0 to 100) and
   at least one pattern tag. The response reports `scored` (all scored shares), `minScore`,
   `discovered` (qualifying shares) and `patternRules` (the rule text behind each tag).
2. Tighter tags (all on the latest session, from `DiscoveryScorer.PATTERN_RULES`):
   - `momentum-breakout`: close at or above the prior 252-session high, volume at least 1.5x the
     20-session average, up on the day, close above EMA50.
   - `pullback-continuation`: EMA50 above EMA200, close above EMA50, 2% to 8% below the high.
   - `relative-strength-leadership`: positive 60-session excess return over the benchmark **and**
     in the top 10% of scored shares. This is cross-sectional, so `OpportunityDiscoveryService`
     assigns it after scoring.
   - `volume-expansion`: volume at least 2x the 20-session average on an up day.
   - `52w-high-momentum`: within 1% of the high, close above EMA50, EMA50 above EMA200.
   - `potential-trend-reversal`: RSI(14) below 35 while the close is above EMA200, up on the day.
3. Qualifying is a filter, not a validation. The UI keeps saying "Not validated" and shows the
   gate-approved selection count next to it.

## Consequences

- The radar shows far fewer shares, and each tag means something narrower.
- The thresholds are judgement calls, not fitted or backtested. Follow-up: run each tag through the
  strategy gate (or the screen backtest) before any tag is treated as evidence; revise this ADR with
  the results.
- Callers that read `discovered` as "all scored shares" now get the qualifying count; `scored`
  holds the old meaning.

## Results (2026-12-02)

First tag backtest (`/dev/backtest/discovery-tags`, 2019-01 to 2026-08, gross of costs, prices
adjusted per ADR 0068; `docs/research/2026-12-02-discovery-tag-backtest.md`):
- Only pullback-continuation beats the all-eligible control on every measure, by a small margin
  (median excess +0.10% at 20 sessions, +0.85% at 60). It is a candidate for a pre-registered
  strategy version through the gate, not evidence on its own.
- Volume expansion is worse than the average share; relative-strength leadership as a one-day tag
  is not better than it; the 10 best discovery scores per date have a lower median than the
  average share.
- No threshold was changed after seeing these results.
