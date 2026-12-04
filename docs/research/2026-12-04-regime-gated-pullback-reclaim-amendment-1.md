# RGPR v1 pre-registration, amendment 1: definitions and validation protocol (2026-12-04)

- Amends: `docs/research/2026-12-04-regime-gated-pullback-reclaim-preregistration.md` (PR #149).
- Status: **Owner decisions accepted 2026-12-04 (section 7).** No RGPR code may run on history
  until this file is merged to `main`. The merge commit is the timestamp that shows these definitions came before any result.
- Written before any RGPR code exists and before any RGPR result has been seen.
- Research record, not investment advice.

## 0. What this amendment does and does not do

The pre-registration leaves some rules open to more than one reading. Two readers could build two
different strategies from it. This amendment picks one reading for each open point, so the code
can be checked against a single text.

It does **not** change any threshold, the exit model, the risk limits, the experiment plan or the
acceptance criteria in sections 4 to 11 of the pre-registration. Where a choice below is a new
number the pre-registration did not give, it is marked **Owner decision**. The owner accepted
all five as proposed on 2026-12-04 (section 7).

Any rule change after this amendment is merged is a new version (`1.1.0` or a new id). It needs its
own pre-registration and is judged only on data after that version is frozen.

## 1. Notation

- `t` is the signal session: a completed NSE trading session whose close is known. Sessions come
  from `TradingCalendar`; indices count trading sessions, not calendar days.
- `O, H, L, C, V` are the open, high, low, close and volume of a session.
- `t-k` is the session `k` trading sessions before `t`. `N` is the NIFTY 50 close.
- Share prices are read through `CandleSeriesReader` with ACTIVE split and bonus factors applied
  (ADR 0068). Dividends are not adjusted.
- Indicators are the existing `indicators.Indicators` functions on BigDecimal:
  `SMA(n)`, `EMA(n)` (seeded with the SMA of the first `n` values, smoothing `2/(n+1)`),
  `RSI(14)` and `ATR(14)` (both Wilder-smoothed). `X_t` means the indicator computed from bars up to
  and including `t`.
- "Missing" means a value cannot be computed. A condition on a missing value is UNKNOWN, and
  UNKNOWN never passes (fail closed).

## 2. Open points and their resolution

### 2.1 Fixed history window (pre-registration §3, §5)

EMA values depend on how much history they are fed, so the window must be fixed.

- Every share evaluation uses exactly the **550** sessions ending at `t`. A share with fewer is
  SHORT_HISTORY.
- The NIFTY 50 window is also the 550 sessions ending at `t`.
- Why 550: the 2-year volatility rank needs 504 + 20 index sessions (§2.4). For EMA200, the
  starting SMA then carries about 3% of the weight (`(199/201)^350`).
- Consequence: daily bars start on 2018-01-01, so the first possible signal is roughly in
  April 2020. The runner computes the exact date and reports it. 2018 and 2019 only warm up the
  indicators.

### 2.2 Stock trend (pre-registration §5.A)

1. `C_t > EMA200_t`.
2. `EMA50_t > EMA200_t`.
3. "EMA20 not falling over the latest 3 completed sessions" means `EMA20_t >= EMA20_{t-3}`, a net
   change over three steps. *Alternative not chosen:* each daily step `>= 0`.
4. Relative return: `(C_t / C_{t-20} - 1) - (N_t / N_{t-20} - 1) > 0`.

### 2.3 Controlled pullback (pre-registration §5.B)

- **The high.** `Hc` is the highest close over `t-20 .. t-1`, and `h` is the latest session with
  that close.
- **"Pullback during the prior 3–7 sessions".** The pullback length is `Lp = (t-1) - h`, the number
  of completed sessions after the high and before the signal session. It must satisfy `3 <= Lp <= 7`,
  so the high falls between `t-8` and `t-4`.
- **Depth.** `D = Hc - min(C over h+1 .. t-1)`, measured in `ATR14_t`. The rule is
  `0.5 <= D / ATR14_t <= 1.5`.
- **Not below EMA50.** `C_t >= EMA50_t`.
- **Swing-low breach.** `S = min(L over h-5 .. h-1)`, the lowest low of the five sessions before
  the high. `P = min(L over h+1 .. t)`, the pullback's lowest low, including the signal session.
  The rule is `P >= S - 0.25 x ATR14_t`.

### 2.4 Market regime (pre-registration §4)

1. `N_t > SMA200(N)_t`.
2. `EMA50(N)_t > SMA200(N)_t`.
3. Realized volatility:
   - `r_i = N_i / N_{i-1} - 1` (simple returns, so the arithmetic stays in BigDecimal).
   - `v_t` is the sample variance (divisor 19) of `r` over `t-19 .. t`. Ranking on variance gives
     the same order as ranking on standard deviation, so no square root is needed.
   - **"Top decile".** `v_t` is in the top decile when at least 90% of the 504 observations
     `v_{t-503} .. v_t` are strictly below it. The gate is then shut.
   - With fewer than 504 observations, the condition is UNKNOWN and no entries are made.

The regime decides only new entries. Open positions keep their exits (pre-registration §4).

### 2.5 Demand confirmation (pre-registration §5.C)

1. `C_t > C_{t-1}`.
2. **Close location** `(C_t - L_t) / (H_t - L_t) >= 0.70`. A zero-range session (`H_t = L_t`)
   fails. It does not count as missing and does not pass.
3. **Volume** `V_t >= 1.1 x mean(V over t-20 .. t-1)`. If any of those 21 volumes is missing, or
   the mean is zero, the condition is UNKNOWN.
4. `40 <= RSI14_t <= 60`, inclusive.
5. **Abnormal one-session move.** The existing screener guard already drops any share with a
   one-day move over 40% in the window (POSSIBLE_CORPORATE_ACTION). On top of that, the signal is
   rejected when `|C_t / C_{t-1} - 1| > 3 x ATR14_{t-1} / C_{t-1}`.
   **Owner decision (accepted 2026-12-04):** the 3 x ATR rule, in addition to the 40% guard.
6. **Unresolved corporate action.**
   - The signal is rejected when a `price_adjustment` row with status PENDING, UNCONFIRMED or
     UNMATCHED has its ex-date inside the 550-session window.
   - Trades whose holding period later contains such a date are flagged `CA_IN_HOLD`. They stay in
     the primary result: removing them would use future knowledge. They are also reported
     separately and excluded in a sensitivity run.

The existing screener guards also apply: STALE, SHORT_HISTORY (550 sessions) and ILLIQUID (20-day
average close x volume under INR 1 crore).

### 2.6 Entry (pre-registration §6)

- Trigger `T = H_t x 1.001`. Chase limit `M = H_t x 1.0075`.
- The order is valid on `t+1` only. If `O_{t+1} >= T`, the fill is at `O_{t+1}`. Otherwise, if
  `H_{t+1} >= T`, the fill is at `T`. Otherwise there is no fill and the order is cancelled.
- A fill price above `M` is rejected (CHASE). That covers both a gap open above `M` and a trigger
  above `M`.
- Slippage is then applied against the account on the fill price.
- No bar for the share on `t+1` (a stale share or missing data) means no fill.

### 2.7 Exits (pre-registration §7)

- **Stop and target from the actual fill.** Let `F` be the fill before slippage. The stop is
  `F - k x ATR14_t` (with `k = 1.0` in v1), and `R = k x ATR14_t`. The target is `F + 0.75 x R`.
  Both are fixed at entry.
  - This differs from today's `PlanExecutor`, which anchors to the trigger. The code will add this
    as an option that the existing strategies do not use.
- **Order within a session.**
  1. An early invalidation flagged at the previous close exits at the open.
  2. An open at or below the stop exits at the open (STOP_GAP).
  3. An open at or above the target exits at the open (TARGET_GAP).
  4. A low at or below the stop exits at the stop.
  5. A high at or above the target exits at the target.

  Stop before target: a session that touches both counts as a stop. On the entry session, the stop
  can trigger. A target touch also counts there, because price must pass the trigger before
  reaching a higher target.
- **Early invalidation.** Two consecutive closes below `EMA20`, counted from the entry session's
  close onwards, exit at the next available open. `EMA20` on each close uses the share's bars up to
  that close.
- **Time exit.** The entry session is session 0. If still open, the position exits at the close of
  session 15 (`held >= 15`, the existing `PlanExecutor` convention). That is up to 16 bars
  including the entry bar.
- **Missing bar while holding.** The exit waits for the next available bar and fills at its open,
  with slippage. Such delays are counted in the report.

### 2.8 Sizing and portfolio limits (pre-registration §8)

- **Sizing.** Equity `E` is the portfolio value at the close of `t`, marked to market. Quantities
  are set when the order is placed, at the close of `t`.
  - Risk quantity is `floor(0.0025 x E / (k x ATR14_t))`.
  - Capital-cap quantity is `floor(c x E / M)`, using the chase limit `M` as the worst-case price.
  - The order is for the smaller of the two, further reduced until cash covers the value and the
    buy costs. A quantity of 0 is rejected (SIZE_ZERO).
- **Per-position cap `c`.** **Owner decision (accepted 2026-12-04):** `c = 0.10` (the 50% gross cap spread over
  5 positions). The pre-registration names a "capital-cap quantity" but gives no number.
- **Aggregate open risk.** Each open position's risk is `qty x R`, fixed at entry. The stop never
  moves in v1. A new position must keep the total at or below `0.0125 x E`.
- **Gross deployed capital.** The open positions' value at the close of `t`, plus the new order at
  `M`, must be at or below `0.50 x E`.
- **One position per instrument.** A signal for a share that is already held or already has a
  working order is rejected (DUPLICATE).
- **More signals than room.** Signals for `t+1` are taken in order of the relative return in
  §2.2.4 (highest first), with ties broken by instrument id. There is no per-session cap on how many
  signals are recorded; only the limits above decide admission.
- **Loss halts.**
  - Daily: if `E_d / E_{d-1} - 1 <= -1.5%` at the close of session `d`, no new entry fills on
    `d+1` (its orders are cancelled, reason HALT_DAILY).
  - Weekly: if `E_d / E_w - 1 <= -3%`, where `E_w` is the equity at the last close of the previous
    week, no new entries fill for the rest of that week (HALT_WEEKLY). Weeks are ISO weeks in
    Asia/Kolkata.
  - **Reset rule:** a daily halt lasts one session; a weekly halt ends at the first session of the
    next week. Open positions keep their exits during a halt.

### 2.9 Costs and the primary configuration (pre-registration §6, §9 stage 4)

- Costs: the existing `CostModel`, which holds Zerodha's published delivery charges read
  2026-11-26. The report states that read date.
- **Primary configuration** (the one every decision is about): v1 defaults, Zerodha costs,
  **10 bps slippage per side**, regime gate on.
  - **Owner decision (accepted 2026-12-04):** 10 bps, not the gate's usual 5 bps, because a 0.75R target
    leaves little room for costs. Zero-cost runs are diagnostics only and are never the headline.
- **"Conservative gap-through-stop".** Experiment D run 6 charges an extra **25 bps** on every exit
  at an open below the stop (STOP_GAP) and on every invalidation exit at an open below the entry.
  **Owner decision (accepted 2026-12-04):** 25 bps.

## 3. Experiments (pre-registration §9), made exact

The entry is frozen as the full v1 hypothesis now, before any result. The ablations and the exit
grid are diagnostics. No result from them changes v1; a better cell can only become a new version
under a new pre-registration.

### A. Entry ablations

The regime gate, guards, entry, exits and portfolio are the same in all four. Each layer is added
to the one before:

1. **A1:** trend (§2.2, conditions 1–3).
2. **A2:** A1 plus relative return (§2.2.4).
3. **A3:** A2 plus pullback (§2.3).
4. **A4:** A3 plus demand confirmation (§2.5), which is v1.

The pre-registration's literal "3. Trend + pullback" could be read without the relative-strength
condition. The nested order is chosen so that each step measures exactly one added layer.
**Owner decision (accepted 2026-12-04):** the nested order only. The literal reading is not run
as a fifth configuration.

### B. Exit grid

All 12 cells, with A4 entries: target 0.50, 0.75 or 1.00 R; stop 1.00 or 1.25 ATR; time exit 10
or 15 sessions. Every cell is reported. The v1 cell (0.75 R, 1.00 ATR, 15 sessions) stays the
primary configuration whatever the grid shows.

### C. Market regimes

- Each trade is labelled at its signal close with the existing `strategy.MarketRegime`
  classification (BULLISH, SIDEWAYS, BEARISH, from NIFTY 50 closes).
- Volatility is "high" when `v_t` is at or above the median of its 504 trailing observations
  (§2.4). This label is separate from the top-decile gate.
- Buckets:
  - bull / low volatility;
  - bull / high volatility;
  - sideways (either volatility);
  - bear (either volatility; the bear / low-volatility count is shown inside it).
- With the gate on, few or no trades are expected in the bear buckets. A second run with the gate
  off fills them. That run is labelled a diagnostic and is never a candidate.

### D. Execution sensitivity

On the primary entry and exit:

1. Zero cost and zero slippage (diagnostic).
2. Zerodha costs, zero slippage.
3. Zerodha costs, 5 bps per side.
4. Zerodha costs, 10 bps per side (this is the primary configuration).
5. Zerodha costs, 20 bps per side.
6. Run 4 plus the conservative gap charge in §2.9.

## 4. Validation protocol (pre-registration §10), made exact

### 4.1 Status of the history

Everything from 2018-01-01 to the last completed session on the run day is **exploratory**. It is
also **survivorship-biased**:

- only currently listed shares are present, and delisted shares are missing;
- the universe is the eligible EQ shares the repository holds, not the historical NIFTY 500;
- related strategies have already been studied on the same period.

Every report states this on its first page.

### 4.2 Walk-forward

- The folds are expanding windows. The test years are 2021, 2022, 2023, 2024, 2025 and 2026 up to
  the run day; each training set is all data before its test year.
- v1 has no fitted parameters, so for v1 the folds are simply results year by year out of sample.
- To measure selection bias, each fold also picks the best exit-grid cell on its training data,
  using a fixed rule: the highest net expectancy in R among cells with at least 30 trades. That
  cell is then scored on the test year. The stitched test-year results of this "pick the best"
  procedure are reported next to fixed v1.

### 4.3 Purge and embargo

- A trade can last at most 17 sessions from signal to exit (1 entry session plus 16 bars).
- Training trades whose signal-to-exit span overlaps a test fold are dropped (purge).
- Training trades with a signal in the 20 sessions before a test fold starts are also dropped
  (embargo).

### 4.4 Statistics (code computes; formulas checked against their papers before coding)

- **Win:** a trade with net P&L above zero after all costs. A net P&L of exactly zero counts as a
  loss.
- **Win rate interval:** Wilson score interval at 95%, `z = 1.96`.
- **Profit factor:** the sum of net winning P&L divided by the absolute sum of net losing P&L.
- **Expectancy:** mean net P&L per trade in INR, and mean net R.
- **Sharpe and Sortino:** on daily portfolio returns, risk-free rate 0. They are annualized with
  the mean number of trading sessions per year in the sample, from the calendar. Sortino uses
  downside deviation below 0.
- **Probabilistic and Deflated Sharpe Ratio:** Bailey and López de Prado (2014), "The Deflated
  Sharpe Ratio".
  - The number of trials is every registered RGPR configuration (§5), including failures.
  - The Sharpe variance across trials comes from those same rows.
  - The formula is verified against the paper and tested on a worked example before it is used.
- **Multiple testing:** the primary configuration is the one pre-registered decision, so it needs
  no correction. A claim about any other configuration (ablation, grid cell, cost variant) uses a
  Holm–Bonferroni correction across all registered trials. The p-values come from a one-sided test
  that mean net R is above zero.
  - Overlapping trades make that test approximate, and the report says so.

### 4.5 Exploratory rejection rule (rejection only, never promotion)

If the primary configuration on the history has net expectancy at or below zero, or a profit factor
below 1.0, the recommendation is **REJECT** and no forward test is started. A pass on this rule
proves nothing; the acceptance criteria apply only to forward data (pre-registration §11).

### 4.6 Baselines (pre-registration §10.7)

All baselines use the same dates, the same `CostModel` and the same slippage:

- **Cash:** 0% return.
- **NIFTY 50 buy and hold:** price index only. Dividends are not included, and the report says so.
- **The `relative-strength-leaders` screen:**
  - its own entry and exits (ADR 0022: entry at the next open, 3 x ATR stop, 120-session hold);
  - RGPR's portfolio limits from §2.8 (5 positions, 0.25% risk, caps, halts).

### 4.7 Forward validation

- **Freeze.** The spec, this amendment and the code are frozen at a tagged commit. The report
  records the commit SHA.
- **Shadow account.** The forward test is a shadow account (ADR 0074) bound to
  `regime-gated-pullback-reclaim@1.0.0`, starting the next trading session after the freeze. It
  never places orders and is never approval by itself.
  - It needs RGPR's own portfolio limits (§2.8), which the shadow job does not have today (it uses
    the gate's portfolio).
- **Forward universe.** NIFTY 500 membership as of each signal date.
  - **Blocker:** `index_constituent` holds only the current snapshot, and each load deletes the
    previous one (`InstrumentRepository`). Membership history must be stored, append-only, before
    the forward test starts.
  - The NIFTY 500 file's source (an NSE archive URL, `Nifty500ConstituentFeed`) is not in
    `docs/research/data-source-register.md`. Its terms of use must be reviewed and recorded before
    the forward test depends on it.
  - If no snapshot is at most 7 calendar days old on a signal date, no entries are made that day.
- **Sample size.** With at most 5 positions, holds of up to 15 sessions and a regime gate, fewer
  than 150 trades a year are likely (an estimate, not measured). Reaching 200 closed trades may
  take more than a year. The threshold is not lowered. Until it is reached, the status is
  INSUFFICIENT EVIDENCE.

## 5. Experiment registry

Every run is recorded before its result is read, including failed and cancelled runs. This needs a
new forward-only Flyway migration (the next free number on `main`).

- **`research_run`** (one row per run, never updated after it finishes, never deleted):
  - id; strategy id and version; experiment (`A1` .. `A4`, `B-<cell>`, `C`, `D1` .. `D6`, `WF`,
    `FORWARD`);
  - the full parameters, portfolio settings and cost settings as JSON;
  - data range;
  - a data snapshot: source, last candle date, daily candle count, latest `ingested_at` and
    `price_adjustment` counts by status;
  - the git commit, and whether the build was dirty;
  - start and finish times, status, metrics as JSON, and the number of signals rejected by each
    first failing condition.
- **`research_signal`** (one row per signal that passed the strategy conditions):
  - the feature values that decided it;
  - its fate: FILLED, NOT_TRIGGERED, CHASE, DUPLICATE, SLOTS, OPEN_RISK_CAP, GROSS_CAP,
    HALT_DAILY, HALT_WEEKLY, SIZE_ZERO or NO_BAR;
  - for a fill, the trade-ledger fields: fill, stop,
    target, exit date, price and reason, quantity, gross P&L, costs, slippage, net P&L, R, sessions
    held, MAE, MFE and `CA_IN_HOLD`.
- Strategy-level rejections (about 4 million evaluations for the full history) are stored only as
  counts. A dev endpoint explains any single share and session in full on demand.
- **Build stamp.** The build does not stamp the git commit today: there is no git-commit-id or
  build-info setup in `pom.xml`. Adding one is part of the implementation. A `FORWARD` or final run
  is refused from a dirty build.

## 6. Not changed

- The acceptance criteria (pre-registration §11), the 200-trade minimum, the 70% win-rate target
  and the 10% drawdown limit.
- No real-money path. RGPR stays out of the daily selection registry until it is approved, so it
  does not appear in the Stock scanner, Stock detail or strategy health.

## 7. Owner decisions (accepted 2026-12-04)

The owner accepted all five as proposed:

1. Abnormal move: reject a signal whose signal-session move is above 3 x ATR14 of the previous
   session, in addition to the existing 40% guard (§2.5.5).
2. Per-position capital cap `c = 0.10` (§2.8).
3. Primary slippage of 10 bps per side (§2.9).
4. An extra 25 bps for the conservative gap run, Experiment D run 6 (§2.9).
5. Nested ablation order A1 to A4 only; the literal reading is not run (§3.A).

All other choices above are interpretations of the pre-registration's text. After merge, every
choice in this amendment is fixed for v1.
