# Simulation: dual datasource

Simulation runs against the isolated transactional database on port 5434 and reads historical candles directly from the existing master on port 5433. The master connection is intentionally not a Spring DataSource bean, so Flyway and the existing transaction manager cannot select it.

## One-time master role setup

Connect to the existing local auratrade database as its administrator (not the simulation database). Create a dedicated login, set its password interactively in psql, and grant only the required reads:

```sql
CREATE ROLE aura_simulation_reader LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
GRANT CONNECT ON DATABASE auratrade TO aura_simulation_reader;
GRANT USAGE ON SCHEMA public TO aura_simulation_reader;
GRANT SELECT ON TABLE public.instrument, public.candle TO aura_simulation_reader;
GRANT SELECT ON TABLE public.nifty500_observation, public.nifty500_observation_member TO aura_simulation_reader;
GRANT SELECT ON TABLE public.regime_snapshot TO aura_simulation_reader;
ALTER ROLE aura_simulation_reader SET default_transaction_read_only = on;
```

In psql use `\\password aura_simulation_reader` to set a strong password without committing it. Ensure the role has no inherited write privileges or CREATE on public. Do not use the normal database owner credentials. The application checks these restrictions on startup.

Set SIMULATION_MASTER_PASSWORD and SIMULATION_DB_PASSWORD in the environment before starting the simulation profile. The existing owner bootstrap credentials are still required for the simulation database. Select a historical symbol and date, check availability, then replay. Missing minute candles block replay; repair the master through the normal data recovery workflow, not the simulation.

## Scope

This slice routes historical replay reads only. The current synthetic instrument identity and experimental research records remain in the isolated database. The virtual market clock and read-only historical membership, intraday evaluation and regime diagnostics are implemented. Automatic full-market replay, canonical recommendation publication and historical news integration remain outstanding. No candle copying or provider API calls occur on this path.

## Run concurrently with normal ingestion

Keep the existing normal backend running on port 8080, with its existing jobs and data feed configuration. Do not stop it when starting simulation. Keep the normal frontend on port 5173. The simulation backend is loopback-only on port 8081 and its own frontend uses port 5174. Use separate terminals and never export the simulation profile into the normal backend's terminal.

In a new PowerShell terminal in the repository root, with the simulation database passwords and owner bootstrap environment variables set:

```powershell
docker compose -f docker-compose.simulation.yml -p auratrade-simulation up -d
$env:SPRING_PROFILES_ACTIVE = "simulation"
.\mvnw.cmd spring-boot:run
```

In another PowerShell terminal in the UI directory:

```powershell
$env:AURATRADE_API = "http://127.0.0.1:8081"
npm run dev
```

Open http://127.0.0.1:5174/v2/market-simulation. Sign in to the isolated simulation account. Keep the normal UI at http://localhost:5173; use different hostnames or browser profiles to avoid sharing host-scoped session cookies between runtimes. The normal UI and backend configuration are unchanged. The simulation guard rejects using port 8080 or normal transactional database credentials. There is no automatic UI mode switch yet. If the normal backend is stopped or its provider is unavailable, ingestion will not continue; verify its health and data freshness independently.

## Historical universe coverage

The owner-only POST /api/v1/operations/simulation/universe accepts {"date":"YYYY-MM-DD"} and returns the most recent 500-member observation known at or before session open, together with its observation timestamp. Instruments without an unambiguous historical identity remain unmapped (null ID). No present-day membership fallback is permitted. Grant the two additional read-only table permissions above on existing installations. This endpoint is a preflight check; it does not start full-market playback or publish recommendations. The stored observation establishes what the platform knew, not a guarantee that exchange membership remained unchanged between observations.

## Historical synchronized window diagnostic

GET /api/v1/operations/simulation/window-preview?windowStart=2026-12-07T04:00:00Z evaluates the existing intraday strategies against historical NIFTY 500 session-to-window candles. Choose an actual covered past session. This reads one bounded window, not future candles, using master instrument IDs only. Missing mappings and gaps are counted as incomplete coverage. Historical UPSTOX REST candle volumes are treated as recorded completed bar volumes, not tick-level evidence. It is an owner-only retrospective diagnostic, not a playback controller, a recommendation publisher, or a paper execution endpoint. The canonical publisher remains gated until local identities, regime evidence and replay timing are integrated.

The historical window diagnostic now includes the prior session's existing canonical NIFTY trend regime snapshot, restricted to snapshots computed by the historical window close. Missing or UNKNOWN regime evidence is explicitly unavailable. Backfilled snapshots computed after the replay timestamp are not treated as contemporaneous evidence. The master role needs SELECT on regime_snapshot. This is a read-only integration; historical regime reconstruction and canonical local recommendation publication are not yet enabled.

