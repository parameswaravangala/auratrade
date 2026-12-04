# Project status

Where AuraTrade stands now and what comes next. Keep it short. Update it when a PR changes the picture.
What exists in the code, module by module, is in `CLAUDE.md` under "Current state". Decisions live in `docs/adr`, open work in `docs/backlog.md`, and the sprint plan in `docs/product/roadmap-90-day.md`.

Last updated: 2026-12-02 (from `main` at 49ccf71, plus the M0 branch).

## Phase and sprint
- Phase 1: research, playbooks and paper trading only. No live orders, no paid data and no LLM spend.
- Phase 0 reset is done: ADRs 0030 to 0037 and the 90-day roadmap (PR #35).
- Sprint R1 "Trustworthy decisions" runs 2026-11-30 to 2026-12-11. The end-of-R1 demo is on Fri 2026-12-11 at 08:30 IST (`docs/product/demo-r1.md`).
- Focus since 2026-12-01: UI V2 and intraday intelligence. The R1 core stories (R1-04 sign-in, R1-05 audit) have no commits yet; see Risks.

## Running today
- Market data: instrument master (07:00 IST), EOD candles (19:30 IST), resumable backfill, NSE calendar 2018 to 2026. Upstox live feed over the NIFTY 500 (on in dev, off by default elsewhere) with live candles and intraday signals.
- Research: screens, screen backtest, portfolio simulation, sweep, strategy gate, daily selection with scoring profiles and the NIFTY 50 regime, OHLCV opportunity discovery.
- Paper account 1 `relative-strength-1` since 2026-11-26, paper job at 20:15 IST. Strategies can be bound to explicit paper accounts (V20).
- UI V2 at `/` (Intelligence Center, Opportunity Radar, Data Health); V1 screens stay reachable (V1 home at `/legacy`).
- Local-only request guard in every profile. There is no authentication yet (B-031).

## UI V2 milestones
Approach: V2 becomes the only UI. Screens move one at a time; a V1 screen and its route are removed once its V2 version matches it.

| Milestone | Target | Scope |
|---|---|---|
| M0 Clean up | 2026-12-05 | Opportunity Radar V2 on real data (done on branch `chore/m0-v2-cleanup`); duplicate ADR 0059 renumbered to 0065; ADR 0066 on `double` in the live path; this file and CLAUDE.md current; branch protection on `main` so every change, including ChatGPT edits, goes through a PR with green CI |
| M1 V2 foundation | 2026-12-11 demo | ADR for the V2 shell and migration (what we adapt from `docs/ui/Designer*.png`, what we do not build); one shared theme; carry over the Ctrl K palette, backend health, PAPER · DEV badge and IST clock; copilot prompt built on the server behind `LlmGateway`; route-level code splitting (bundle is 971 kB); V2 test baseline with MSW |
| M2 Decisions in V2 | R2, 12-14 to 12-25 | Paper Trading (portfolio + approval queue; approve or reject proposals, no Buy/Sell buttons; the approval part shipped early as the Decision Desk, `/v2/decision-desk`, MVP slice 4 on 2026-12-03, and the portfolio as `/v2/paper` the same day; per-account watchlists, ADR 0075, and the autonomy switches with the owner console, ADR 0076, also 2026-12-03); Stock Analysis (the dossier); morning brief R2-00 on the Intelligence Center; V2 sign-in for the single local user (ADR 0035) |
| M3 Research in V2 | R3, 12-28 to 01-08 | Strategy Studio (Strategy Lab + Creation + Backtest Studio + gate); Scoring Profiles; Stock Matrix (scanner); remove each `/legacy` screen once matched |
| M4 Intelligence | R4 to R5 | Market Pulse (`docs/ui/market-pulse.md`), Market Intelligence (evidence ledger), Event Intelligence, Alerts Center, Trade Journal, Risk Cockpit, Aura AI (agent observatory) |

Not planned: LSTM price forecasts, Buy/Sell order buttons, Google or Microsoft sign-in (all shown in the generic `Designer*.png` reference).

## Next
- R0-03: load the 2027 calendar once NSE publishes it. The deadline is 2026-12-31, and the calendar throws for 2027 until then.
- M1 for the demo. Decide whether R1-04 and R1-05 still make the 12-11 demo or slip to R2.
- Follow-ups from ADR 0066: keep derived intraday bars in `BigDecimal`; ArchUnit rule against `double` in `paperbroker`.
- Move ADRs 0049 to 0051 and 0059 to 0064 from "Proposed" to "Accepted" or revise them.

## Risks and blockers
- 2027 calendar: no coverage; the startup warning has been active since 2026-12-01.
- Process: 151 commits landed 12-01 to 12-02, many edited on github.com with temporary formatter workflows, and one direct push to `main` broke CI for every PR. Branch protection is the fix (M0).
- R1 demo scope: the R1 core stories have not started; V2 work competes with them.
- Test depth: about 1,700 added backend test lines against about 21,900 added lines in total; V2 has one component test file (Opportunity Radar) plus a route check.
- Corporate actions (B-020, ADR 0068): research reads adjust only detected and confirmed splits and bonuses; 31 unconfirmed and 89 unmatched gaps remain, dividends are not adjusted, and delisted shares are missing (survivorship bias). The V11 guard only holds exits.
- Prompt injection case n21 still fails, so model output never triggers an action.

## Handover
Each finished work package adds one line here (date, PR, what changed, what is next) and updates the sections above.
- 2026-11-28: PROJECT_STATUS.md created. Next: keep it current as R1 PRs land.
- 2026-12-02: PR #96 merged (V2 Intelligence Center on backend data; CI prints the Prettier patch on failure). M0 branch: Opportunity Radar V2 on real data, ADR 0065 renumber, ADR 0066, docs current. Next: branch protection, then M1.
- 2026-12-02: PR #97 merged (M0); branch protection on `main` (required checks build, ui, secret-scan, docker-build).
- 2026-12-02: PR #103 merged (ADR 0067, Proposed): discovery returns only qualifying shares (score ≥ 60 and at least one stricter tag; relative strength = top 10%). `/dev/backtest/discovery-tags` replays each tag against an all-eligible control: only pullback-continuation beats it, by a small margin; the discovery score ranks no better than chance. Next: a pre-registered pullback-continuation strategy through the gate, with costs.
- 2026-12-02: PR #104 merged (ADR 0068, B-020): V22 `price_adjustment`, `SplitDetector`, job `price-adjustments` (20:00 IST, re-syncs history from Upstox when its close disagrees by more than 2%), adjusted reads in `CandleSeriesReader`. First run: 22 ACTIVE, 31 UNCONFIRMED, 89 UNMATCHED. Next: review the unconfirmed gaps. Dependabot action bumps #98 to #102 merged.
- 2026-12-02: branch `feat/market-overview` (ADR 0070), slice 1 of the Intelligence Center to the owner's design reference: context indices in the EOD job (14 indices loaded once by hand on 2026-12-02 via `/dev/marketdata/benchmarks/load`), `/api/v1/market/overview`, header ticker, regime conditions, market story, key indices, sectors and breadth on real EOD data. Decided with the owner: honest substitutes for "confidence" (conditions met; later the tag hit rate), story written by code, delivered in slices. Next: slice 2 opportunity cards (price, sparkline, rank change), slice 3 strategy health and grounded copilot, slice 4 layout polish.
- 2026-12-03: branch `feat/opportunity-cards` (ADR 0072), slice 2: opportunity board API and cards (price, sparkline, rank change vs previous session, measured tag hit rate next to the control; engine counts). Real data 2026-12-02: 1,361 scanned, 253 qualified, 23 new. Next: slice 3 (strategy health, grounded copilot), slice 4 (layout polish).
- 2026-12-03: branch `feat/strategy-health` (ADR 0073), slice 3: strategy health panel (gate checks as rings, out-of-sample results, last attempt, paper vs NIFTY) and the grounded copilot (Java fact sheet, number check). Real data: all completed gate runs fail (0 to 1 of 7 checks); relative-strength has no completed run; paper +3.44% vs NIFTY -0.58% since 2026-11-26. Next: slice 4 (layout polish); board could read stored rankings (ADR 0071).
- 2026-12-03: branch `feat/ic-layout-polish`, slice 4: Intelligence Center rows grow with content (regime and engine panels were clipped), Key Indices becomes a full-width strip under 1350 px and pairs with the engine under 1050 px instead of being hidden, full company name on hover. Checked at 1440, 1280, 1024 and 375 px: no clipping or horizontal scroll. The Intelligence Center now has real data in every panel. V2 screens are dark only (the theme toggle does not restyle them).
- 2026-12-03: PR #118 merged (relative-strength-v2, Strategy.version()). Gate run the same day: FAIL, 4 of 7 checks (70 out-of-sample trades, 0 of 8 settings beat Nifty, expectancy negative without the 5 best trades; positive expectancy, profit factor 1.34, drawdown -23.6%). v2 Rejected; no v3 on this window. Note `docs/research/2026-12-03-relative-strength-v2-gate.md`. Next: MVP slices (always-on runtime, 2027 calendar, ADR 0069 strategy paper engine, decision screen).
- 2026-12-03: branch `feat/shadow-paper-accounts` (ADR 0074, V24): shadow paper accounts, research-only forward tests replayed nightly by the gate's own pipeline, booked once with drift recorded; no per-trade approval (owner decision 2026-12-03). Checked on a copy of the real database: one account, 63 sessions, about 30 s, a second run booked nothing. Next: open the first shadow accounts (each with a written hypothesis) after merge; ADR 0069 (bracket exits) is accepted; its implementation waits until a strategy passes its gate.
- 2026-12-05: branch `feat/strategy-descriptor` (PR #158, Issue #157 slice 1, ADR 0086): strategy descriptors and trading-style policies; the five built-ins described (SWING, daily, horizons verified against spec, ADRs and gate grids); intraday descriptors for I1; golden regression records captured from CI on unchanged code. No behaviour, schema, API or UI change. Next: owner review; slice 2 (regime snapshots) and I1 only after explicit approval.
