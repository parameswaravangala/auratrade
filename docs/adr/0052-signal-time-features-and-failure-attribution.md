# ADR 0052: Signal-time feature snapshots and descriptive failure attribution

- **Status:** Accepted
- **Date:** 2026-11-30
- **Decision owners:** AuraTrade

## Context

The strategy gate already retains closed-trade outcomes, exit reasons, holding periods and P&L. Those describe where losses occurred, but cannot test whether entry-time market conditions were associated with the outcome. Reconstructing features later from current data risks look-ahead and indicator-definition drift.

## Decision

1. Capture an immutable, versioned feature snapshot when each strategy signal is evaluated, using only candles and benchmark observations available through that signal session's close.
2. Carry the snapshot with the signal through portfolio admission and into the resulting closed trade. The snapshot is attached before the next-session entry fill; it is not recalculated from entry-day or exit-day data.
3. The initial schema is `ohlcv-v1` and records signal score, 20/60-session return, RSI(14), volume versus prior 20-session average, ATR(14) as a fraction of close, distance from the 252-session high, distance from SMA20/SMA50, benchmark 20-session return, relative strength versus benchmark, and a benchmark SMA200 regime label.
4. Missing history is represented as null / UNKNOWN. No feature is imputed, and cohorts expose unavailable observations rather than silently dropping them.
5. The failure analyzer reports descriptive cohorts by RSI, volume ratio, entry extension versus SMA20 and market regime, alongside the existing exit-reason and holding-period cohorts.
6. Signal-time feature cohorts are evidence of association in the tested sample only. They are not causal explanations, forecasts or trading instructions.

## Boundaries and follow-up

- The first slice uses daily OHLCV and the configured benchmark only. Sector breadth/relative strength, fundamentals, institutional ownership/flows, corporate announcements, news sentiment and macro-event context require independently timestamped, licensed data sources and are not inferred from price bars.
- This slice carries snapshots through the historical strategy-gate simulation and its persisted execution-job result. It does not yet create a durable per-signal feature warehouse for live paper accounts; that requires a separate additive migration and paper-order/position integration.
- Existing historical validation reports remain readable: the UI schema defaults newly introduced cohort arrays to empty when reading older reports.
- Any future feature definition change must increment the snapshot version and preserve the prior definition for reproducible historical comparisons.

## Consequences

The gate can compare realized outcomes against entry conditions without using future bars. The report becomes more diagnostic, while interpretation remains bounded by the existing survivorship, corporate-action, liquidity and data-quality caveats.
