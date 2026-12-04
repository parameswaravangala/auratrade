# Radar swing strategy: draft specification (2026-12-04)

- Status: **Draft for owner review.** Owner decision 2026-12-04: `auto-swing-1` forward-tests
  version 1.0.0, recorded as unsupported by the backtest. Its settings version 2 (screen
  `discovery-radar`, other settings unchanged) is effective from session 2026-12-07. That
  session's evening run makes the first Radar proposals, for the 2026-12-08 open. Questions 2 to 4
  at the end are still open.
- Name: `radar-swing@1.0.0`. Version 1.0.0 is exactly what the Radar portfolio backtest ran and
  what an account using `discovery-radar` does today (ADR 0083). Any rule change gets a new
  version.
- Evidence: [`2026-12-04-radar-portfolio-results.md`](2026-12-04-radar-portfolio-results.md).
  Version 1.0.0 **failed** its pre-registered backtest, passing 4 of 6 checks.
- Research record, not investment advice.

## 1. Hypothesis

Shares that score well on several OHLCV factors at once rise more than Nifty 50 over the next one
to six months:
- trend;
- momentum;
- volume;
- closeness to the 52-week high;
- relative strength;
- market context.

They do best when also showing a named pattern. The score finds them, and a volatility-scaled stop
and a long holding limit let them run.

What the backtest said about it: true over 2019 to 2026 as a whole (22% a year against 11% for
Nifty). From 2023 the gain came from a handful of large winners, and the other 134 trades lost
money in total.

## 2. Universe

| | Version 1.0.0 (tested) | Under discussion (ADR 0084, not tested) |
|---|---|---|
| Shares | All NSE EQ shares that pass the screener guards | NIFTY 500 members only, for swing accounts |
| Guards | Not stale, at least 253 sessions of history, at least INR 1 crore average traded value, no one-day move over 40% (possible corporate action) | Same |

A NIFTY 500-only version cannot be backtested honestly: past index membership is not stored. It
would need its own version number and a forward test.

## 3. Selection (each trading session, after the close)

1. **Score.** `DiscoveryScorer` gives every eligible share a 0–100 score, from its last 253
   sessions and Nifty 50:

   | Factor | Weight |
   |---|---|
   | Trend alignment (price against EMA 20, 50 and 200) | 20 |
   | 60-session momentum | 15 |
   | Volume expansion against the 20-session average | 15 |
   | Proximity to the 52-week high | 15 |
   | 60-session relative strength against Nifty 50 | 15 |
   | 20-session momentum | 10 |
   | Market context | 10 |

2. **Tag.** Pattern tags, as defined in the scorer (thresholds from ADR 0067, set December 2026):
   - **momentum-breakout:** close at or above the prior 252-session high, volume at least 1.5×,
     up on the day, above EMA 50;
   - **pullback-continuation:** EMA 50 above EMA 200, close above EMA 50, 2% to 8% below the
     52-week high;
   - **52w-high-momentum:** within 1% of the 52-week high, in an uptrend;
   - **volume-expansion:** volume at least 2× on an up day;
   - **potential-trend-reversal:** RSI(14) under 35 above EMA 200, up on the day;
   - **relative-strength-leadership:** 60-session return beats Nifty 50 and ranks in the top 10%
     of scored shares. This is a cross-sectional tag, decided across all shares that day.
3. **Qualify.** Score 60 or more and at least one tag.
4. **Rank.** By score, best first; ties by symbol.
5. **Store.** Job `discovery-ranking` stores the ranking for the session (20:10 IST, ADR 0071).

## 4. Entry

- **Candidates.** The top 10 qualifying shares of the stored ranking for the latest completed
  session, never an older one. The backtest keeps 30, so it has spares when shares are already
  held or cash is short.
- **Regime filter.** No new entries unless Nifty 50 closed above its 200-session average. If the
  data is missing, no entries (fail closed).
- **Decision.**
  - Proposals are made at 20:15 IST, and again at 09:00 IST if the ranking was late.
  - Every order is decided before 09:15 IST: by the owner, or by the account itself when it is
    autonomous (ADR 0076).
- **Fill.** At the next session's open, plus 5 bps slippage and Zerodha delivery costs.
- **Skips.** Already held, no free slot, or not enough uncommitted cash.

## 5. Sizing

- 10 positions at most.
- Risk 1% of equity per trade. Quantity = risk ÷ (entry − stop).
- No position above 20% of equity, and never more than the uncommitted cash.
- Example: INR 10 lakh, a ₹500 share with ATR ₹10. The stop is ₹30 away, so the order is 333
  shares (₹1.67 lakh, 17% of equity).

