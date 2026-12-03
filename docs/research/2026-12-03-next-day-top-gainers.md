# Can we predict tomorrow's top 10 gainers? (2026-12-03)

Research record, not investment advice. Only free, local data: Upstox daily bars in the dev
database (`candle`, source UPSTOX, DAY). SQL in `scripts/research/next-day-gainers-*.sql`
(run with `docker compose exec -T db psql -U aura -d auratrade < file`; it builds a throwaway
`research.rs_feat` table that is not part of Flyway).

## Question

At the close of day t, using only what is known then (daily OHLCV), can we pick the shares that
will be among the 10 biggest close-to-close gainers on day t+1? Is there a pattern?

## Method

- Universe each day: EQ-series shares with at least 60 sessions of history and an average
  20-day turnover of at least INR 1 crore (the screener's ILLIQUID rule). On average
  **1,211 shares a day**, 2,150 days from 2018-03-28 to 2026-12-01, 2.33 million share-days.
- Target: the share's next-session return ranks in the top 10 of that day's universe
  (and, as a control, in the bottom 10). Base rate: 10 / 1,211 = about 0.8%.
- Excluded: pairs where the share skipped a session, moves above 40% either day (corporate-action
  rule of the screener), and any day touching a `price_adjustment` ex-date (any status).
- Features at day t: today's return, opening gap, close location in the day's range,
  volume / 20-day average, 20-day volatility of returns, 5- and 20-day returns, distance from the
  252-session high, price, 20-day turnover. Cross-sectional deciles per day.
- **Lift** = P(top 10 | feature bucket) / base rate. Lift 2 = twice as likely as a random share.
  Every lift is also shown for the **bottom 10** (losers), because a feature that only finds
  "shares that will move a lot" is not a direction signal.
- Stability: 2018-2022 vs 2023-2026. No parameter was fitted, so the second period acts as a
  hold-out for the rules below.

Limits: survivorship bias (only shares listed today; delisted shares are missing, see ADR 0068);
daily bars only, no news, no order book, no circuit-band data; gross of costs.

## Finding 1: the predictors predict *movement*, not *direction*

Top decile vs bottom decile of each feature (lift for the top 10 gainers / for the top 10 losers):

| Feature (top decile) | Lift, gainers | Lift, losers | Mean next-day % | Share up next day |
|---|---|---|---|---|
| 20-day volatility | **2.80** | **3.71** | -0.01 | 44.3% |
| 5-day return | 2.54 | 3.45 | 0.06 | 46.0% |
| Today's return | 2.53 | 2.55 | 0.23 | 47.1% |
| Volume / 20-day avg | 2.39 | 2.88 | 0.11 | 47.2% |
| 20-day return | 2.19 | 3.32 | 0.04 | 46.3% |
| Opening gap today | 1.79 | 2.21 | 0.10 | 46.7% |
| Lowest price decile | 1.62 | 1.92 | 0.05 | 44.6% |
| Close at the day's high | 1.54 | 1.47 | 0.20 | 47.9% |
| Lowest turnover decile | 1.33 | 1.30 | 0.07 | 46.2% |
| *All shares* | 1.00 | 1.00 | 0.06 | 47.3% |

The lowest-volatility decile has lift 0.18: calm large caps almost never make the list.
The lifts are the same in both periods (for example volatility 2.81 then 2.79), so this is a
stable structural fact. It is not an edge, though. **Top-gainer lists are mostly drawn from
volatile, cheaper, less liquid shares, and the same shares fill the top-loser lists even more
often.** Inside the top-volatility decile, close location and today's return add a little
direction: closing at the high gives lift 6.2 vs 6.4, and closing at the low gives 2.3 vs 6.6.
So a weak close is a better *loser* signal than a strong close is a *gainer* signal.

## Finding 2: the one strong pattern is a price-band lock, and it can't be traded

| Event at day t | Cases | Lift, gainers | Lift, losers | Next day close-to-close | of which gap at open | open to close |
|---|---|---|---|---|---|---|
| Up ≥ 9.5% and closed at the high | 4,136 | **17.9** (14.6 / 23.9) | 9.9 | +3.10% | **+3.82%** | **-0.72%** |
| New 52-week high, volume ≥ 2x | 2,500 | 10.6 | 8.9 | +2.23% | +2.98% | -0.75% |
| Today a top-10 gainer | 21,479 | 6.7 | 7.4 | +0.42% | +1.02% | -0.60% |
| Up ≥ 4.5% and closed at the high | 19,144 | 5.2 | 3.6 | +2.34% | +2.95% | -0.61% |
| Volume ≥ 3x | 121,598 | 2.9 | 3.7 | +0.14% | +0.55% | -0.41% |

Closes at the day's high cluster sharply just below +5%, +10% and +20%. In 0.25% buckets,
4.75-5.00% holds 12,270 cases against about 300-1,700 in the neighbouring buckets, with further
spikes at 9.75% and 19.75%. That points to shares closing **locked at a daily price band** with
buyers left unfilled. We inferred this from the data; the band rules were not checked at the
source. Those shares often reach the next day's list, but **all of the gain is in the opening
gap**. You can't buy a locked share at the close (no sellers), and from the next open the
average is negative in every row. Pick lists at the end of day t would capture none of it.

## Finding 3: pick rules catch less than one name in ten

Ten picks per day, scored at day t's close. The "hits" columns count how many of the 10 picks
landed in the next day's actual top 10 gainers or top 10 losers. Random picks would score 0.15
hits a day (0.08 at today's universe size).

| Rule | Period | Hits in top 10 gainers | Hits in top 10 losers | Close-to-close | Gap | Open to close |
|---|---|---|---|---|---|---|
| A: highest 20-day volatility | 2018-22 | 0.56 | 0.83 | -0.20% | +0.52% | -0.68% |
| | 2023-26 | 0.30 | 0.60 | -0.19% | +0.30% | -0.47% |
| B: today's top 10 gainers | 2018-22 | 0.85 | 0.96 | +0.36% | +1.10% | -0.73% |
| | 2023-26 | 0.73 | 0.79 | +0.49% | +0.93% | -0.42% |
| C: up ≥ 4.5%, closed at high | 2018-22 | 0.49 | 0.34 | +2.39% | +3.22% | -0.79% |
| | 2023-26 | 0.39 | 0.23 | +2.37% | +2.78% | -0.38% |
| D: volume ≥ 3x, up ≥ 4.5%, close in top 10% of range | 2018-22 | 0.38 | 0.43 | +1.26% | +2.20% | -0.91% |
| | 2023-26 | 0.39 | 0.31 | +1.19% | +1.52% | -0.32% |

(C and D average 4-7 picks a day because fewer shares qualify.)

The best rule (B, "yesterday's top gainers") gets about 0.8 of 10 right, 5 to 10 times better
than chance. It picks as many of the top losers, and from the open, the average pick loses money
before costs.

## Finding 4: most top gainers come from nowhere

Profile of the 21,480 actual next-day top-10 gainers (average gain 11.3%, median 10.5%):

- **40%** had a *quiet* day before (move under 2%, volume under 1.5x average). Daily bars carry
  no warning for them; they are news or event driven (results, orders, block deals, sector news).
- 44% were in the top two volatility deciles; 41% in the cheapest 30% of shares; 60% in the less
  liquid half of the universe.
- Only 8% were also top-10 gainers the day before; only 4% had closed at the high after a 4.5%+
  move.
- Only 9.8% opened 5% or more up: **most of the move happens during the session**, after the
  open.

## Conclusions

1. **Next-day top-10 gainers can't be predicted from end-of-day OHLCV in a tradable way.**
   The stable patterns (volatility, low price, low liquidity, recent big moves) find shares that
   *move*, not shares that *rise*. Each one predicts top losers as well or better.
2. The only strong directional pattern (a close locked at a price band, then a gap up) delivers
   its return in the overnight gap, which a close-of-day buyer can't get. From the next open it
   averages -0.3% to -0.9%, before costs.
3. The 40% of winners with no footprint point to where any real edge would be: **news and
   events** (the evidence ledger, ADR 0064) and **intraday** behaviour after the open (live feed,
   ADR 0056), not daily bars. Both are untested.
4. Fit for AuraTrade: a "probable top gainers" list would mislead users. A **volatility or
   "likely to move" list** is honest and stable (lift 2.8 in both periods), as long as it's
   labelled as movement, not direction. It suits watchlists and risk sizing, not buy lists.

## Possible next studies (not done)

- Intraday: does the first 15-30 minutes (gap, opening-range volume) predict the day's top 10
  close? Needs months of 1-minute history; we hold 3 days (live feed since 2026-12-01).
  Upstox historical intraday would need checking for limits and terms first.
- Events: join `market_intelligence_event` to next-day moves once the ledger has history.
- Verify NSE price-band rules at the source before using bands in any rule.
