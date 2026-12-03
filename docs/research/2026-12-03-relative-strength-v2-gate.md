# Relative strength v2: gate result (2026-12-03)

Research record, not investment advice. This is the result promised by the pre-registration
[`2026-12-03-relative-strength-v2-preregistration.md`](2026-12-03-relative-strength-v2-preregistration.md)
(merged in #114 before the run; code in #118). The grid, the gate and the portfolio were not
changed after the run.

**Result: FAIL (4 of 7 checks). `relative-strength-v2@2.0.0` is Rejected.**

## Run

- `GET /dev/strategies/relative-strength-v2/gate` on `main` at 573d110, dev profile, jobs off, local
  database, 2026-12-03 08:15 to 08:38 IST (1,398 s).
- Source UPSTOX, benchmark NIFTY, 2019-01-01 to 2026-12-02 (last completed session), out of sample
  from 2023-01-01. 1,535 candidate shares. Prices back-adjusted for confirmed splits and bonuses
  (ADR 0068).
- Portfolio: INR 10 lakh, 5 positions, 0.75% risk, Zerodha delivery costs, 5 bps slippage.
- 8 settings: `stopAtrMultiple` 2 or 3, holding limit 60 or 120, regime filter off or on.
- Setting chosen in sample: **`stopAtrMultiple=3, regimeFilter=1, hold=120`**. The pre-registered
  default for the drawdown check was `stopAtrMultiple=3, regimeFilter=0, hold=120`.

## Checks

| # | Check | Value | Threshold | Result |
|---|---|---|---|---|
| 1 | Out-of-sample trades | 70 | ≥ 100 | **fail** |
| 2 | Out-of-sample expectancy after costs | INR 3,844 per trade | > 0 | pass |
| 2 | Walk-forward expectancy after costs | INR 3,844 per trade | > 0 | pass |
| 3 | Out-of-sample profit factor | 1.34 | > 1.2 | pass |
| 4 | Settings beating Nifty out of sample, after costs | 0 of 8 | more than half | **fail** |
| 5 | Expectancy without the 5 best trades | -INR 3,897 per trade | > 0 | **fail** |
| 6 | Max drawdown at the default setting, out of sample | -23.6% | ≥ -25% | pass |

Out of sample, chosen setting: 70 closed trades, 21 winners (30%), net +INR 2.69 lakh.

## What the trades show (chosen setting, out of sample)

| Exit | Trades | Winners | Net (INR) |
|---|---|---|---|
| Holding limit (120 sessions) | 24 | 21 | +10.51 lakh |
| Stop | 33 | 0 | -5.25 lakh |
| Gap through the stop | 13 | 0 | -2.57 lakh |

| Held | Trades | Winners | Net (INR) |
|---|---|---|---|
| 0 to 3 sessions | 6 | 0 | -1.01 lakh |
| 4 to 7 sessions | 12 | 0 | -2.16 lakh |
| 8 to 15 sessions | 4 | 0 | -0.65 lakh |
| 16+ sessions | 48 | 21 | +6.51 lakh |

- **The result rests on a few trades.** The 5 best trades are 49% of the winners' profit, and
  without them expectancy is negative (check 5). The best trades were held the full 120 sessions
  and gained 6 to 9 R.
- **Gaps hurt.** 13 of 46 stop exits (28%) gapped through the stop. The share was similar for the
  screen (64 of 193 stop exits, B-052).
- **Regime.** 62 of 70 trades were signalled with Nifty above its 200-day average (expectancy
  +INR 6,031); the 8 below lost (expectancy -INR 13,102).
- **Fewer trades, as predicted.** The pre-registration named check 1 as the likely failure at 120
  sessions with 5 positions. It failed, and the check stays as written.

Compared with v1 (gate 2026-12-03: 335 trades, expectancy -INR 802, profit factor 0.81, drawdown
-41.3% at defaults), the wider fixed stop and longer hold turned expectancy positive and cut the
drawdown. They did not make the strategy beat Nifty in any setting, and the edge is not robust to
removing a handful of trades.

## Exit-policy counterfactuals (information only)

The gate report replays the chosen setting's signals under other exits. Because the out-of-sample
window has now been looked at again, these numbers **must not** be used to choose a v3 (the
pre-registration's rule).

| Policy | Closed trades | Win rate | Expectancy (INR) | Profit factor | Max drawdown |
|---|---|---|---|---|---|
| v2 plan (fixed ATR stop, hold) | 72 | 33% | 3,251 | 1.52 | -12.7% |
| plus 3 x ATR trailing after +1R | 137 | 39% | -1,299 | 0.70 | -24.2% |
| initial stop, exit after 5 sessions | 669 | 42% | -322 | 0.83 | -28.2% |

The counterfactual engine counts 72 trades for the original plan, against 70 in the gate's own
simulation; the two use different position bookkeeping, so the figures are not identical.

## Observations for follow-up (not part of the verdict)

- **Walk-forward equals out of sample.** Check 2's walk-forward line repeats the out-of-sample
  figures exactly (70 trades, INR 3,844). Whether the walk-forward
  runner is really selecting per year should be checked before the next gate run relies on it.
- **The same share can be held twice.** The best-trades list has one share entered on two
  consecutive signals two sessions apart, both held to the limit. Whether the plan simulator should
  allow a second position in a share already held is not decided anywhere; paper trading should
  not inherit it silently.

## Decision (from the pre-registration)

- v2 is **Rejected**. v1 stays Rejected and unchanged.
- No v3 that tunes the exits again on this window. Another exit idea needs data the gate has not
  seen, which means forward paper trading (MVP slice 3, ADR 0069).
- No strategy has passed the gate yet. Paper account 1 keeps running the `relative-strength-leaders`
  screen as before.

## Caveats

- Survivorship bias: delisted shares are missing, which flatters every result.
- One history, 2019 to 2026, with a strong 2023 and 2024 for smaller shares.
- Dividends are not adjusted; other gaps over 40% are screened out, not corrected.
- Daily bars: intraday order is unknown, and a bar touching both stop and target counts as the stop.
- Only the top 15 signals per session are kept.
