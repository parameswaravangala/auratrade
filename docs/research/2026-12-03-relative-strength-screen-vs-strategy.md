# Relative strength: why the screen beats Nifty and the strategy fails (2026-12-03)

Research record, not investment advice. Question: the `relative-strength-leaders` screen beat Nifty
out of sample in the sweep (ADR 0023), while the `relative-strength` strategy failed its gate (ADR
0042). Both are "relative strength", so which difference flips the result?

All runs on the dev profile against the local database, source UPSTOX, benchmark NIFTY, history
2019-01-01 to 2026-11-27, out of sample from 2023-01-01, Zerodha delivery costs, 5 bps slippage.
Prices back-adjusted for splits and bonuses (ADR 0068, B-020), with the rounding fix on branch
`perf/strategy-gate-speed`. Nifty out of sample: CAGR 9.15%, maximum drawdown -15.77%.

## The two are different trades

| | Screen `relative-strength-leaders` | Strategy `relative-strength` |
|---|---|---|
| Selection | 6-month return ahead of Nifty, close above 50-day SMA; top 10 by outperformance | 1- and 3-month return ahead of Nifty, close above 20/50/200 EMA, higher highs and lows |
| Entry | Next open | Buy-stop above the day's high, 3 sessions, 2% no-chase |
| Stop | 1.5, 2 or 3 x ATR(14) below the entry estimate | Day's low or last swing low, less 0.5% (at most 10% away) |
| Exits | Stop, holding limit 20, 60 or 120 sessions | Stop, half at 2R, ATR trail after 1R, holding limit 15 or 20 |
| Portfolio | 10 positions, 1% risk | 5 positions, 0.75% risk |

## Results

**Strategy gate** (`GET /dev/strategies/relative-strength/gate?to=2026-11-27`, 8 settings: trail 2 or
3 x ATR, regime filter off or on, hold 15 or 20): **fails** 6 of 7 checks. Out of sample 335 trades,
win rate 31%, expectancy -INR 802 per trade, profit factor 0.81, 0 of 8 settings beat Nifty, drawdown
at defaults -41.3%. This is the first completed run with the regime filter in the grid; it did not
help.

Trades by holding period (out of sample, chosen setting):

| Held | Trades | Winners | Net (INR) |
|---|---|---|---|
| 0 to 3 sessions | 97 | 0 | -6.30 lakh |
| 4 to 7 sessions | 56 | 1 | -3.55 lakh |
| 8 to 15 sessions | 61 | 13 | -2.03 lakh |
| 16+ sessions | 121 | 91 | +9.19 lakh |

By exit: 219 stops (26 winners, -9.64 lakh), 25 gaps through the stop (-0.96 lakh), 91 holding-limit
exits (71 winners, +7.92 lakh).

**Screen sweep** (`GET /dev/backtest/sweep?screen=relative-strength-leaders&from=2019-01-01&split=2023-01-01&to=2026-11-27`,
18 settings, 10 positions, 1% risk): 16 of 18 beat Nifty out of sample. Chosen in sample: 3 x ATR,
120 sessions, no regime filter: 26.8% CAGR, -28.0% drawdown, 166 trades. The weakest settings are
the tight-stop, short-hold ones: 1.5 x ATR and 20 sessions gave -4.4% (no filter) and 2.0% (filter).
These figures are higher than the 2026-11-26 sweep (20.2% for its chosen setting) because prices are
now split-adjusted and the history is two sessions longer; the two runs are not directly comparable.

**Screen with the gate's portfolio** (`/dev/backtest/portfolio`, 5 positions, 0.75% risk, out of
sample only):

| Stop | Hold | Regime | CAGR | Max drawdown | Trades |
|---|---|---|---|---|---|
| 2 x ATR | 20 | off | 4.96% | -24.3% | 407 |
| 2 x ATR | 20 | on | 4.75% | -17.9% | 305 |
| 3 x ATR | 120 | on | 13.16% | -9.3% | 58 |

## Reading

- The portfolio size is not the cause: the screen still beats Nifty with 5 positions and 0.75% risk
  when it holds long behind a wide stop.
- The exits are. With a 20-session limit the screen also falls below Nifty. In the strategy, 153 of
  335 trades were stopped within a week with one winner between them, while trades that lived 16
  sessions or more won three times in four. The structural stop at the day's low or last swing low
  sits inside normal daily noise, and the 20-session limit cuts off the winners that remain.
- So the relative-strength selection itself looks useful; the strategy's short swing exit is what
  loses money. This matches the 2026-11-28 reading that the losses come from the entry and exit
  rules and costs, not from one bad rule.

## What this does not show

- It is one history (2019 to 2026) and one out-of-sample window with a strong 2023 and 2024 for
  smaller shares. Survivorship bias flatters every number here.
- The out-of-sample window has now been looked at for these exit choices. A new strategy version
  with wider stops and longer holds must be specified from this in-sample evidence and the spec,
  written down before its gate run, and judged knowing the window is no longer untouched. A
  later, still unseen period (paper trading) is the honest test.
- The run times below were measured on a shared machine and are approximate.

## Gate run time

The strategy gate had never completed for relative strength (the 2026-11-30 run was cancelled). On
the old code a run did 605 of 2,429 shares of its first stage in 18 minutes (about 70 minutes for
that stage alone). With the exact speedups on `perf/strategy-gate-speed` (one pass for all settings,
shared indicator results, direct benchmark lookup) the whole gate took 1,175 seconds (about 20
minutes), with signals identical to replaying each setting on its own (`StrategyReplayTest`).