## 6. Exits

| Exit | Rule | Backtest | Paper today |
|---|---|---|---|
| Stop | Entry − 3 × ATR(14), fixed at entry, never moved | Fills at the stop on the day it is touched, or at the open if it gaps through | Seen at the close, sold at the next open: a day late (ADR 0084 slice 1 fixes this) |
| Time | Sell after 120 sessions held | Close of session 120 | Proposed after the close, sold at the next open |
| Corporate action | A gap over 40% that isn't a confirmed split or bonus | Closed at the previous close | Automatic exits held until reviewed (R0-02) |
| Target or trailing stop | None | | |

## 7. Evidence for version 1.0.0

Default setting, INR 10 lakh, after costs:

| | 2019–2026 | 2023–2026 (out of sample) | Nifty 50, out of sample |
|---|---|---|---|
| CAGR | 22.0% | 17.1% | 9.2% |
| Max drawdown | −25.5% | −26.2% | −15.8% |
| Profit factor | 1.94 | 1.67 | |
| Trades | 261 | 139 | |
| Win rate | 38% | 36% | |
| Profit per trade without the 5 best | | −₹612 | |

What the backtest showed:
- **Strengths:** beats Nifty in most years, and has a shallower long-run drawdown than the
  relative-strength screen (−25.5% against −42.8%).
- **Weaknesses:**
  - The profit depends on a few small-cap winners (CUPID: ₹10.5 lakh of the ₹38 lakh gain from
    2019).
  - Drawdowns run deeper than −25%.
  - Short holds (20 sessions) lose money in every setting.
- **The control** (`relative-strength-leaders`, same rules) did better out of sample: 22.3% a
  year, positive profit without its 5 best trades, and 16 of 18 sweep settings beating Nifty
  against the Radar's 10.

## 8. Status and how it may be used

- **Backtest:** failed (checks 5 and 6). Under the pre-registered rules:
  - an account may follow it only as a **forward test**, recorded as unsupported by the backtest;
  - its weights are **not** re-tuned on 2019–2026 data, which has now been looked at.
- **Go-live:** decided only by the paper go-live criteria (ADR 0024):
  - 12 months and 50 trades;
  - beat Nifty after costs;
  - drawdown no deeper than −25%;
  - close to the backtest;
  - every order decided before the open.
- **Shadow account:** a cheap way to forward-test version 1.0.0 without risking an account
  slot. It is a research-only shadow paper account (ADR 0074), starting the next trading day.
  There's one gap: shadow accounts replay `strategy` module strategies, not entry sources. Making
  the Radar a `strategy` (section 9) closes it.

## 9. Possible version 2 ideas (not tested; for discussion only)

Each idea answers a weakness above. Because 2019–2026 has been looked at, any of them must be
pre-registered and judged on **new data only** (paper or shadow from the start date), never by
re-running this backtest until it passes.

| Idea | Weakness it targets | Cost |
|---|---|---|
| Lower the position cap from 20% to 10% | Dependence on a few huge winners; drawdown | Caps the winners too, which may remove the edge |
| No more than 3 positions per sector | Concentrated drawdowns | Needs a sector source (none stored yet) |
| NIFTY 500 only (ADR 0084) | Illiquid small-caps; slippage that isn't modelled | Fewer of the winners that made the backtest's profit |
| Require two tags, or a minimum score of 70 | Weak candidates | Fewer trades; check 1 (≥ 100 trades) gets harder |
| Book stops during the day, as the backtest does | Paper stops a day late | None for the rule; needs the live feed to cover holdings (ADR 0084 slice 1) |

The last row isn't a rule change: it makes paper trading match the tested rule. It should happen
whatever else is decided.

## 10. Open questions for the owner

1. **auto-swing-1** (decided 2026-12-04: forward test). One thing is open. Its 10 slots fill
   tonight with the screen's buys from the 2026-12-04 open, so the Radar can only enter as those
   positions exit. Its record will mix both sources for months. A clean test would need a fresh
   account that starts on the Radar.
2. **Universe.** Should version 1.0.0 run on all shares (as tested), or should a NIFTY 500
   version be its own forward test?
3. **Make it a `strategy`?** Should the Radar become a `strategy` module strategy with
   `version()`? Then shadow accounts and the strategy gate can run it, and its version shows on
   every order. Today it is an entry source that sits outside that lifecycle.
4. **Version 2.** Should any version 2 idea run in parallel as a shadow account, and which one?
