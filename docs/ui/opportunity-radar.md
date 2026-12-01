# Opportunity Radar: interaction and information design

## Purpose

Opportunity Radar is the intraday triage queue, not a trading terminal. It helps an operator identify
new candidates, inspect their evidence at the original signal time, and decide what to review next.

## Queue

- Default sort: newest signal first; filters for lifecycle state.
- Columns: symbol/name, signal type, signal time in IST, signal-engine score, relative volume and state.
- Selecting a row loads the evidence dossier without navigating away from the queue.
- The score is explicitly labelled as a deterministic signal score, not a probability or expected return.

## Evidence dossier

1. Signal facts: close, observed VWAP, reference level, relative volume, signal timestamp and rationale.
2. Market regime: NIFTY 50 classification, source, as-of date and evidence string. Only completed sessions
   before the candidate session are eligible.
3. Context cards: sector, institutional, fundamental and news/event evidence. Each card shows
   availability, source, source record, revision, source-available timestamp, timestamp quality and
   quality status.
4. Evidence payloads are shown as escaped JSON text for inspection. They are never interpreted as HTML.
5. Missing data is a first-class state. An unavailable institutional observation is not a neutral
   institutional score and does not reduce or inflate the signal score.

## Where other data belongs

- Market Pulse: index tiles, market breadth, volatility, sector heatmap and sector rotation.
- Instrument Dossier: candlestick chart, VWAP/EMA/RSI/MACD overlays, delivery/volume profile and
  historical event reactions.
- Intelligence Lab: multi-period fundamentals, valuation, institutional ownership/flows, news impact
  and source comparison.
- Strategy Intelligence: strategy-level equity curves, benchmark-relative returns, drawdown,
  trade attribution, walk-forward results and experiment comparisons.
- Portfolio & Risk: cash, deployed capital, open risk, concentration, realized/unrealized P&L and
  paper-trade journal.
- Operations: provider connectivity, subscription count, tick/candle lag, stale feeds, persistence
  queue depth, failed batches and source licensing/entitlement state.

## Interaction principles

- Every chart and table should expose its as-of time and source.
- Use charts for trends, heatmaps for cross-sectional comparisons, timelines for events and tables
  for exact values.
- Provide drill-down from every aggregate to the underlying instruments and source observations.
- Distinguish live, delayed, stale, partial and unavailable data visually and textually.
- Keep human review and paper-trade approval as explicit, separate steps.
