# OM-27 reader audit: readers of the instrument table under identity_scope (aggregate)

Date: 2026-12-15. Scope: every SQL statement in `src/main/java` that reads or writes `instrument`
(about 50 statements in about 20 files, plus statements that join through `instrument`). Required by
design PR #240 before any HISTORICAL_ONLY row is inserted (PR #241 added the scope column).

## Rule the audit checks

A reader is safe if a HISTORICAL_ONLY row can never reach it. Historical rows have NULL
`series`, `segment`, `first_seen_on` and `last_seen_on`, and a NULL `last_seen_on` never equals the
latest master date. So a reader is safe when it:
- filters on `series`, `segment` or `last_seen_on` equality with a latest-master date (NULL never matches), or
- looks up one instrument ID that was selected by a safe reader, or
- only touches exchange `SIMULATION`, or index rows (segment `INDEX`, never historical).

A reader is a leak when it admits rows by `isin` or `exchange` alone, or by a symbol join.

## Findings

Six leaks were found and fixed in this change:

| Reader | Leak | Fix |
| --- | --- | --- |
| `InstrumentRepository.symbolsByIdentity` (identity map for the live loader) | admitted any row with an ISIN | `identity_scope = 'LIVE_MASTER'` |
| `InstrumentRepository` provider-key insert (loader) | matched any row with the ISIN | `identity_scope = 'LIVE_MASTER'` |
| `InstrumentRepository.seriesCounts` (diagnostic) | NULL-series group for historical rows | scope filter in the query and the latest-date subquery |
| `RealtimeSubscriptionController.replace` (live feed interest) | accepted a historical ID as a known instrument | `identity_scope = 'LIVE_MASTER'` in the validation count |
| `RealtimeHistoricalPrices` (live subscribed prices) | keyed by IDs from subscriptions | scope filter |
| `DatabaseDiagnosticsService` (constituent check) | joined index constituents to instruments on trading symbol, which is not unique | joined on ISIN, reads `instrument_live` |

Only the identity map and series counts have a direct test; the others are covered by review and the guard trigger (see Tests).

## Safe as written (NULL-safe or fixed-segment)

- `InstrumentRepository.lastLoadBefore`, `countSeenOn`: `max(last_seen_on)` ignores NULL; equality excludes NULL.
- `InstrumentRepository.nifty500UpstoxSubscriptions`, `nifty500MappingCounts` and `nifty500CompanyAsOf`: `series = 'EQ'` and latest-date equality.
- `CandleRepository` (three queries): `series in (...)` or `segment = 'INDEX'` and latest-date equality.
- `CandleSeriesReader` (`countShares`, live series lists, index lookups): `series in (...)` or `segment = 'INDEX'`, latest-date equality.
- `ResolverRepository`: `series in ('EQ','BE','SM','ST','BZ')`, `isin not null`, latest-date equality. A historical row has NULL series, so it never matches.
- `StrategyUniverseRepository` (three queries): `series` and `segment` filters, latest-date equality.
- `MarketOverviewRepository` (three queries): index segment, or `series in (...)` and latest-date equality.
- `IntradayWindowReader`, `StockMatrixController`, `PaperTradingService` (symbol lookup), `SimulationMasterData` (EQ series, `first_seen_on <= date and last_seen_on >= date`): NULL-safe.
- `StrategyRunService`, `IntradayRunRecorder`, `SimulationMasterData` (regime index rows): segment `INDEX`.
- `StrategyHealthRepository` (index close): segment `INDEX`.
- `SimulationRuntime`, `SimulationIdentityStore`: exchange `SIMULATION` only.
- `NseBhavcopyImporter.resolveInstruments`: intentionally admits HISTORICAL_ONLY; the importer is the only historical writer path.

## Safe by inheritance (keyed by an ID selected elsewhere)

These take an `instrument_id` from a recommendation, opportunity, discovery ranking, watchlist or
regime snapshot. An ID reaches them only through a selection that is already scope-safe, so a historical
row cannot appear unless the selection leaks. They were not individually re-derived in this audit:
- `RecommendationActivityController`, `RecommendationInboxSink`, `RecommendationNewsWarningRuntime`,
  `RecommendationProximityRuntime`, `RecommendationRegimeWarningRuntime`, `SwingDailyCloseLifecycle`,
  `SwingNewsWarningRuntime`