## Corporate action knowledge history

Migration V57 records existing adjustment states at migration time and future changes at observation time, including removals. It does not invent historical confirmation times. After the normal master database has applied V57, grant SELECT ON TABLE public.price_adjustment_observation TO aura_simulation_reader. The replay master adapter can read only active factors known by the requested market timestamp, with ex-date no later than that date. Existing PriceAdjustments.apply is the shared calculation for a future historical multi-session series adapter. Current single-session intraday replay does not apply cross-session adjustments. Missing pre-migration history and provider-side retrospective candle revisions remain explicit limitations; an empty factor result is not proof of historical action coverage. Dividend and entitlement processing are not included in this slice.

## Historical company news context

Grant read-only SELECT on public.market_context_observation, public.market_intelligence_event and public.market_intelligence_source_document to the existing simulation reader. GET /api/v1/operations/simulation/news?isin=ISIN uses the existing JDBC context provider against the master at the current virtual market time, with additional ingestion, publication and event-time cutoffs. Missing evidence is unavailable rather than a neutral news signal. This is a context read endpoint, not automatic news replay or a strategy input. Mutable event normalization fields and later revisions can limit historical fidelity; extra filtering is conservative and may omit older eligible revisions. Macro events without an instrument mapping are not yet included. No external feed is called by this endpoint.

## Shared intraday research orchestration

The canonical recorder, publisher, expiry and minute-close invalidation services now depend on the market clock rather than wall time. Production resolves that clock to the existing system clock. The live scheduler uses the shared IntradayResearchPipeline, which also accepts a resolved historical window for a future simulation coordinator. The live-only evaluation and publication HTTP endpoints are disabled in the simulation profile. The historical coordinator must still resolve local instrument identities and persist canonical regime evidence before invoking the shared pipeline. No recommendation is published from the existing historical preview API.

## Canonical full-market replay

Owner-only POST /api/v1/operations/simulation/full-market with {"date":"YYYY-MM-DD","speed":1} starts a regular historical session after verifying all 500 identities, 375 bars per eligible identity and prior regime known at market open. The session is pinned in memory; each synchronized prefix is passed to the existing canonical recorder and publisher. No candles are copied into the transactional database. Local research identities and a copy of the original regime evidence support canonical foreign keys; no provider mapping is created. GET /api/v1/operations/simulation reports fullMarket, canonicalPublished and canonicalExpired. Existing pause/resume/stop controls apply. Use a fresh simulation DB for repeated or earlier sessions because canonical recommendation keys are session-based. Expiry and canonical minute-close invalidation are invoked at replay time. Invalidation reads pinned completed historical evaluation evidence, never a fabricated trade or copied candle table. Tick triggers and performance accounting are not wired on this path yet. No actual trade is submitted. The Market Simulation screen now offers Start NIFTY 500 replay, virtual market time, session progress, canonical publication/expiry counters and the existing recommendation lifecycle panel with one-second refresh. Historical preview panels remain separate. A complete session may be slow and consume substantial disk due to the existing per-window evidence design; requested speed is a maximum, not a guaranteed rate.

For historical use of the current EQ strategy, the isolated replay database may hold a qualified `replay_roster_evidence` record under `NSE_EQ_REGULAR_INTRADAY_V1`. Qualification attaches the exact saved NIFTY 500 observation ID, session date, source URI, SHA-256, independent source-availability evidence and timestamp, and actual capture timestamp. `identities` maps every ISIN in that observation to an object containing its exchange `symbol` and verified `series` for the requested session. Release or modify timestamps alone are insufficient if they cannot establish that the qualified content was available before open. The table is append-only and has no application write endpoint.

The replay records covered EQ members and explicit RR or BE exclusions within the original 500-member roster. Exclusions appear as `SKIPPED` in per-instrument research evidence and contribute to resolved roster coverage. Eligible members still require exactly 375 regular-session minutes, and failing to resolve a member’s dated identity or policy classification blocks replay. A storage key is resolved by exact ISIN and symbol. It supplies the historical candle key, while the qualified source establishes that session’s series. The replay holds only identity rows for excluded instruments and never supplies candle prices for them. The run’s canonical inputs pin the roster and provenance, including both availability and capture time. Without a qualified roster, the pre-existing strict EQ-only replay applies. The live reader still uses its existing universe and coverage requirements.

## Historical research outcome model

The intraday replay pins the first eligible publication revision in the immutable replay signal ledger. Both replay reports read that same signal and its exact revision at the current virtual market time. Older observations without matching revision evidence stay unavailable for attributed results.

