# ADR 0061: Opportunity intelligence workbench and point-in-time evidence view

- Status: Proposed implementation
- Date: 2026-12-01

## Context

Intraday signal candidates are persisted with a review lifecycle. The next operator need is to see
why a candidate exists, what independent evidence was available at its signal time, and what data
is missing. AuraTrade already has an append-only market-context observation ledger and typed
sector, institutional, fundamental and news providers. It also has a NIFTY 50 market-regime
classifier. The UI already uses React Query and Zod-validated backend responses.

## Decision

### Operator information architecture

- Command Center: system-wide health, feeds, freshness, queues and market overview.
- Opportunity Radar: live candidate queue, lifecycle state, signal score and one-click evidence view.
- Instrument Dossier: canonical per-symbol chart, indicators, fundamentals, ownership and news.
- Intelligence Lab: deeper research, source comparison and historical context.
- Decision & Approval: human review and explicit paper-trade approval.
- Portfolio & Risk: positions, exposure, cash, drawdown and trade journal.
- Strategy Intelligence: strategy DNA, backtests, attribution and experiments.
- Agent & Data Operations: agent traces, source health, lag, licensing and audit.

### Evidence presentation

Use a consistent evidence taxonomy everywhere: technical, sector, market regime, institutional,
fundamental, news/event and data quality. Each panel displays AVAILABLE, PARTIAL, STALE,
UNAVAILABLE or QUARANTINED rather than silently treating missing values as neutral. Every evidence
item retains source, source record, revision, event/published/source-available/ingested timestamps,
timestamp quality, schema version and provenance.

### Opportunity context API

The dev-only endpoint `GET /api/v1/opportunities/intraday/{id}/context` builds a point-in-time
bundle using the opportunity's original candle timestamp for the four context providers. The
trading symbol is the subject key for instrument-level observations. The NIFTY 50 regime is
computed from daily candles strictly before the opportunity session date; same-session daily
candles are excluded to prevent look-ahead after the market closes.

### UI

- Add Opportunity Radar as a dedicated primary navigation destination.
- Show candidates in a filterable queue; selecting a row opens the same instrument evidence dossier.
- Use compact metric tiles for signal-time price/VWAP/relative volume.
- Use status-bearing evidence cards for sector, institutional, fundamental and news records.
- Show NIFTY 50 regime separately, including source and as-of date.
- Display raw evidence payload as inspectable, escaped text; do not render provider payload as HTML.
- Poll the candidate queue at a modest interval; context is fetched on selection and cached briefly.
- Do not imply that an evidence score is a probability or a buy recommendation.

## Delivery status

The first implementation slice provides the Opportunity Radar queue, selected-opportunity evidence dossier, point-in-time context API and NIFTY 50 prior-session regime view. Market Pulse heatmaps, sector rotation charts, richer instrument financial charts, news impact analysis and portfolio visual analytics are subsequent UI slices.

## Constraints and caveats

- Context adapters currently read the observation ledger; they do not ingest FII/DII, corporate
  fundamentals, news or sector observations. Empty cards are expected until verified source adapters
  populate the ledger.
- The context endpoint is dev-profile only and is not a production authorization design.
- The first screen is evidence-first and read-only; lifecycle transition controls and paper-trade
  approval remain distinct workflows.
- Market regime is based on the existing close/EMA classifier, not a complete market breadth or
  volatility model. Those require independently verified sources.
- Sector subject keys must be standardized by the source adapters; this implementation queries the
  instrument trading symbol and does not infer a sector mapping.
- No broker orders are created by this work.
