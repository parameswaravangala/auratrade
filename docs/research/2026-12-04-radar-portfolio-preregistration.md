# Pre-registration: Radar portfolio backtest (2026-12-04)

- Status: **Draft for owner approval.** The backtest runs only after this file is merged to
  `main`. The merge commit is the timestamp that shows the rules came before the result.
- Entry source: `discovery-radar` (ADR 0083), the stored discovery ranking (ADR 0067, 0071)
  replayed day by day.
- Research record, not investment advice.

## Question

Would an account buying the Radar's best-ranked shares have beaten Nifty 50 after costs, with the
same trading rules as the paper accounts? `auto-swing-1` is about to follow the Radar (owner
decision 2026-12-04), and the Radar has no portfolio evidence.

## What we already know (stated before the run)

- **The tag backtest** (2026-12-02, ADR 0067), 2019-01-01 to 2026-08-31, used fixed holding
  periods and no portfolio. Only pullback-continuation beat the all-eligible control, and only by
  a small margin. The other tags, including breakout and the 52-week high, did not. This covered
  the out-of-sample window below, so that window has been looked at for the tags. It has not been
  looked at for a Radar portfolio.
- **The weights and thresholds** (minimum score 60, the leader fraction of 10%) were set in
  December 2026, after that history existed. They may suit recent markets.
- **The comparison.** The `relative-strength-leaders` screen with the same rules made about 21%
  CAGR against 11.5% for Nifty, 2019 to 2026, with a -59% drawdown (ADR 0022). In the sweep, 13 of
  18 settings beat Nifty out of sample (ADR 0023).
- **The live lists.** On 2026-12-03 the Radar's top 10 and the screen's top 10 shared one share.

## Rules (not changed after the run)

**Selection: the live Radar, day by day, with no look-ahead.**

- On each session, every share passing the screener guards is scored by `DiscoveryScorer`:
  - the guards are stale data, short history, illiquid (under INR 1 crore) and a possible
    corporate action;
  - the scorer sees the share's last 253 sessions up to that close, and Nifty 50.
- The relative-strength leadership tag goes to the top 10% of scored shares by 60-session
  relative strength, among those with a positive value. This is the live rule.
- A share qualifies with a score of 60 or more and at least one tag.
- Qualifying shares are ranked by score, best first. The best 30 per session are candidates
  (3 x positions, the convention of the screen backtests).

**Trading.** Entry is at the next open. Stops, gaps and sizing come from `PortfolioSimulator`,
unchanged.

**Default setting, which matches `auto-swing-1`:**

- INR 10 lakh, 10 positions;
- 1% risk per trade, 20% maximum position;
- stop 3 x ATR(14), holding limit 120 sessions;
- regime filter on;
- 5 bps slippage, Zerodha delivery costs.

**Data.**

- Source UPSTOX, benchmark NIFTY.
- Prices back-adjusted for confirmed splits and bonuses (ADR 0068).
- 2019-01-01 to the last completed session on the run day.
- In sample before 2023-01-01; out of sample from 2023-01-01.

**Sweep.** The standing 18 settings (ADR 0023): stop 1.5, 2 or 3 x ATR; hold 20, 60 or 120;
regime off or on. Each is run in sample and out of sample.

## Pass checks (all must pass)

| # | Check | Threshold |
|---|---|---|
| 1 | Out-of-sample trades, default setting | at least 100 |
| 2 | Out-of-sample CAGR after costs, default setting | above Nifty's CAGR in the same window |
| 3 | Out-of-sample profit factor, default setting | above 1.2 |
| 4 | Sweep settings beating Nifty out of sample | more than half (at least 10 of 18) |
| 5 | Out-of-sample expectancy without the 5 best trades, default setting | above 0 |
| 6 | Out-of-sample maximum drawdown, default setting | no deeper than -25% |

Check 5 = (end equity − start equity − net P&L of the 5 best trades) / (trades − 5). Positions
still open at the end count as trades closed at the last close.

**Control.** The same runs for `relative-strength-leaders`, reported next to the Radar's. The
control is not a check; it gives the comparison with the paper account 1 rules.

## How the result is used

- **Pass.** Evidence that the Radar is a reasonable entry source for `auto-swing-1`. It is still not
  an approval: the paper go-live criteria decide (ADR 0024).
- **Fail** on any check. `auto-swing-1` may still follow the Radar as a forward test, if the owner
  decides so, but it is recorded as unsupported by the backtest. No reweighting of the Radar is
  tuned on this window. Another weighting needs an untouched period, which means paper trading.
- Either way, a research note records the full reports next to this file.

## Implementation (separate PR)

- `selection.RadarReplay`: the Radar as a replayable screen. It scores every eligible share and
  keeps relative strength and the per-share tags. Its day-level selection is the rule above, the
  same code path as the live `rankAll` and `qualify`.
- `PortfolioSimulationService` accepts `discovery-radar` next to the screens. The portfolio
  endpoint and the sweep then work unchanged.
- Unit tests for the day-level selection: leader cutoff, qualification, order, keep.

## Caveats

- **Survivorship.** Delisted shares are missing. That flatters every result, for the Radar and
  the screen alike.
- **The NIFTY 500 can't be tested honestly for the past.** Only today's members are stored, so the
  run uses all shares. A NIFTY 500-only run would be reported only as a labelled extra.
- **One history,** 2019 to 2026, with strong 2023 and 2024 years for smaller shares.
- **Dividends** are not adjusted.
- **Candidates.** The backtest keeps 30 candidates per session, as the screen backtests do. The
  paper account takes the top 10 only.