CLOSE_ENTRY_OHLC_V1 uses a subsequent, complete, positive-volume minute close within the entry range. Stop and target checks start on the next bar. A gap below the stop uses the observed open. A target uses the target price. If both levels are touched and the bar opened between them, the outcome is ambiguous and its exit price is unavailable. The final complete, positive-volume close can resolve an open position. Replay also records eligible frames with missing evidence or zero volume.

The strategy performance view shows resolved gross outcomes and one-share net modeled outcomes. Both replay views take the same cost, slippage, spread and volume settings. Entry prices above the adjusted entry cap and outcomes without enough volume for one share are excluded from net results. Win rate uses resolved gross outcomes. These are historical research estimates.

## Portfolio capital what-if model

The capital view applies BPS_AND_BAR_VOLUME_V1 to the same ledger. Defaults are ₹100,000 capital, 1% risk per entry, a 20% position cap, five open positions, 5 bps adverse slippage per side, and 1% of observed bar volume. The default fee and full spread assumptions are zero. Adjust them in Market Simulation. The API returns the assumptions and execution policy version for reproducibility.

An entry adds adverse slippage and half the assumed spread to the observed price. An exit subtracts those amounts. Per-side fees apply to the adjusted notional. Quantity is limited by risk, cash, the position cap and the configured share of the recorded volume. Same-minute exits precede entries. An ambiguous or liquidity-blocked exit leaves capital reserved and the exit unresolved. Recalculating the assumptions reads the existing research journal and performs no order writes.


## Minute-close portfolio valuation

Capital what-if results now include minute-close market value, unrealized gross P&L, marked equity, equity curve and sampled maximum drawdown. Marks come from already-processed pinned intraday evaluation evidence, with positive volume and matching close across duplicate evidence. No future candle or carry-forward estimate is used. Missing marks and ambiguous exits produce null equity; any missing required minute makes the sampled maximum drawdown unavailable. Sizing continues to use the prior book-equity policy, not marked equity. This is historical minute-close valuation, not tick-level drawdown or a live brokerage portfolio. Costs on modeled entries/exits are included in cash; hypothetical exit costs on still-open positions are not deducted.

## Swing shadow replay

In Operations, choose the recommendation's session in **End-of-day intelligence**, open **Swing shadow replay** and select **Run swing replay**. The owner-only action freezes the original eligible publication revision, the strategy run, the exact daily inputs and the evaluation cutoff. A later revision does not rewrite an earlier result.

DAILY_PLAN_OHLC_V1 runs the stored trade plan on confirmed regular-session bars that follow publication. Open results display gross realized P&L per original share for partial exits and gross unrealized P&L for the remaining fraction. Missing confirmed bars, zero traded volume, special sessions and known corporate actions stop the usable price sequence. Results show that gap explicitly when it prevents resolution. The independent table shows gross outcomes. The swing capital scenario reads the same saved cutoff and applies BPS_AND_BAR_VOLUME_V1 to whole shares. It sizes entries before applying same-session exit proceeds, shares pinned volume across entries and exits, and allocates entry costs to partial exits.


## Historical regime fallback

Full-market replay first uses the latest prior-session regime recorded by market open. A recorded UNKNOWN or incomplete result blocks replay. If no snapshot was recorded, the existing NiftyTrendMethodology reconstructs from the prior EOD series (same expected-session and minimum-history rules), filtering current stored bar versions by ingested_at <= replay open. Missing dates or insufficient history block replay. The local snapshot uses virtual open as its computed_at for canonical replay ordering, while features record the actual reconstruction timestamp, knowledge cutoff and RECONSTRUCTED_KNOWN_INPUTS provenance. Recommendations include RECONSTRUCTED_REGIME warnings. The existing index methodology reads raw index bars (no share split factors). Current candle storage is not a version archive; a later overwrite can remove earlier known evidence. This mode cannot prove contemporaneous strategy decisions or recover unavailable historical revisions, and does not admit late-backfilled bars. Production remains unchanged apart from additive recommendation provenance metadata.

## Historical corporate-action indicator inputs

The simulation-only EOD history endpoint accepts master instrumentId and lookback (1–1000 expected sessions). It exposes raw and adjusted EOD candles through the previous trading day, with missing session dates, the latest known adjustment observation per effective ex-date and unresolved adjustment status. It uses the shared PriceAdjustments implementation and excludes factors observed after the virtual clock or effective after its session. Same-session intraday candle prices remain raw. Grant SELECT on public.price_adjustment_observation to the simulation reader. This is an input reader for future swing strategy integration, not proof of complete split history. Ledger coverage starts when V57 records observations; current candle versions may already reflect provider restatements. A missing factor is not proof that no corporate action occurred. Dividends, holdings entitlement accounting and canonical swing execution remain outstanding.
