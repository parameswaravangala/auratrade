# Results: Radar portfolio backtest (2026-12-04)

- Pre-registration: [`2026-12-04-radar-portfolio-preregistration.md`](2026-12-04-radar-portfolio-preregistration.md).
  The owner approved it by merging PR #147 (merge commit `1fc53b2`, 2026-12-04 09:57 UTC)
  before any run. Its "Draft for owner approval" status line was left unchanged, because the
  file is not edited after the run.
- Code: PR #148 (`selection.RadarReplay`, `backtest.RadarRankedSource`).
- Runs: 2026-12-04, from 17:43 to about 19:00 IST, on a local test copy at that branch. Data to
  the last completed session, 2026-12-03.
- Research record, not investment advice.

## Verdict: fail (4 of 6 checks)

The Radar fails the pre-registered rules on checks 5 and 6. Under the rules, `auto-swing-1` may
still follow the Radar as a forward test if the owner decides so, but that is recorded as
**unsupported by the backtest**. No reweighting of the Radar is tuned on this window.

| # | Check (out of sample 2023-01-01 to 2026-12-03, default setting) | Threshold | Radar | Result |
|---|---|---|---|---|
| 1 | Trades | at least 100 | 139 | pass |
| 2 | CAGR after costs | above Nifty (9.16%) | 17.12% | pass |
| 3 | Profit factor | above 1.2 | 1.67 | pass |
| 4 | Sweep settings beating Nifty out of sample | at least 10 of 18 | 10 of 18 | pass (just) |
| 5 | Expectancy without the 5 best trades | above 0 | −INR 612 per trade | **fail** |
| 6 | Maximum drawdown | no deeper than −25% | −26.19% | **fail** |

Check 5, computed as pre-registered: (1,857,297.61 − 1,000,000 − 939,313.32) / (139 − 5) =
−612.06. The five best trades (CUPID 402,485; JINDALSAW 159,883; GALLANTT 148,759; ANANDRATHI
145,864; KAPSTON 82,322) made more than the whole run's net gain of 857,298. Without them the
remaining 134 trades lost money in total. The out-of-sample profit is carried by a handful of
very large winners.

## Default setting, side by side with the control

Same rules for both: INR 10 lakh, 10 positions, 1% risk, 20% maximum position, 3 x ATR(14),
hold 120, regime filter on, 5 bps slippage, Zerodha delivery costs. Control is
`relative-strength-leaders`, the screen `auto-swing-1` uses today.

| | Radar 2019–2026 | Control 2019–2026 | Radar 2023–2026 | Control 2023–2026 |
|---|---|---|---|---|
| CAGR | 22.02% | 21.78% | 17.12% | 22.33% |
| Nifty CAGR | 11.40% | 11.40% | 9.16% | 9.16% |
| Max drawdown | −25.51% | −42.81% | −26.19% | −27.97% |
| Nifty max drawdown | −38.44% | −38.44% | −15.77% | −15.77% |
| Sharpe | 1.20 | 1.17 | 0.97 | 1.30 |
| Profit factor | 1.94 | 1.75 | 1.67 | 1.74 |
| Trades | 261 | 299 | 139 | 131 |
| Win rate | 38.3% | 30.4% | 36.0% | 37.4% |
| End equity (INR) | 4,837,814 | 4,760,888 | 1,857,298 | 2,202,745 |
| Expectancy without 5 best (check 5) | | | −612 | +2,062 |

Control check 5 out of sample: (2,202,744.96 − 1,000,000 − 942,903.90) / 126 = +2,062.22.

Exits by reason:

| | Stop | Stop (gap) | Time limit | End of run | Corporate action |
|---|---|---|---|---|---|
| Radar 2019–2026 | 127 | 25 | 99 | 10 | 0 |
| Control 2019–2026 | 130 | 65 | 93 | 10 | 1 |
| Radar 2023–2026 | 62 | 21 | 46 | 10 | 0 |
| Control 2023–2026 | 54 | 20 | 47 | 10 | 0 |

Radar by year (Nifty in brackets): 2019 2.0% (11.5%), 2020 29.7% (14.9%), 2021 44.4% (24.1%),
2022 11.9% (4.3%), 2023 54.2% (20.0%), 2024 38.3% (8.8%), 2025 12.9% (10.5%), 2026 −6.0%
(−1.8%).

