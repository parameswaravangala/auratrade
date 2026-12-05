# AuraTrade V2 design review and implementation summary

**Review date:** 2026-12-05
**Scope:** V1-to-V2 capability overlap, supplied UI references, signed-in V2 browser inspection, and the current V2 design pilot.

## Product direction

Treat V2 as AuraTrade's primary product surface. The supplied screens are visual references for hierarchy, density, and navigation; their sample prices, returns, confidence values, and trade recommendations are not product data or requirements. Keep the experience evidence-led, quick to scan, and explicit about data provenance, market session, freshness, coverage, and human decision boundaries.

## Findings

### External product and interaction research

Established market workspaces emphasize connected workflows: Bloomberg groups data, research, charts, alerts, portfolio analytics, collaboration, and multi-asset tools; Interactive Brokers' Mosaic links symbol selection across charts, order entry, news, and research while allowing windows to be rearranged; TradingView connects configurable watchlists and screeners to charts, details, and condition-based alerts. For AuraTrade, this supports a persistent symbol context and configurable density, but does not justify copying any one vendor's screen or adding unsupported modules.

For AI in a wealth-related product, Google PAIR recommends calibrating trust by showing relevant data sources and limitations, matching explanation depth to stakes, and balancing automation with user control and feedback. Microsoft's HAX toolkit similarly recommends setting capability expectations and proactively designing for errors. Apply this by showing which data and methodology support an insight, the relevant as-of/session, known missing inputs, and an understandable path to inspect or dismiss it. Keep a human-controlled fallback for consequential actions.

For charts and dense controls, target WCAG 2.2 AA interaction basics: keyboard access, visible and unobscured focus, adequate text and non-text contrast, and no meaning conveyed by color alone. TradingView's chart accessibility documentation is a useful reference for keyboard navigation, screen-reader descriptions, and a table alternative for chart data. AuraTrade should provide a text summary or table for decision-relevant chart evidence and verify the full flow with keyboard and assistive technology; adding ARIA labels alone is not sufficient.

Sources (vendor capabilities and design guidance, accessed 2026-12-05):

