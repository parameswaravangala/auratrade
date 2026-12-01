# Market Pulse — UI and data contract

## Purpose

Market Pulse answers four questions quickly:

1. What is the broad market doing?
2. Is participation broad or narrow?
3. Which sectors are leading or lagging?
4. Is volatility expanding or contracting?

It is a market overview, not a stock-picking or order-entry screen.

## Layout

### 1. Market header

- NIFTY 50, NIFTY BANK, NIFTY IT and other available major indices.
- Last value, absolute move, percentage move and last update time.
- Separate live/delayed/stale/unavailable state.
- Display the selected session date and the source.

### 2. Market breadth

- Advances, declines, unchanged and advance/decline ratio.
- Advancing and declining volume.
- Breadth by sector.
- Always show eligible constituents / expected constituents and coverage percentage.
- Until verified point-in-time membership exists, show an explicit unavailable panel. Do not use a guessed NIFTY 500 membership list.

### 3. Volatility

- INDIA VIX as implied volatility when a verified VIX instrument/feed exists.
- NIFTY realized volatility as a separately labelled rolling return statistic.
- Window, annualization convention, source and as-of time visible on the card.

### 4. Sector heatmap and rotation

- Sector index tiles coloured by 1D performance; colour is never the only encoding.
- Toggle 1D / 1W / 1M return.
- Rotation table: sector, return, relative strength vs NIFTY 50, trend state and freshness.
- Clicking a sector opens its index and constituent drill-down when verified membership is available.

## Interaction and trust

- Every tile and chart exposes source, interval, as-of, freshness and coverage.
- Aggregate → index → source candle drill-down.
- Partial, stale and unavailable data remain explicit.
- Do not label EOD candles as live.
- Do not label simple rolling return volatility as INDIA VIX.
- No buy/sell recommendation, paper trade or broker action from this page.

## Initial delivery boundary

The first delivery uses stored index candles for index tiles, sector performance and NIFTY realized volatility. Breadth stays unavailable until a verified, effective-dated membership source has been ingested and validated.