What the comparison says:

- **Over the whole history** the Radar and the control earn about the same (22.0% vs 21.8%
  CAGR). The Radar does it with a much shallower drawdown (−25.5% vs −42.8%), fewer gap-through
  stops (25 vs 65) and a higher win rate.
- **Out of sample** the control is ahead on return (22.3% vs 17.1%), Sharpe and profit factor,
  and it passes check 5 where the Radar does not. Both breach −25% drawdown.
- **Across settings** the control is more robust: 16 of 18 sweep settings beat Nifty out of
  sample, against 10 of 18 for the Radar.
- So the backtest gives **no evidence that the Radar is a better entry source than the screen**
  `auto-swing-1` uses now. It is less volatile over the long run, not more profitable.

## Sweep (18 settings, in sample 2019–2022, out of sample 2023 to 2026-12-03)

Radar, sorted by in-sample Sharpe (as the sweep reports it). Nifty out of sample: 9.16% CAGR.

| Stop x ATR | Hold | Regime | In-sample CAGR | In-sample Sharpe | Out-of-sample CAGR | Out-of-sample drawdown | Out-of-sample trades | Beats Nifty |
|---|---|---|---|---|---|---|---|---|
| 2 | 120 | on | 28.32% | 1.17 | 26.35% | −30.04% | 189 | yes |
| 3 | 120 | on | 20.94% | 1.14 | 17.12% | −26.19% | 139 | yes |
| 1.5 | 120 | on | 27.73% | 1.11 | 12.33% | −36.18% | 267 | yes |
| 2 | 60 | on | 21.19% | 0.91 | 15.88% | −24.92% | 271 | yes |
| 1.5 | 60 | on | 21.04% | 0.88 | 11.99% | −32.34% | 380 | yes |
| 2 | 120 | off | 16.16% | 0.74 | 19.81% | −37.67% | 224 | yes |
| 3 | 20 | on | 12.14% | 0.72 | −0.66% | −36.41% | 448 | no |
| 3 | 120 | off | 10.21% | 0.61 | 6.16% | −45.52% | 177 | no |
| 3 | 60 | on | 8.66% | 0.55 | 17.91% | −21.07% | 199 | yes |
| 3 | 20 | off | 6.48% | 0.41 | −11.20% | −55.80% | 611 | no |
| 1.5 | 120 | off | 6.35% | 0.37 | 15.13% | −50.89% | 314 | yes |
| 3 | 60 | off | 5.14% | 0.35 | 6.89% | −37.87% | 267 | no |
| 2 | 60 | off | 3.33% | 0.26 | 9.61% | −34.78% | 378 | yes (by 0.45 points) |
| 1.5 | 60 | off | 0.99% | 0.18 | 10.76% | −54.12% | 465 | yes |
| 2 | 20 | on | 0.74% | 0.16 | −4.11% | −40.15% | 560 | no |
| 1.5 | 20 | on | −0.86% | 0.11 | −9.41% | −55.68% | 691 | no |
| 2 | 20 | off | −9.80% | −0.22 | −12.88% | −61.54% | 780 | no |
| 1.5 | 20 | off | −23.64% | −0.67 | −25.64% | −77.66% | 991 | no |

- 10 of 18 beat Nifty out of sample, the minimum for check 4. One of them by under half a
  point.
- Every 20-session hold loses to Nifty. The regime filter helps in most pairs.
- The best in-sample setting (2 x ATR, 120, regime on) also did best out of sample, with 26.35%,
  but with a −30% drawdown. It is not the pre-registered setting, and choosing it now would be
  tuning on the out-of-sample window.
- The sweep's row for the default setting matches the separate out-of-sample run exactly (17.12%,
  −26.19%, 139 trades).

Control (`relative-strength-leaders`), same order and columns. It beats Nifty out of sample in
**16 of 18** settings, against 10 of 18 for the Radar:

