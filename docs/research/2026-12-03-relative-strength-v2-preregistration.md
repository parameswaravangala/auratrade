# Pre-registration: relative strength v2 (2026-12-03)

- Status: **Approved by the owner 2026-12-03.** The gate for v2 runs only after this file is merged to
  `main`; the merge commit is the timestamp that shows the rules came before the result.
- Strategy: `relative-strength-v2@2.0.0` (new code id; v1 `relative-strength@1.1.0` stays
  Rejected and unchanged).
- Research record, not investment advice.

## Why a new version

v1 failed its gate (2026-12-03, `docs/research/2026-12-03-relative-strength-screen-vs-strategy.md`):
expectancy -INR 802 per trade out of sample, 0 of 8 settings beat Nifty. The comparison with the
`relative-strength-leaders` screen pointed at the exits, not the selection: a stop at the day's low
or last swing low sat inside daily noise, and the 20-session limit cut off the trades that were
working.

Hypothesis: the v1 selection has an edge over Nifty when trades get a volatility-scaled stop and
time to work. v2 changes the exits only, so a different result can be attributed to them.

## What we already know (stated before the run)

The out-of-sample window (2023-01-01 onwards) is **no longer unseen** for exit choices. Before
writing this, we saw:

- the v1 gate's out-of-sample trades by holding period and exit reason;
- the screen sweep's out-of-sample results for 1.5/2/3 x ATR and 20/60/120 sessions;
- the screen with the gate's portfolio (5 positions, 0.75% risk) out of sample: 3 x ATR, 120
  sessions, regime on made 13.16% CAGR but only **58 trades**.

The v2 choices below use the in-sample evidence (2019 to 2022) and the spec. On in-sample data
alone, the screen sweep's best setting was 3 x ATR, 120 sessions, no regime filter (Sharpe 0.87).
Because the out-of-sample window has been looked at, a v2 pass cannot be taken as validation on its
own; see "How the result is used".

## Rules

Selection and entry are **identical to v1** (ADR 0046):

- one-month and three-month return ahead of Nifty 50 (same dates);
- close above the 20-, 50- and 200-day EMAs;
- higher highs and higher lows (swing strength 2);
- sector rule reported as unknown, not required (plan decision D6);
- buy-stop 0.1% above the signal day's high, valid 3 sessions, no fill more than 2% above the
  trigger;
- optional NIFTY 50 regime filter (ADR 0048).

Exits, **changed**:

| | v1 | v2 |
|---|---|---|
| Initial stop | Lower of the day's low and the last swing low, less 0.5% | Trigger less `stopAtrMultiple` x ATR(14), fixed on the signal day |
| Widest stop allowed | 10% of the trigger | 15% of the trigger (an ATR stop already scales with volatility; the cap only bounds gap risk) |
| Target | Half at 2R | None |
| Trailing stop | `trailAtrMultiple` x ATR(14) after 1R | None; the initial stop stays put |
| Holding limit | 15 or 20 sessions | 60 or 120 sessions |

The v2 exit is the screen's exit (fixed ATR stop plus holding limit) on the strategy's
selection and entry, so v1, v2 and the screen can be compared one change at a time.

## Gate

Unchanged: ADR 0042 and ADR 0045, all seven checks, the same thresholds.

- Data: source UPSTOX, benchmark NIFTY, 2019-01-01 to the last completed session on the run day,
  prices back-adjusted for confirmed splits and bonuses (ADR 0068).
- Portfolio for every setting: INR 10 lakh, 5 positions, 0.75% risk per trade, Zerodha delivery
  costs, 5 bps slippage.
- Setting chosen on trades closed before 2023-01-01; judged once from 2023-01-01; walk-forward by
  year.

Grid, 8 settings (declared here; not changed after the run):

| Parameter | Values |
|---|---|
| `stopAtrMultiple` | 2, 3 |
| holding limit | 60, 120 |
| `regimeFilter` | 0, 1 |

Default (the drawdown check's setting): `stopAtrMultiple=3, regimeFilter=0, hold=120`, the
in-sample best of the screen sweep.

**Known risk, stated in advance:** long holds with 5 positions make fewer trades. Check 1 (at least
100 out-of-sample trades) may fail, especially at 120 sessions. The check is not relaxed. If v2
fails on check 1 alone it is reported as a fail, with the trade count.

## How the result is used

- **Fail** (any check): v2 is Rejected. No v3 that tunes the exits again on this window; another
  exit idea needs a new, untouched period, which means paper trading.
- **Pass**: v2 is **not** approved for the combined score. It becomes eligible for its own paper
  account (ADR 0063, and ADR 0069 once accepted), and paper trading from the account's start date
  is the honest test. Approval follows only from the paper go-live criteria (ADR 0024).
- Either way, a research note records the full gate report next to this file.

## Implementation (separate PR, after this is merged)

- `strategy.builtin.RelativeStrengthV2`, id `relative-strength-v2`, sharing v1's selection code;
  parameters `stopAtrMultiple` (1.5 to 4, default 3), `maxStopDistance` (default 0.15),
  `maxHold` (5 to 120, default 120), `regimeFilter`, and v1's entry parameters.
- `GateGrids`: the grid and default above.
- `GateRunService` labels every version `1.1.0` today; v2 must carry `2.0.0`.
- Tests for the stop, the absence of targets and trailing, and the schema limits. v1's code and
  results stay as they are.

## Caveats

- Survivorship bias: delisted shares are missing, which flatters every result.
- One history, 2019 to 2026, with a strong 2023 and 2024 for smaller shares.
- Dividends are not adjusted.