- [Bloomberg Terminal overview](https://bloomberg.com/professional/solution/bloomberg-terminal/)
- [Interactive Brokers TWS Mosaic introduction](https://www.interactivebrokers.com/en/?f=%2Fen%2Fgeneral%2Feducation%2Fpdfnotes%2FWN-TWSIntroduction.php)
- [TradingView watchlists](https://www.tradingview.com/support/solutions/43000745825-mastering-the-tradingview-watchlists/)
- [TradingView screeners](https://www.tradingview.com/support/solutions/43000718885-tradingview-screeners-walkthrough/)
- [Google People + AI Guidebook: Explainability and Trust](https://pair.withgoogle.com/guidebook-v2/chapter/explainability-trust/)
- [Google People + AI Guidebook: Feedback and Control](https://pair.withgoogle.com/guidebook-v2/chapter/feedback-controls/)
- [Microsoft HAX Guidelines for Human-AI Interaction](https://www.microsoft.com/en-us/haxtoolkit/ai-guidelines/)
- [W3C Web Content Accessibility Guidelines 2.2](https://www.w3.org/TR/WCAG22/)
- [TradingView chart accessibility](https://tradingview.com/charting-library-docs/latest/configuration/accessibility/)

These sources guide design choices; they do not establish regulatory compliance or guarantee that AuraTrade currently conforms to WCAG.

### Capability overlap and migration

- V2 now provides routes for the core V1 journeys, including the command palette and symbol lookup, Opportunity Radar, Stock Intelligence, Stock Scanner, Strategy Studio, Backtests, Paper Trading, Data & Calendar, and Decision Desk. Existing V1 paths remain during migration; they should be retired only after their unique behavior has a V2 home.
- The V1 scanner's approved-strategy shortlist and gate evidence should remain distinct from Radar's broader discovery candidates.
- Radar's end-of-day discovery, intraday signal observations, and paper-account valuations must remain separate views of differently timed data.
- The V1 strategy builder is still a local-only prototype without server persistence or executable submission. Label that limitation clearly; do not present it as a deployable strategy workflow.
- Research Lab and agent observability remain placeholders pending grounded research sources and trace, evaluation, budget, and governance APIs.
- Command-center budget, system narrative, and universe details are not all represented in V2 operations. Add them to the Operations Center only when backed by reliable APIs; do not create a duplicate command-center page.
- V2-native account controls, audit events, watchlists, decision briefs, strategy health, and operations remain canonical capabilities.

### Data, AI, and risk presentation

- Keep provider selection behind the provider-agnostic market-data interface; Upstox is the current provider, not a UI contract.
- Show source, interval, exchange/session, as-of time, freshness, and coverage close to decision-relevant data. Distinguish measured values, derived scores, AI explanations, and user input.
- Missing expected sessions in a methodology window mean `UNKNOWN`, with missing dates shown. Do not tolerate gaps, reuse stale bars, or infer candles. Do not add or claim coverage for the open 2027 NSE calendar prerequisite (P-2) until authoritative calendar data is available.
- Show confidence only when it is calibrated and evidence is available. A ranking score is not confidence, and a screen migration does not authorize live trading or autonomous execution.
- Keep loading, partial, stale, unavailable, and error states distinct. Empty fundamentals, news, and options areas should remain unavailable until real data and workflows exist.

### Browser observations

- In the signed-in browser session on 2026-12-05, the app at `localhost:5173` appeared to serve an older V2 shell than the repository source: the live navigation showed Stock Matrix and a not-yet-available Strategy Studio, while the workspace source contained newer V2 routes. The browser was restored to Intelligence Center. Recheck after the running app serves this workspace.
- At the inspected narrow viewport, Stock Intelligence tabs and actions wrapped awkwardly and a disabled â€œTrackâ€ action looked actionable. Radar remained usable, but its filters fell below the KPI row. The pilot updates address those hierarchy and interaction issues in source; they were not confirmed in the older running instance.
- The older browser instance showed a possible value mismatch on Stock Intelligence: the header displayed â‚¹1,525.40 while a strategy explanation referenced â‚¹411.349. This was not verified against the current workspace's source data and remains a data-lineage investigation, not a confirmed calculation defect.

## Changes included in the pilot

- Added a V1-to-V2 overlap map and documented the shared V2 design and evidence standards.
- Preserved the supplied V2 Intelligence Center, Opportunity Radar, and Stock Intelligence mock screens under `docs/ui/references/v2/` as research references.
- Added shared V2 navigation/feature framing and routed existing workflows through the V2 shell, including V2 command-palette symbol lookup and supporting paper-signal evidence.
- Clarified Radar's research-only status, ranking-score meaning, available gate context, source/session labeling, keyboard-accessible list selection, and responsive layout.
- Improved Stock Intelligence source/session visibility, combined-score semantics, unavailable-risk messaging, tab keyboard access, responsive header behavior, and removal of the inactive Track action.
- Included the Slice 2 D5 completeness assessment script and its dated report. The report records the assessed range through 2026-12-04; it does not claim 2027 calendar coverage.
- Kept the strategy-driven paper-trading ADR as an explicitly unaccepted local draft with owner decisions still open.

## Follow-up work

1. Serve the repository workspace in the browser and recheck the pilot at desktop and narrow widths, with keyboard-only navigation.
2. Trace the observed price discrepancy through the underlying instrument, candle, and strategy-input identities; verify as-of/session alignment before treating the explanation as actionable.
3. Keep P-2 open until the authoritative 2027 NSE calendar is available; never manufacture calendar rows or mark the year covered.
4. Decide the open strategy-paper ADR questions before accepting it, especially exit approval semantics and matching the gated strategy universe.
5. Add backend persistence and promotion for the strategy builder before presenting it as operational; scope Research Lab and agent observability only after their data/governance APIs exist.
6. Continue V2-only feature development and retire old V1 routes only after the overlap map's unique behaviors are implemented and verified in V2.