| Stop x ATR | Hold | Regime | In-sample CAGR | In-sample Sharpe | Out-of-sample CAGR | Out-of-sample drawdown | Out-of-sample trades | Beats Nifty |
|---|---|---|---|---|---|---|---|---|
| 3 | 120 | off | 17.02% | 0.87 | 27.43% | −27.96% | 167 | yes |
| 3 | 120 | on | 16.36% | 0.86 | 22.33% | −27.97% | 131 | yes |
| 2 | 20 | on | 18.29% | 0.82 | 23.77% | −31.11% | 554 | yes |
| 3 | 20 | on | 12.78% | 0.80 | 19.82% | −20.55% | 452 | yes |
| 3 | 20 | off | 13.39% | 0.76 | 16.18% | −27.84% | 627 | yes |
| 3 | 60 | on | 12.04% | 0.72 | 33.81% | −16.07% | 201 | yes |
| 1.5 | 20 | on | 15.48% | 0.68 | 2.60% | −37.80% | 694 | no |
| 3 | 60 | off | 11.41% | 0.63 | 27.83% | −31.07% | 251 | yes |
| 1.5 | 120 | on | 13.15% | 0.60 | 24.15% | −34.56% | 268 | yes |
| 1.5 | 60 | on | 9.97% | 0.49 | 25.68% | −28.61% | 373 | yes |
| 2 | 120 | off | 8.40% | 0.44 | 25.49% | −46.72% | 264 | yes |
| 2 | 60 | off | 7.78% | 0.41 | 25.88% | −43.54% | 355 | yes |
| 2 | 20 | off | 6.48% | 0.37 | 12.74% | −39.19% | 766 | yes |
| 2 | 120 | on | 6.29% | 0.37 | 24.06% | −30.77% | 194 | yes |
| 1.5 | 60 | off | 5.63% | 0.34 | 11.58% | −54.44% | 467 | yes |
| 1.5 | 20 | off | 3.68% | 0.28 | −1.29% | −55.55% | 960 | no |
| 1.5 | 120 | off | −0.40% | 0.13 | 26.42% | −51.10% | 348 | yes |
| 2 | 60 | on | −5.09% | −0.09 | 21.19% | −32.25% | 290 | yes |

- The control is far less sensitive to its settings than the Radar: even 20-session holds beat
  Nifty in most of its rows. Its out-of-sample window (2023 to 2026) was strong for every
  setting, in-sample results were weaker, and its in-sample ranking did not predict its
  out-of-sample ranking well.
- The control is not judged by the six checks. If it were, it would fail check 6 (−27.97%) and
  pass the other five.

The relative-strength-leaders sweep last reported 13 of 18 (ADR 0023, data to 2026-11-26). The
16 here use data to 2026-12-03 and prices adjusted for splits and bonuses since ADR 0068, so the
two counts are not directly comparable.

## Caveats (as pre-registered, plus what the run showed)

- **Survivorship.** Only today's listed shares; delisted shares are missing. This flatters both
  the Radar and the control.
- **Concentration.** One trade (CUPID, July 2025 to January 2026) made INR 10.5 lakh in the full
  run and INR 4.0 lakh out of sample. Results this dependent on a few small-cap winners are
  fragile.
- **All shares, not the NIFTY 500.** Past index membership is not stored, so a NIFTY 500-only run
  would not be honest. None was run.
- **Weights set in December 2026**, after this history existed. They may suit recent markets.
- **Dividends** are not adjusted. Costs are Zerodha's published delivery charges, read
  2026-11-26. Slippage is an assumption. No liquidity limits or partial fills.
- **One history**, 2019 to 2026, with strong 2023 and 2024 years for smaller shares.
- **Candidates.** The backtest keeps 30 per session; the paper account takes the top 10.

## Reproduce

On a backend at PR #148, signed in as the owner:

- `POST /dev/backtest/portfolio/jobs` with `{"screen":"discovery-radar","from":"2019-01-01","to":"2026-12-03","initialCapital":1000000,"maxPositions":10,"riskPct":1,"maxPositionPct":20,"atrMultiple":3,"maxHold":120,"slippageBps":5,"costs":true,"regime":true}`,
  then the same with `"from":"2023-01-01"`, and both again with `"screen":"relative-strength-leaders"`.
- `GET /dev/backtest/sweep?screen=discovery-radar&from=2019-01-01&split=2023-01-01&to=2026-12-03`,
  and the same for `relative-strength-leaders`.
- The full Radar replay takes about 40 minutes for 2,429 shares; later sub-periods and the sweep
  reuse it.
