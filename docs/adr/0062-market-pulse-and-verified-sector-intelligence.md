# ADR 0062: Market Pulse and verified sector intelligence

- Status: Proposed
- Date: 2026-12-01
- Scope: index overview, breadth, volatility, sector heatmap and rotation

## Context

AuraTrade needs a market-wide view separate from the Opportunity Radar. Market Pulse is the first stop for understanding the current market regime and where participation is broadening or narrowing. Every value must be traceable to stored market data and carry an explicit source and as-of timestamp.

## Decisions

1. Read index and constituent data from the canonical instrument and candle stores. Do not create a parallel market-data store.
2. Identify indices by the instrument master segment `INDEX`; use provider-key mappings for provider-specific identity. Never hardcode provider instrument keys.
3. Show index level, absolute/percentage move, session range, volume (where meaningful), and data freshness. The latest completed daily candle is the baseline; intraday values are only shown when the configured live feed has a verified, fresh observation.
4. Calculate realized volatility from a documented rolling return window. Treat INDIA VIX as a separate implied-volatility measure when its instrument and feed are available. Never substitute realized volatility for VIX.
5. Sector heatmap and rotation use sector index candles, with 1D/1W/1M returns and relative strength versus NIFTY 50. Rotation is descriptive, not a prediction.
6. Market breadth requires a verified, effective-dated constituent-to-sector membership source. Until that mapping is populated and quality-checked, show breadth as unavailable with a reason; do not infer membership from today's constituents or sector labels.
7. Every aggregate carries coverage counts, missing-data counts, source, interval, last observation time and calculation time. Stale or partial data is visually distinct from live data.
8. No external API is assumed to provide all inputs. Sector index candles, index constituents, India VIX and market-wide constituent candles are independently sourced and independently health-checked.

## First implementation slice

- Read all current NSE index instruments and their most recent daily candles.
- Add NIFTY 50 benchmark context and rolling realized volatility from its stored daily series.
- Add sector index performance for 1D, 1W and 1M windows, with relative strength versus NIFTY 50.
- Add a Market Pulse page with index tiles, volatility card and sector heatmap/rotation table.
- Keep breadth explicitly unavailable until point-in-time membership ingestion is delivered.

## Follow-on verified breadth slice

- Introduce an effective-dated sector membership model with source, source record, published/available timestamp, effective-from/to, ingestion time and quality status.
- Ingest constituents from a verified/licensed provider and retain revisions rather than overwriting history.
- Calculate advances/declines, unchanged, advancing/declining volume, and sector breadth only for a complete, timestamp-valid universe.
- Display coverage denominator and refuse to present a breadth percentage when coverage is below the configured quality threshold.

## API and UI contract

- The Market Pulse API is read-only and returns an explicit `asOf`, `source`, `interval`, `freshness`, and coverage object for every section.
- Missing sections use `UNAVAILABLE` plus a machine-readable reason; they are never represented as zero.
- UI sections drill down to their contributing index/instrument observations.
- Calculated values include the calculation window and benchmark definition.
- No order, paper trade, or strategy activation is triggered by Market Pulse.

## Validation

Tests must cover missing index candles, stale feeds, partial sector coverage, missing benchmark history, after-close availability, market holiday gaps, and point-in-time membership revisions.