- `IntradayOpportunityRepository` (three queries), `DiscoveryRankingRepository`, `DataFreshnessService`
- `SimulationMasterData` (by ID, minute bars and daily bars)
- `RealtimeSubscriptionController` once validated (see above)

## Writers

- `InstrumentLoader` upsert (live master): on a historical ISIN the upsert fails closed through the
  V79 guard trigger. Covered by `HistoricalIdentityScopeIT`.
- `FullMarketReplay` (`intelligence/FullMarketReplay.java`, dev replay tool) upserts LIVE_MASTER rows
  with an ISIN and `on conflict (exchange, isin) do update`. On a historical ISIN it fails closed through the
  guard. It is not a live reader, but it is a writer that could collide; flagged for a follow-up change
  (replay tooling should use the same identity rules).
- `NseBhavcopyImporter`: writes candles and provenance only; no `instrument` write.

## Revision (PR #243 review, 2026-12-15): direct SQL audit

The review asked for a complete audit of direct-ID, watchlist, paper, subscription and external SQL
readers. This revision covers the Java SQL that names the `instrument` table and the research scripts.

- **Converted to `instrument_live`** (the view filters `identity_scope = 'LIVE_MASTER'` only, V82; each reader keeps its own date rule):
  33 Java files, 81 statements, including the candle, screener, paper, watchlist,
  overview, strategy, regime, intraday, operations and diagnostic readers, and the realtime price and
  subscription readers. Watchlist add and manual buy resolve through `CandleSeriesReader.shareId`, which
  now also filters scope explicitly.
- **Kept on the raw table, on purpose**:
  - `NseBhavcopyImporter.resolveInstruments`: resolves an ISIN to an NSE equity or a HISTORICAL_ONLY row.
  - `InstrumentRepository.historicalIsins`: the loader's promotion lookup.
  - `InstrumentRepository.upsertAll` and `promoteHistorical`: the only writers.
- **Scripts**: `scripts/research/next-day-gainers-build.sql` and `regime-d5-completeness.sh` now read
  `instrument_live`. No script writes.
- **Correction**: the earlier table called the diagnostic join a symbol join that was "fixed" by a scope
  filter. It is now joined on ISIN. The symbol join would have matched a live share to a constituent under
  an older symbol and missed it.
- **Endpoint**: `PUT /api/v1/events/subscriptions/{id}` is exercised through MockMvc with mixed IDs. A
  request with any historical ID is refused (400) and nothing is registered.

Not covered: dynamic SQL built from strings outside `instrument` literals (for example, joins through
`instrument_provider_key` or `index_constituent` only), the front end, and any query the review did not
name. Those are classified from their shape, not traced per ID.

## Not covered by this audit

- Scripts and SQL outside `src/main/java`: `scripts/research/next-day-gainers-build.sql`,
  `scripts/research/regime-d5-completeness.sh`, `scripts/e2e/recommendation_browser.py`. Not reviewed.
- UI API handlers that bypass these classes: not searched beyond the `src/main/java` statements above.
- The inherited readers above were classified from their join shape, not from a per-ID trace.
- Watchlists (`WatchlistRepository`) and paper-order readers were not in the statement list above;
  they reach instruments through an ID and are classified as inherited.
- Promotion through validated master ingestion: no caller exists yet.

## Tests

- `HistoricalIdentityScopeIT`: CHECK, loader refusal, explicit promotion, demotion refusal, observation
  key and append-only, live view.
- `LiveReaderIsolationIT`: the identity map for the live loader, the series counts, and the live view
  exclude historical rows.

Also tested (PR #243 review): the subscription endpoint with mixed IDs (`RealtimeSubscriptionScopeIT`),
the diagnostic join by ISIN with a renamed live share and a same-symbol historical row
(`LiveReaderIsolationIT`), the provider-key refusal, and promotion keeping its id, candles and evidence,
and rolling back on failure (`InstrumentLoaderIT`).
