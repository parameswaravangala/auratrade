# Multi-Strategy Intelligence Engine: repository findings and design proposal

- Status: **Proposal for review** (Issue #155). Documentation only. Nothing here is implemented,
  approved or scheduled until the product owner decides the questions in section 10.
- Date: 2026-12-04
- Author: Claude (architect role, per `CLAUDE.md`), for review by ChatGPT and decision by the owner
- Related: ADR 0005, 0020, 0023, 0024, 0038, 0042, 0044, 0045, 0047, 0048, 0049, 0051, 0053, 0054,
  0059, 0060, 0063, 0067, 0069, 0071, 0074, 0079, 0083, 0084; research
  `docs/research/2026-12-04-regime-gated-pullback-reclaim-preregistration.md` (RGPR v1, PR #149)

How to read this: section 1 is what exists, with exact paths. Section 0 is the short version,
including where I disagree with the issue. Sections 2 to 9 are the design. Section 10 lists the
decisions only the owner can make. A suggested ADR (0086) would be written only after those
decisions, so it records what was decided rather than what was proposed.

---

## 0. Summary, position and disagreements

**Main finding.** Most of the engine's *parts* already exist, but they are not joined and some
are duplicated. The `strategy` module (ADR 0038) already has the right core: a pure `Strategy`
interface, an immutable `StrategyVersion`, a `StrategyEvaluator` that fails closed, condition-level
explanations and a `TradePlan`. What is missing is everything *around* one evaluation: strategy
metadata (style, cadence, regime policy), stored runs and results, a published recommendation with
a lifecycle, one regime snapshot instead of four regime definitions, and an account-suitability
step between a recommendation and a paper order.

**Recommendation.** Evolve the existing `strategy` module and add one orchestration module
(`intelligence`) and one regime module (`regime`). Do not build a parallel engine. Keep screens,
the Radar and every existing screen and endpoint working unchanged.

**Where I disagree with, or narrow, the issue** (each also appears in section 10 for a decision):

| # | Issue says | My position | Why |
|---|---|---|---|
| D1 | Each strategy publishes its ranked top five | Store **every** evaluated result per run; "top five" is a read-time view (default 5, configurable) | Same lesson as ADR 0071: storing everything cost little and made "rank yesterday", any cut-off and later studies free. A stored top five can never be re-cut. |
| D2 | Probability or confidence with calibration | Ship the field as `probability: null`, `calibration: "UNCALIBRATED"` for every strategy now. Show the strategy version's **measured** hit rate and expectancy with sample size and Wilson interval instead | No strategy has passed its gate (`CLAUDE.md`, current state). There are no out-of-sample outcomes to calibrate against. Building calibration machinery now would produce numbers that look like probabilities and are not. |
| D3 | Swing and intraday strategies together | Swing first. Intraday joins the same contract later, in line with ADR 0084's slice order | Intraday has no backtest or gate evidence yet (ADR 0084 slice 5); its detectors live in `marketdata` and use approximate VWAP (ADR 0059, 0066). |
| D4 | One strategy interface for all styles | One **descriptor and recommendation contract** for all styles, but two evaluation interfaces: the existing daily `Strategy` and a new event-driven `IntradayStrategy` | A daily strategy is a pure function of a series. An intraday one keeps per-instrument state across minute events. Forcing both into `assess(Series, ...)` would either break the purity that the gate relies on or make intraday recompute the whole session each minute. |
| D5 | Strategy weightage view | Reuse `selection.ScoringProfile` (ADR 0047) for the consensus view, and keep its rule that only approved strategies count. Today that view is therefore empty | Changing the rule would let unvalidated strategies drive a "consensus" score. |
| D6 | (implicit) Build the engine now | Build only slices 1 to 6 (section 9), then stop for a review. Slices that create paper proposals from strategies wait until a strategy passes its gate | ADR 0069's implementation already waits on that (PROJECT_STATUS 2026-12-03). The early value of this work is reproducible research, not trading. |

**Risk I want reviewers to push on:** over-building. This is a solo project with no validated
strategy. Every slice below must be useful on its own (research, audit or UI) even if no strategy
ever passes.

---

## 1. Current-state architecture map

All paths are relative to the repository root. Java classes are under
`src/main/java/com/auratrade/`. Migrations are under `src/main/resources/db/migration/`.

### 1.1 What exists, by responsibility

| Responsibility | Exists today | Evidence |
|---|---|---|
| Strategy contract | `strategy.Strategy` (id, `version()`, name, description, `ParameterSchema`, `requires()`, `lookback()`, `assess()` returning conditions, quality 0–100, explanation, optional `TradePlan`) | `strategy/Strategy.java`, ADR 0038 |
| Strategy version | `strategy.StrategyVersion` (id + semver + validated `Parameters`, immutable, `ref()` = `id@version`). Not stored. | `strategy/StrategyVersion.java` |
| Shared evaluation rules | `strategy.StrategyEvaluator`: rejects look-ahead, NOT_EVALUATED on stale or short history, status from required conditions only, score 0 unless PASSED, PASSED must carry a plan | `strategy/StrategyEvaluator.java` |
| Result | `strategy.StrategyEvaluation` (ref, instrument, asOf, status, conditions, score, explanation, plan); `blockers()` | `strategy/StrategyEvaluation.java` |
| Trade plan | `strategy.TradePlan`: entry `BUY_STOP` or `NEXT_OPEN` with trigger, no-chase `maxPrice`, `validSessions`; stop and reason; targets in R; trailing (`None`, `Ema`, `Atr`); invalidation (`None`, `CloseBelow`); `maxHoldSessions` | `strategy/TradePlan.java` |
| Registry | `strategy.StrategyRegistry`, filled in `selection.SelectionConfig` with five built-ins: `MomentumBreakout`, `Pullback20Ema`, `RelativeStrength`, `High52wMomentum` (all `1.1.0`) and `RelativeStrengthV2` (`2.0.0`) | `selection/SelectionConfig.java`, `strategy/builtin/` |
| Data needs | `strategy.DataRequirement` (DAILY_CANDLES, BENCHMARK, SECTOR_MAPPING, SECTOR_INDEX, FUNDAMENTALS, RESULTS_CALENDAR) | `strategy/DataRequirement.java` |
| Plan execution | `strategy.PlanExecutor` (shared by backtest and, per ADR 0069, future paper) | `strategy/PlanExecutor.java`, ADR 0040 |
| Daily selection | `selection.StockSelectionService` evaluates every registered strategy at its default version, applies screener guards, ranks via `selection.Selection`; nothing stored. "Approved" strategies come from the property `auratrade.selection.approved-strategies` | `selection/StockSelectionService.java`, ADR 0044; `GET /dev/selection` (`api/SelectionDevController.java`) |
| Combined score | `selection.ScoringProfile` (STRICT, AUTO_NORMALIZED; only approved strategies count) | `selection/ScoringProfile.java`, ADR 0047 |
| Discovery (Radar) | `selection.DiscoveryScorer` (weighted technical factors, tags), `OpportunityDiscoveryService`, stored per session by job `discovery-ranking` into `discovery_run` / `discovery_ranking` (V23) | ADR 0049, 0067, 0071; `GET /dev/discovery`, `/dev/discovery/rank`, `POST /dev/discovery/rankings` (`api/DiscoveryDevController.java`) |
| Screens (legacy) | `screener.Screen`, `screener.Screens`, `ScreenerService` (three screens), `MoveWatchService` | ADR 0020, 0077; `GET /dev/screener/...` (`api/ScreenerDevController.java`) |
| Gate (validation) | `backtest.GateRunService` (replay via `StrategyReplay`, keep `KEEP_PER_DAY` = 15 signals per session, simulate on `PlanPortfolioSimulator`, judge with `GateEvaluator`), grids in `GateGrids`. Results stored only as `execution_job.result_json` (V12, TEXT) | ADR 0042, 0045, 0050; `GET /dev/strategies/{id}/gate` (`api/GateDevController.java`), `POST /dev/strategies/{id}/gate/jobs` (`api/ExecutionJobsDevController.java`) |
| Failure analysis | `backtest.StrategyFailureAnalyzer`, `ExitPolicyCounterfactualAnalyzer`, `SignalFeatures` | ADR 0052, 0055 |
| Approval lifecycle | `platform.lifecycle.StrategyLifecycleService`; tables `strategy_lifecycle` (APPROVED, PAPER_TRADING, PAUSED, RETIRED) and `strategy_lifecycle_event` (V13), account binding (V20) | ADR 0051 (Proposed), 0063 (Proposed); `/dev/strategies/{id}/lifecycle`, `/approve`, `/lifecycle/{id}/paper-deploy` (`api/StrategyLifecycleDevController.java`) |
| Strategy health | `overview.StrategyHealthService` reads the latest stored gate run per strategy from `execution_job` | ADR 0073; `GET /api/v1/strategies/health` (`api/StrategyHealthController.java`) |
| Forward evidence | Shadow accounts: `shadow.ShadowAccountService`, `ShadowPaperJob`, tables `shadow_account`, `shadow_trade`, `shadow_equity`, `shadow_drift`, `shadow_run` (V24); replayed by `GateRunService.forward` | ADR 0074; `/dev/shadow/accounts` (`api/ShadowAccountsDevController.java`) |
| Market regime | **Four** definitions (see 1.3) | `marketdata/MarketRegimeClassifier.java`, `strategy/MarketRegime.java`, `backtest/PortfolioSimulator.java` (`REGIME_AVERAGE` = 200), `overview/MarketOverviewCalculator.java` |
| Point-in-time context | `context.*ContextProvider` (sector, institutional, fundamental, news) over `market_context_observation` (V15) | ADR 0054 |
| Intraday signals | `marketdata.IntradaySignalEngine` emits `marketdata.IntradaySignal` (ORB, VWAP reclaim, failed breakout); persisted by `IntradayOpportunityService` into `intraday_opportunity` / `intraday_opportunity_transition` (V18) with DISCOVERED → QUALIFIED → CONFIRMED, INVALIDATED, EXPIRED | ADR 0059, 0060 (both Proposed); `/api/v1/opportunities/intraday` (`api/IntradayOpportunityDevController.java`) |
| Universe | `index_constituent` (V19, NIFTY 500 snapshot); `universe.ProxyUniverse` (ADR 0039) | ADR 0084 |
| Paper trading | `paperbroker.PaperTradingService`, `PaperTradingJob`; entries from a screen (`paper_account.screen`, V9) or the Radar (`paperbroker.RadarEntries`, name `discovery-radar`); versioned settings `paper_account_settings` (V32), lifecycle (V31), autonomy (V27), reset (V34); evidence `paper_signal_snapshot` (V14) | ADR 0024, 0053, 0079, 0083, 0085 |
| Decision screen | `paperbroker.DecisionBrief`, `DecisionBriefService` | `GET /api/v1/paper/accounts/{id}/decision-brief` |
| Audit, notifications | `platform.audit.AuditLog` over append-only `audit_event` (V30); `platform.notifications.Notifications` over `user_notification` (V29) | ADR 0037, 0079 |
| Jobs | `platform.jobs.JobRunner`, `ScheduledJob`, `job_run` / `job_lock` (V7); long runs `execution_job` (V12) | ADR 0017, 0050, 0080 |
| LLM explanations | `overview.GroundedCopilot`, `operations.OpsCopilot`, `llmgateway.NumberGrounding` | ADR 0073, 0082 |
| UI (V2) | `ui/src/features/v2/`: Intelligence Center, Opportunity Radar, Decision Desk, Data Health, Operations, Paper Trading, Accounts, Stock detail. Nav items marked SOON include "Strategy Studio", "Research Lab", "Scoring Profiles", "Alerts Center" (`ui/src/features/v2/V2Layout.tsx`) | ADR 0019 |
| UI (V1) | `ui/src/features/`: `strategy-lab`, `strategy-create`, `gates`, `scanner`, `playbooks`, `opportunities`, `backtest`, `paper` (routes `/strategy-lab`, `/strategy-create`, `/strategy-decisions`, `/gates`, `/scanner`, `/playbooks`) | |

### 1.2 What does not exist (checked, not assumed)

- No stored strategy versions, strategy runs or per-share strategy evaluations (ADR 0038: "Nothing
  is stored yet"; no such table in V1 to V34).
- No strategy metadata for style, timeframe, cadence, universe or regime policy on `Strategy`.
- No recommendation entity or revision history for daily strategies.
- No stored regime snapshot; every consumer recomputes from index closes.
- `paper_account` has no `engine` column and no trading style yet: ADR 0069 (engine `SCREEN` or
  `STRATEGY`) and ADR 0084 (style `SWING` or `INTRADAY`) are not built (no such column in V9 to
  V34).
- No link from `paper_order` to a strategy evaluation or recommendation; attribution is indirect
  (ADR 0069, context).
- No transactional outbox table (ADR 0032 says "built when first needed").
- Validation statistics required by RGPR are absent: a search of `src/main/java` finds no Wilson
  interval, deflated Sharpe, purged or embargoed split. `backtest.PlanPortfolioSimulator.Settings`
  has `maxPositions` but no aggregate open-risk cap, gross-exposure cap or daily/weekly loss halt.
- `TradePlan.Invalidation` has only `CloseBelow(level)`; there is no "N consecutive closes below a
  moving average". The stop is fixed relative to the trigger, not to the actual fill.

### 1.3 Duplicated concepts and coupling

1. **Four regime definitions.**
   - ADR 0023: benchmark close above its 200-session simple average, in
     `backtest.PortfolioSimulator.benchmarkAboveAverage` and paper settings (`regime_filter`).
   - ADR 0048: three-state EMA vote in `marketdata.MarketRegimeClassifier`, wrapped by
     `strategy.MarketRegime` (strategy parameter `regimeFilter`).
   - ADR 0070: the overview's regime plus six conditions in `overview.MarketOverviewCalculator`
     (reuses the classifier for the state, adds its own conditions).
   - RGPR v1 (proposed): NIFTY 50 above SMA200, EMA50 above SMA200, 20-session realised volatility
     not in its trailing two-year top decile. This is a fourth, different definition, and nothing
     computes the volatility part today.

   None is stored, none carries a methodology version, and a UI can show one regime while a
   strategy used another.
2. **Two "approved" sources.** `auratrade.selection.approved-strategies` (a property read by
   `StockSelectionService`) and the `strategy_lifecycle` table (ADR 0051). Nothing keeps them in
   step.
3. **Three entry-source concepts** with different score semantics: screens (`Screen`, a ranking
   number), the Radar (`DiscoveryScorer`, weighted 0–100, "ranks no better than chance" per
   PROJECT_STATUS 2026-12-02), strategies (quality 0–100 only when PASSED), plus intraday signals
   (`intraday_opportunity.score INT`). A common word "score" means four different things.
4. **Intraday strategy logic lives in `marketdata`.** `IntradaySignalEngine` decides setups inside
   the market-data module. Market data should observe, not judge.
5. **Approval lifecycle lives in `platform`** (`platform/lifecycle/StrategyLifecycleService.java`),
   the shared kernel, although it is a strategy concern.
6. **Mutable audit history.** `strategy_lifecycle_event` and `execution_job_event` are
   `ON DELETE CASCADE`; gate verdicts live in `execution_job.result_json` (TEXT) with no
   immutability. A gate result used for an approval can in principle be deleted.
7. **ArchUnit gaps.** `ArchitectureTest.platformDoesNotDependOnFeatureModules` does not list
   `strategy`, `selection`, `overview`, `shadow`, `operations`, `watchlist`, `context`,
   `universe`. Nothing forbids `strategy` depending on `selection` or `paperbroker` depending on
   `api`. New boundaries in this design need new rules.

### 1.4 Does a strategy interface, registry and immutable evaluation model fit?

Yes. It is already the architecture for daily strategies (ADR 0038). The fit problems are in what
is **missing** (storage, metadata, lifecycle states before approval, account suitability) and in
the **duplicates** above, not in the core. The modular monolith (ADR 0001, 0030) remains right:
volumes are small (about 3,600 shares, or 500 for NIFTY 500, per strategy per session), one
process, one database. No evidence justifies a service split or a message broker.

---

## 2. Proposed domain model and module boundaries

### 2.1 Modules

```
indicators (pure)          marketdata (candles, feed, calendar)
      ^                          ^
      |                          |
   regime  ----------------------+   pure methodologies + RegimeSnapshot store + job
      ^
      |
   strategy (pure)   Strategy, IntradayStrategy, StrategyDescriptor, evaluator, TradePlan
      ^
      |
   intelligence      runs, evaluations, recommendations, catalogue/config, jobs, read models
      ^
      |
   paperbroker       AccountSuitability (pure), eligibility decisions, proposals (existing orders)
      ^
      |
   api / ui
```

Rules (new ArchUnit tests in the slice that creates each module):

- `strategy` stays pure: no Spring, no persistence, no `intelligence`, `paperbroker`, `api`
  (extends the existing `strategiesAndIndicatorsDoNotDependOnConsumers`).
- `regime` methodologies are pure; its job and repository are in `regime` but `strategy` may only
  use `regime`'s value types.
- `intelligence` must not depend on `paperbroker`, `shadow` or `api`. Strategy intelligence never
  knows about accounts (issue section 3.1).
- `paperbroker` may read `intelligence` recommendations; it never writes them.
- Only `paperbroker` creates `paper_order` rows (unchanged).
- Later (separate slice, behaviour unchanged): move `IntradaySignalEngine` detection out of
  `marketdata` into an `IntradayStrategy` implementation, and `platform.lifecycle` into
  `intelligence`.

### 2.2 Entities

Value types are Java records. Money and prices `BigDecimal`; times `Instant` stored UTC, sessions
as IST `LocalDate` (`CLAUDE.md`).

| Entity | Purpose | Key fields | Mutability |
|---|---|---|---|
| `StrategyDescriptor` (code) | What a strategy is | `style` (SWING, INTRADAY), `timeframe` (DAY, MINUTE_1, ...), `cadence` (EOD, ON_CANDLE_CLOSE), `defaultUniverse` (ALL_EQ, NIFTY500), `requires` (existing `DataRequirement`), `regimePolicy`, `holdingHorizon` (min/max sessions or minutes), `direction` (LONG only for now) | Code; part of the version hash |
| `RegimePolicy` (code) | How a strategy uses the regime | `methodology` (for example `nifty-trend@1.0.0`), `allowedStates`, `onUnknown` (BLOCK, ALLOW_WITH_WARNING), `onStale` (BLOCK, ALLOW_WITH_WARNING) | Code |
| `strategy_version` (table) | A frozen, runnable version | `strategy_id`, `code_version`, `parameters` JSONB (defaults filled), `params_hash` SHA-256 over id, code version, canonical parameters and descriptor; `created_at`, `created_by`, `preregistration_ref` (doc path), `status` | Append-only; status changes in an event table |
| `strategy_config` (table) | Owner settings for running a version | `strategy_version_id`, `enabled`, `universe`, `schedule` override, `config_version`, `effective_from_session`, `reason` | Versioned like `paper_account_settings` (ADR 0079 slice 5): a change is a new row effective from the next session |
| `regime_snapshot` (table) | One regime reading | `methodology`, `methodology_version`, `index`, `session_date` or `observed_at`, `state`, `confidence` (null unless calibrated), `features` JSONB (each input value and its source bar date), `data_as_of`, `computed_at`, `input_hash` | Append-only; unique (methodology, version, index, session) |
| `strategy_run` (table) | One evaluation pass | `strategy_version_id`, `config_version`, `session_date` (EOD) or `window_end` (intraday), `regime_snapshot_id`s used, `universe_snapshot` (count + hash of instrument ids), `candle_source`, `data_as_of`, counts (evaluated, passed, partial, failed, not evaluated, skipped by guard), `status` (COMPLETED, PARTIAL, FAILED_CLOSED), `failure_reason`, `idempotency_key`, `supersedes_run_id`, `started_at`, `finished_at`, `app_version` | Append-only |
| `strategy_evaluation` (table) | One share in one run | `run_id`, `instrument_id`, `symbol`, `status`, `score`, `rank_in_run` (among PASSED), `conditions` JSONB, `explanation`, `plan` JSONB, `warnings` | Append-only. Store PASSED and PARTIAL in full; FAILED and NOT_EVALUATED as counts plus blocker ids (section 4.4 sizing) |
| `recommendation` (table) | A published research recommendation | stable identity `(strategy_version_id, instrument_id, setup_key)` where `setup_key` = signal session for swing, signal type + session for intraday; `first_published_at`, `current_revision`, `lifecycle_state` | Header row; state changes only through revisions |
| `recommendation_revision` (table) | What was said, when | `recommendation_id`, `revision`, `evaluation_id`, `state`, contract fields (section 4.1), `change_reason` (NEW, MATERIAL_CHANGE, TRIGGERED, INVALIDATED, EXPIRED, WITHDRAWN, STALE), `published_at` | Append-only; trigger refuses UPDATE, DELETE, TRUNCATE (pattern of `audit_event`, V30) |
| `eligibility_decision` (table) | One recommendation against one account | `recommendation_revision_id`, `account_id`, `settings_version`, `verdict` (ELIGIBLE, REJECTED, NOT_APPLICABLE), `checks` JSONB (each check, value, limit, pass/fail), `decided_at` | Append-only |
| `paper_order` (existing) | The proposed action | new nullable `recommendation_revision_id`, `eligibility_decision_id` | Existing rules; human approval unchanged |

### 2.3 Recommendation lifecycle

Swing (daily):

```
PUBLISHED ──trigger traded in validity window──▶ TRIGGERED ──(position managed by paper/shadow, not here)
    │
    ├── entry window passed without trigger ──▶ EXPIRED
    ├── next run: share no longer passes ──────▶ WITHDRAWN (reason: blockers)
    ├── invalidation level closed through ─────▶ INVALIDATED
    └── inputs stale at next run ───────────────▶ STALE (shown greyed, never silently removed)
```

Intraday (reuses ADR 0060 states, mapped):

```
CANDIDATE (ADR 0060 DISCOVERED) ─▶ CONFIRMED (QUALIFIED/CONFIRMED) ─▶ TRIGGERED
     └─────────────▶ INVALIDATED | EXPIRED | WITHDRAWN | STALE (feed gap)
```

Terminal states never reopen (as ADR 0060). A share that qualifies again later gets a **new**
recommendation with a new `setup_key`, so history stays readable.

**Material change.** A new revision is written only when one of these changes: state; entry
trigger, stop or target by at least a configurable fraction of R (proposal: 0.25 R) or one tick if
smaller tick sizes matter; rank crossing into or out of the displayed top N; a new warning. Score
wobble below the threshold updates nothing. This is what keeps intraday from writing every tick.

**Alert throttling.** Alerts are `platform.notifications` rows (as ADR 0084). At most one alert per
(recommendation, change_reason) and, for intraday, at most one per (instrument, strategy, session)
for NEW (ADR 0084's rule). A per-user cap per hour (proposal: 20) folds the rest into a digest
notification.

### 2.4 Account suitability and the execution boundary

```
Recommendation revision (account-free)
        │
        ▼
AccountSuitability.evaluate(revision, account, settingsVersion, holdings, openOrders, cash)   pure
        │   checks: style matches; strategy enabled for this account; universe; already held;
        │   open order; max positions; risk per trade and aggregate open risk; position cap;
        │   cash after costs (CostModel); liquidity (DecisionBrief's 1% of 20-day value, warning);
        │   regime policy of the account if any; corporate-action hold (CorporateActionGuard)
        ▼
eligibility_decision (append-only)
        │
        ▼  only for ELIGIBLE, only for an account whose engine is STRATEGY and whose
        │  bound strategy version is APPROVED and PAPER_TRADING (ADR 0063, 0069)
paper_order PROPOSED  ──human approval (or paper autonomy, ADR 0076)──▶ fill at next open (unchanged)
```

The suitability step never changes the recommendation. A recommendation can be ELIGIBLE for
account A and REJECTED for account B; both decisions are stored with their reasons. Nothing in
this design calls a broker. `CLAUDE.md`: agents never place orders; paper first.

---

## 3. Flows

### 3.1 EOD swing evaluation

Times are IST. Existing chain from ADR 0017, 0068, 0071, 0083: `eod-candles` 19:30,
`price-adjustments` 20:00, `discovery-ranking` 20:10, `paper-trading` 20:15.

```mermaid
sequenceDiagram
    participant EOD as eod-candles job (19:30)
    participant ADJ as price-adjustments (20:00)
    participant REG as regime-snapshot job (new, ~20:05)
    participant RUN as strategy-runs job (new, after discovery-ranking)
    participant DB as PostgreSQL
    participant PAP as paper-trading job (20:15+, retries to 23:45)
    EOD->>DB: job_run COMPLETED for session D
    ADJ->>DB: ACTIVE price_adjustment factors
    REG->>DB: read NIFTY closes up to D (CandleSeriesReader)
    REG->>DB: insert regime_snapshot per methodology (idempotent on key)
    RUN->>DB: owes session D only if EOD completed (as ADR 0071)
    loop each enabled strategy_config effective on D
        RUN->>DB: insert strategy_run (idempotency key) RUNNING
        RUN->>RUN: load series once per chunk (200 instruments), apply screener guards
        RUN->>RUN: StrategyEvaluator.evaluate per share (pure)
        RUN->>RUN: apply RegimePolicy using stored snapshot
        RUN->>DB: insert evaluations, run COMPLETED / PARTIAL / FAILED_CLOSED
        RUN->>DB: publish or revise recommendations (material-change rule)
    end
    RUN->>DB: notifications for NEW / WITHDRAWN (throttled)
    PAP->>DB: strategy accounts only: wait until runs for D exist (as RadarEntries waits)
    PAP->>PAP: AccountSuitability per recommendation x account (pure)
    PAP->>DB: eligibility_decision rows; PROPOSED paper_order for ELIGIBLE
    Note over PAP: Human approves before 09:15 IST on D+1 (ADR 0024); fills at open
```

Notes:
- Screen and Radar accounts are untouched; they keep their current path.
- One strategy failing makes that run FAILED_CLOSED and the job PARTIAL; the others continue (as
  `shadow-paper`, ADR 0074).
- Missed nights heal: the job plans owed sessions from the last completed one, like `JobRunner`
  does today, capped (proposal: 2 sessions, as `discovery-ranking`).

### 3.2 Fast intraday evaluation (later phase)

```mermaid
sequenceDiagram
    participant FEED as Upstox feed (ADR 0056-0058)
    participant AGG as live candle aggregator (ADR 0065)
    participant ENG as IntradayStrategyHost (intelligence, in memory)
    participant REG as regime (intraday methodology, optional)
    participant DB as PostgreSQL
    participant N as Notifications
    FEED->>AGG: ticks (double, approximate, ADR 0066)
    AGG->>ENG: completed MINUTE_1 candle event (volumeComplete flag)
    ENG->>ENG: per-instrument state update; each enabled IntradayStrategy.onCandle (deterministic)
    ENG->>REG: latest intraday snapshot (cached, with observed_at)
    alt setup appears or materially changes
        ENG->>DB: recommendation_revision (bounded async writer, caller-runs backpressure as ADR 0060)
        ENG->>N: alert (dedupe + throttle)
    else no material change
        ENG->>ENG: nothing written
    end
    Note over ENG: Feed gap > threshold: mark open recommendations STALE; never infer missing candles
    Note over ENG: Session end: EXPIRE all open intraday recommendations
```

Intraday evaluation never reads the database per candle; state is in memory and rebuilt at
startup from today's stored minute candles (ADR 0065 reconciliation). Not crash-proof until an
ingest journal exists (ADR 0059, 0060 limits stand).

---

## 4. API, events and persistence

### 4.1 Recommendation contract (JSON, version `recommendation.v1`)

```json
{
  "schema": "recommendation.v1",
  "id": "rec_8f3c...", "revision": 3, "state": "PUBLISHED",
  "strategy": { "id": "pullback-20-ema", "version": "1.1.0", "versionId": 42,
                "paramsHash": "sha256:...", "validationStatus": "GATE_FAILED" },
  "instrument": { "id": 1234, "isin": "INE...", "symbol": "ABC", "universe": "NIFTY500" },
  "asOf": { "session": "2026-12-04", "dataAsOf": "2026-12-04T10:00:00Z",
            "publishedAt": "2026-12-04T14:41:07Z", "runId": 9001 },
  "rank": 2, "rankOf": 17,
  "score": { "value": "71.50", "meaning": "strategy quality 0-100 when all required conditions pass; not a probability" },
  "conditions": [ { "id": "trend", "outcome": "PASS", "value": "...", "threshold": "..." } ],
  "explanation": "Text written by code from the conditions",
  "direction": "LONG",
  "plan": { "entryType": "BUY_STOP", "trigger": "512.30", "maxPrice": "516.10", "validSessions": 1,
            "stop": "498.00", "stopReason": "...", "targets": [ { "r": "0.75", "fraction": "1" } ],
            "trailing": "NONE", "invalidation": "...", "maxHoldSessions": 15 },
  "riskReward": { "riskPerShare": "14.30", "firstTargetR": "0.75",
                  "costBasis": "Zerodha delivery, CostModel read 2026-11-26; slippage 5 bps" },
  "probability": null, "calibration": "UNCALIBRATED",
  "evidence": { "source": "gate run 7d1e... (out-of-sample 2023-2026)", "trades": 70,
                "winRate": "0.30", "winRateWilson95": ["0.20", "0.42"],
                "expectancyR": "-0.04", "caveats": ["survivorship-biased universe", "dividends not adjusted"] },
  "regime": { "methodology": "nifty-trend@1.0.0", "state": "SIDEWAYS", "snapshotId": 311,
              "compatible": true, "policy": "allowed: BULLISH, SIDEWAYS" },
  "freshness": { "lastCandle": "2026-12-04", "sessionsBehind": 0 },
  "missingInputs": ["SECTOR_MAPPING"], "warnings": ["share is not in NIFTY 500 snapshot of 2026-12-04"]
}
```

Rules:
- Every number is computed in Java. `explanation` is produced by code from conditions. An LLM may
  explain a recommendation on request through `LlmGateway` with `NumberGrounding`, never write
  into this record.
- `evidence` is per **strategy version**, not per recommendation, and states its source and
  sample size. For a version with no completed gate run it is `null` with a reason.
- `probability` stays null until section 5.3's calibration rule is met.
- `expected return` from the issue maps to `evidence.expectancyR` (net of the stated costs), never
  to a per-share forecast.

### 4.2 Endpoints (proposal; all signed-in, `/api/v1`, Zod-validated in the UI)

| Method and path | Purpose | Role |
|---|---|---|
| `GET /api/v1/intelligence/strategies` | Catalogue: descriptor, versions, status, config, last run, evidence summary | any signed-in |
| `GET /api/v1/intelligence/strategies/{id}/versions/{version}` | Version detail, parameters, hash, pre-registration link, status history | any |
| `POST /api/v1/intelligence/strategies/{id}/config` | New config version (enable, universe, schedule), reason required, effective next session | OWNER, audited |
| `GET /api/v1/intelligence/strategies/{id}/recommendations?session=&limit=5&state=` | Per-strategy radar (default top 5) | any |
| `GET /api/v1/intelligence/recommendations/{id}` (+ `/revisions`) | One recommendation and its history | any |
| `GET /api/v1/intelligence/runs?strategy=&from=&to=` (+ `/{runId}`) | Run history, counts, data quality | any |
| `GET /api/v1/intelligence/comparison?session=&profile=` | Strategy comparison and consensus read model | any |
| `GET /api/v1/regime?methodology=&session=` (+ `/history`) | Regime snapshots | any |
| `GET /api/v1/paper/accounts/{id}/eligibility?session=` | Eligibility decisions for one account | account access (`AccountAccess`) |
| `POST /api/v1/intelligence/runs` | Manual run for a session (owner, guarded one at a time like `/dev/discovery`) | OWNER, audited |

Existing `/dev/selection`, `/dev/discovery`, `/dev/strategies/{id}/gate`, `/api/v1/strategies/health`
and `/api/v1/opportunities/intraday` stay unchanged.

### 4.3 Events

In-process Spring application events, published after commit (`@TransactionalEventListener
(phase = AFTER_COMMIT)`): `RegimeSnapshotStored`, `StrategyRunCompleted`,
`RecommendationRevised`. Consumers: notifications, paper job wake-up, UI cache refresh. Delivery
is best-effort by design: every consumer can rebuild from tables (the paper job re-reads runs; the
job retries until 23:45). An outbox (ADR 0032) becomes necessary only when an event must reach
something outside the process (push, email, webhook); that is not in scope.

### 4.4 Persistence approach

- Forward-only Flyway migrations, one per slice. `NUMERIC` for prices and scores. `JSONB` for
  conditions, plans and features, with a `schema_version` column, as `paper_signal_snapshot` (V14).
- Append-only tables get the V30 trigger pattern (refuse UPDATE, DELETE, TRUNCATE). New foreign
  keys use `ON DELETE RESTRICT`, not `CASCADE` (see 1.3 point 6).
- **Idempotency.** `strategy_run.idempotency_key` = hash(strategy_version_id, config_version,
  session or window, candle source, universe hash, regime snapshot ids). Unique. A repeated job
  for the same inputs is a no-op. Different inputs for the same session (for example after a split
  re-sync, ADR 0068) create a new run with `supersedes_run_id` and a reason; recommendations
  published from the older run stay as they were and get a revision only if the material-change
  rule fires. This differs from `discovery_ranking`, which replaces a session in place (ADR 0071);
  replacing is acceptable for a ranking, not for a published recommendation.
- **Versioning.** Strategy version: code version plus parameter hash (as ADR 0063, 0074). Regime:
  methodology id plus version. Contract: `schema` field. App: `app_version` on runs.
- **Timestamps.** `session_date` (IST date), `data_as_of`, `computed_at`, `published_at`, all
  `TIMESTAMPTZ` UTC except session dates; from the injected `Clock`.
- **Provenance.** Run stores candle source, adjustment mode (adjusted or raw, ADR 0068), universe
  hash and regime snapshot ids; evaluation stores conditions with values and thresholds.
- **Size estimate** (to verify in slice 3): 5 strategies x about 3,600 shares, storing PASSED and
  PARTIAL in full (historically a small fraction) and counts for the rest: low thousands of rows
  per session, well under the `discovery_ranking` volume ADR 0071 accepted. If reviewers prefer
  storing every evaluation in full, that is about 18,000 rows per session, still small.
- **Audit.** Config changes, manual runs, status changes and approvals go through
  `platform.audit.AuditLog`. Actor from `CurrentUser`, never the request body (ADR 0079).

---

## 5. Strategy scoring versus cross-strategy aggregation

### 5.1 Strategy score (raw)

- Owned by the strategy: `StrategyEvaluation.score`, 0–100, only when PASSED (ADR 0038 D4).
- Rank within a run: by score, ties by symbol (as `Selection`).
- Comparable only **within one strategy version**. A 70 from one strategy is not "better" than a
  65 from another. The UI says so.
- Never changed by weights, accounts or regime. Regime policy can *block* (status) but not
  rescale the score.

### 5.2 Cross-strategy view (derived, separate)

- A read model over stored evaluations for one session: the stock-by-strategy matrix (spec 14.5,
  not built per ADR 0047), agreement counts (how many enabled strategies passed this share), and
  a combined score through `selection.ScoringProfile`.
- The combined score keeps ADR 0047's rule: only approved strategies count. While no strategy is
  approved, the view shows agreement counts and the matrix, and states that the combined score is
  zero by design.
- Profiles become stored and versioned before they influence any account (ADR 0047 says "a
  profile change is a new version and must be recorded before it is used for decisions").
- The cross-strategy view never feeds back into a strategy's recommendation or rank.

### 5.3 Probability and calibration

- A score is not a probability. No field called probability, confidence or likelihood is filled
  from a score.
- Proposed calibration rule (owner to confirm thresholds): a strategy version may show a
  probability only when (a) its forward or out-of-sample outcomes for a fixed, pre-declared target
  event (for example "first target hit before stop within the holding limit") number at least N
  per score bin (proposal: 50) with at least 200 in total; (b) a reliability table and Brier score
  are stored with the version; (c) calibration was fitted on data before the period it is shown
  for. Until then `calibration = UNCALIBRATED`.
- Regime `confidence` follows the same rule. ADR 0070's "conditions met" count stays a count, not
  a probability.

---

## 6. Validation and promotion lifecycle, and RGPR v1

### 6.1 Strategy version status

```
DRAFT ─pre-registration merged─▶ PREREGISTERED ─code merged, hash frozen─▶ RESEARCH
RESEARCH ─gate run (ADR 0045)─▶ GATE_FAILED ──▶ REJECTED (terminal; new version or id needed)
                              └▶ GATE_PASSED ─shadow forward test (ADR 0074)─▶ FORWARD_TESTING
FORWARD_TESTING ─owner review of evidence─▶ APPROVED (existing strategy_lifecycle row, ADR 0051)
APPROVED ─bind to account (ADR 0063)─▶ PAPER_TRADING ─▶ PAUSED ─▶ RETIRED
```

- Statuses up to FORWARD_TESTING are new (proposal: `strategy_version_status_event`, append-only);
  APPROVED onward stays in the existing `strategy_lifecycle` tables, so ADR 0051 and 0063 keep
  working. The property `auratrade.selection.approved-strategies` becomes derived from APPROVED
  rows in a later slice (removing duplicate 1.3.2), behind a parity test.
- Every enabled strategy, whatever its status, may publish research recommendations, labelled with
  `validationStatus`. Only APPROVED and PAPER_TRADING versions can reach account proposals. (Owner
  decision Q2.)
- Gate results become immutable: each gate run's report is copied into an append-only
  `strategy_validation_report` linked to the version, instead of living only in
  `execution_job.result_json`.
- Failed variants are reported, never deleted (issue guardrail; already the practice in
  `docs/research/`).

### 6.2 How RGPR v1 plugs in, without being approved

RGPR v1 is `DRAFT` today (its own status line). Path:

1. Owner accepts the pre-registration (Q8). Status PREREGISTERED.
2. Implement `regime-gated-pullback-reclaim@1.0.0` as an ordinary `Strategy` in `strategy/builtin`
   with descriptor SWING, DAY, EOD, universe NIFTY500 (prospective), regime policy using a new
   methodology `nifty-trend-vol@1.0.0` (section 4 of the pre-registration), `onUnknown = BLOCK`.
3. Gaps the code must close first, each its own reviewed change, **without changing the
   pre-registration silently**:
   - `TradePlan.Invalidation`: add "N consecutive closes below EMA(p)" (RGPR section 7).
   - Stop anchored to the actual fill (RGPR: "1.0 ATR below the actual entry price"). Today the
     stop is fixed at signal time and must be below the trigger. Either add an
     "ATR below fill" stop type to `PlanExecutor`, or amend the pre-registration before any run.
     This is a decision (Q9), not an implementation detail.
   - Portfolio controls in `PlanPortfolioSimulator`: aggregate open risk 1.25%, gross 50%,
     1.5% daily and 3% weekly loss halts, risk 0.25%. The gate portfolio is fixed today
     (ADR 0045: 0.75% risk, 5 positions); RGPR needs it parameterised per pre-registration.
   - Report statistics: Wilson interval, results excluding top 5 and 10, by regime and year,
     deflated Sharpe or equivalent, purged/embargoed walk-forward (RGPR sections 10 and 12).
   - Regime methodology with the realised-volatility decile, using only trailing data.
4. Exploratory backtest on 2019–2026, labelled survivorship-biased and **not** validation (RGPR
   section 10). Status stays RESEARCH whatever it shows.
5. A shadow account from the next trading day (ADR 0074) is the forward test. NIFTY 500 membership
   comes from `index_constituent` snapshots captured from then on.
6. Acceptance only against RGPR section 11 on unseen forward data (200 closed trades, PF ≥ 1.30,
   drawdown ≤ 10%, and the rest). Then owner review for APPROVED. No threshold is loosened.

RGPR is therefore one plug-in exercising the architecture, not the architecture.

---

## 7. UI information architecture

Existing screens and routes stay as they are (V1 `/strategy-lab`, `/gates`, `/scanner`,
`/playbooks`; V2 Intelligence Center, Opportunity Radar, Decision Desk, Paper Trading, Accounts,
Stock detail). New work fills V2 nav items that already say SOON.

| Area | Route (proposal) | V2 nav slot | Content |
|---|---|---|---|
| Strategy Management | `/v2/strategies` | "Strategy Studio" | Catalogue table: name, style, timeframe, cadence, universe, version, validation status chip, enabled, last run (status, counts, data freshness), evidence summary with sample size. Owner actions: enable or disable, universe, schedule (new config version, reason required). |
| Strategy detail | `/v2/strategies/$id` | — | Tabs: Overview (hypothesis, rules, pre-registration link), Versions (parameters, hash, status history), Runs (history, data quality), Evidence (gate and shadow reports, failed variants listed), Regime policy. |
| Per-strategy Radar | `/v2/strategies/$id/radar` | — | Top 5 (selector up to all) for a session, each card: rank, score with the "not a probability" note, conditions, plan, R:R, regime compatibility, freshness, warnings; history strip of past sessions; revision timeline per recommendation. |
| Strategy Comparison | `/v2/strategies/compare` | "Scoring Profiles" | Side by side evidence metrics per version; stock x strategy matrix; agreement counts; consensus under a selected profile, with the "approved only" rule stated. |
| Account eligibility | Panel in Decision Desk and a tab in Paper Trading | existing | For the account: each recommendation with ELIGIBLE or REJECTED and the failing checks; never editable from here. |
| Regime | Panel in Intelligence Center + `/v2/regime` (later) | "Market Intelligence" | Each methodology's current state, inputs and history; which strategies it blocks today. |
| Alerts | later | "Alerts Center" | Recommendation and risk alerts (ADR 0084), throttled. |

Design rules: original design (ADR 0019); every response Zod-validated; status chips use words
("Gate failed", "Research only"), not colour alone; empty states explain *why* (for example "no
approved strategy, so no consensus score").

---

## 8. Security, failure modes, stale data, observability, performance

### Security
- All new endpoints need a session (ADR 0079). Config changes, manual runs and status changes are
  OWNER only, CSRF-protected, audited. Account-scoped reads go through `paperbroker.AccountAccess`.
- No new external calls, no paid data, no LLM in the computation path (`CLAUDE.md`). Optional
  explanations use local Ollama via `LlmGateway`, `ADHOC_CHAT`, temperature 0, `NumberGrounding`,
  text only. News and model output stay untrusted (eval case n21).
- No path from a recommendation or alert to an order without `AccountSuitability`, an ELIGIBLE
  decision, a STRATEGY-engine account and approval (human, or paper autonomy under ADR 0076).

### Failure modes (fail closed)

| Failure | Behaviour |
|---|---|
| Strategy id missing from registry, parameters invalid, hash mismatch | Run FAILED_CLOSED for that strategy; others continue; job PARTIAL; alert to owner |
| Calendar does not cover the session | No run (`TradingCalendar` throws, as today) |
| EOD not completed for the session | Not owed yet; job waits (as ADR 0071, 0083) |
| Coverage below threshold (proposal: 90%, as the EOD job) | Run PARTIAL; recommendations carry a warning; no proposals from a PARTIAL run (Q6) |
| Regime unknown or stale | Per strategy `RegimePolicy`; default BLOCK |
| Required data source missing (sector, fundamentals) | Conditions UNKNOWN, never PASS (existing evaluator rule) |
| Recommendation older than its validity | EXPIRED at next run or session end; STALE when inputs stopped updating |
| Intraday feed gap or token expiry | Open intraday recommendations STALE after a threshold; no inference of missing candles (ADR 0059) |
| DB pool pressure | Runs are single-flight per job lock; reads use stored rows (lesson of ADR 0071) |

### Observability
- `job_run` rows for `regime-snapshot` and `strategy-runs`; per-run counts and status in
  `strategy_run`.
- Add both jobs to the Operations Center nightly chain and checks (ADR 0082) and the jobs dashboard
  (ADR 0080).
- Micrometer timers: run duration per strategy, evaluations per second, intraday candle-to-
  recommendation latency (target to be measured, not promised).
- Data-quality status per run visible in the UI.

### Performance
- Load each share's series once per run and evaluate all enabled daily strategies on it (the
  `PortfolioSimulationService.prepare` idea), chunked by 200 instruments as `CandleSeriesReader`.
- Measure in slice 3 against the real dev database before committing to a schedule slot; the
  discovery pass took 158 s live (ADR 0071) and the gate replay is much heavier (ADR 0045), so the
  nightly run must not replay history, only evaluate session D.
- Intraday: in-memory per-instrument state over at most about 1,500 subscribed instruments
  (ADR 0084); writes only on material change.

---

## 9. Phased implementation plan

Each slice is one PR, CI green, owner review before the next. No slice before the owner decisions
in section 10. Slices 1 to 6 are research and display only.

| # | Slice | Changes | Acceptance tests | Depends on |
|---|---|---|---|---|
| 0 | ADR 0086 records the decisions | Docs | Owner sign-off | Section 10 answers |
| 1 | Strategy descriptor | `StrategyDescriptor`, `RegimePolicy` in `strategy`; defaults for the five built-ins that reproduce current behaviour | Unit: descriptor validation; golden test: `StockSelectionService` output and one stored gate report unchanged for a fixed fixture; ArchUnit rule for `strategy` purity | 0 |
| 2 | Regime snapshots | `regime` module; wrap ADR 0048 classifier as `nifty-trend@1.0.0` and ADR 0023 rule as `nifty-above-sma200@1.0.0`; V35 `regime_snapshot`; job `regime-snapshot`; `GET /api/v1/regime` | Parity unit tests against `MarketRegimeClassifier` and `PortfolioSimulator.benchmarkAboveAverage`; IT: idempotent insert, fail closed on short history; no consumer switched yet | 0 |
| 3 | Stored runs and evaluations | `intelligence` module; V36 `strategy_version`, `strategy_run`, `strategy_evaluation` (append-only triggers); job `strategy-runs` for enabled built-ins; measured runtime recorded in the PR | IT: same inputs give one run (idempotency); superseding run keeps the old; results equal `StockSelectionService` for the session; trigger refuses UPDATE; one failing strategy gives PARTIAL | 1, 2 |
| 4 | Recommendations | V37 `recommendation`, `recommendation_revision`; publication with material-change rule; read APIs | Unit: lifecycle transitions and material-change thresholds (pure); IT: no revision on unchanged rerun; EXPIRED after validity | 3 |
| 5 | Catalogue and config | V38 `strategy_config` (versioned, effective next session), status events; owner endpoints audited | IT: non-owner 403; change audited; effective-date rule; disabled strategy not run | 3 |
| 6 | UI: Strategy Studio and per-strategy Radar | V2 routes in section 7; Vitest + MSW | UI tests for empty states, "not a probability" text, status chips; `npm --prefix ui run check` | 4, 5 |
| — | **Review point** | Owner and ChatGPT review real output | | 6 |
| 7 | Comparison and consensus | Read model and UI; stored, versioned scoring profiles | Unit: combined score equals ADR 0047 rules; zero when nothing approved | 6 |
| 8 | Account suitability (read-only) | `paperbroker.AccountSuitability` (pure) + V39 `eligibility_decision`; Decision Desk panel. No proposals | Unit: each check; same recommendation ELIGIBLE for one account and REJECTED for another; recommendation unchanged after evaluation | 4, ADR 0084 slice 1 (style) |
| 9 | RGPR v1 | Only after Q8 and Q9: plan and simulator gaps (section 6.2), methodology `nifty-trend-vol@1.0.0`, strategy class, gate grid, exploratory report, shadow account | Pre-registration tests (each rule on synthetic candles), report contains every RGPR section 12 item | 1–3, Q8, Q9 |
| 10 | Strategy proposals | ADR 0069 engine; `paper_order` link columns; proposals only from ELIGIBLE decisions of APPROVED versions | IT: no proposal for unapproved versions; human approval still required; attribution present on order and trade | 8 and a strategy reaching APPROVED |
| 11+ | Intraday on the contract | `IntradayStrategy`; move detection out of `marketdata`; map ADR 0060 states; throttled alerts | Replay parity: same signals as `IntradaySignalEngine` on recorded minutes; no write without material change | ADR 0084 slices 3–5 |
| later | Tidy-ups | Derive approved list from `strategy_lifecycle`; move `platform.lifecycle`; extend ArchUnit platform rule to all feature modules | Parity tests | 5 |

---

## 10. Open questions and decisions for the product owner

| # | Question | Options | My recommendation |
|---|---|---|---|
| Q1 | Top five: store all and show five, or store five? | All / five | All (D1) |
| Q2 | May unvalidated strategies publish recommendations at all? | Yes, labelled research / Only GATE_PASSED and above | Yes, labelled, never reaching accounts. ADR 0049 already shows research candidates this way |
| Q3 | Probability field before calibration | Null + UNCALIBRATED / hide the field | Null + UNCALIBRATED, with measured evidence beside it (D2) |
| Q4 | Calibration thresholds (section 5.3) | N per bin, total, target event | 50 per bin, 200 total, event per strategy pre-registration |
| Q5 | Swing first, intraday later? | Swing first / both together | Swing first (D3), aligned with ADR 0084 |
| Q6 | Can a PARTIAL run (low coverage) produce proposals? | No / Yes with warning | No |
| Q7 | Which regime methodology is the "common" one shown on the Intelligence Center? | ADR 0048 / ADR 0023 / RGPR's | Keep ADR 0048 as the displayed default; every strategy names its own |
| Q8 | Accept RGPR v1 pre-registration as frozen (status PREREGISTERED)? | Yes / revise first | Revise first: the stop anchor and the invalidation rule need wording that the code can implement exactly |
| Q9 | RGPR stop: anchored to actual fill (needs new plan type) or to trigger (amend pre-registration)? | Fill / trigger | Fill, as written, implemented in `PlanExecutor` and tested before any RGPR run |
| Q10 | Material-change threshold and alert caps | 0.25 R, 20 per hour / other | As proposed, revisited after two weeks of real data |
| Q11 | Should screens and the Radar appear in the strategy catalogue? | Yes as "baselines" / No | No in the catalogue; yes as baselines in Comparison |
| Q12 | Stop after slice 6 for a review? | Yes / continue | Yes (D6) |
| Q13 | ADRs 0049, 0051, 0059, 0060, 0063, 0064, 0067 are still "Proposed". Accept or supersede as part of ADR 0086? | Accept / supersede / leave | Decide 0051, 0059, 0060, 0063 in ADR 0086, since this design builds on them |

### Assumptions
- Volumes stay at one owner, a few accounts, about 3,600 EQ shares and five to ten strategies in
  2027. If not, the storage choices in 4.4 need revisiting.
- Upstox remains the only candle source in dev (ADR 0016); runs record the source anyway.
- No point-in-time NIFTY 500 history exists; NIFTY 500 results are prospective only (RGPR
  section 3, ADR 0068).

### Risks
- Over-building ahead of any validated strategy (mitigation: review point after slice 6).
- Users reading score as probability (mitigation: contract and UI text, section 5).
- Four regime definitions drift further before slice 2 (mitigation: slice 2 early, parity tests).
- Nightly job window crowding between 20:00 and 20:30 IST (mitigation: measure in slice 3; runs
  wait on dependencies rather than fixed times).
- Unverified items: Upstox token renewal frequency and the intraday square-off time and charges
  (both flagged in ADR 0084) are not verified here either.
