# ADR 0066: Floating point in the live market-data path

- Status: Accepted
- Date: 2026-12-02
- Related: ADR 0057 (low-latency intraday engine), ADR 0058 (Upstox live feed adapter), ADR 0059 (intraday signal candidates), ADR 0065 (live-candle persistence)

## Context

CLAUDE.md says money is `BigDecimal`, never `double`. The live intraday code added on 2026-12-01 uses
`double` in several places:

- `UpstoxMarketDataFeedClient` decodes the last traded price from the protobuf feed as a 64-bit
  float (`Double.longBitsToDouble` on field 1 of the LTPC message). The provider sends a binary
  double, so the value is already floating point when it reaches us.
- `LiveMarketTick`, `LiveQuoteCache.Quote` and `IntradaySignal` carry prices and ratios as `double`.
- `IntradayCandleAggregator.MutableBar` keeps open, high, low and close as `double` while it builds
  derived bars, and converts back with `BigDecimal.valueOf(double)` when it emits a `Candle`.
- `IntradaySignalEngine` computes VWAP, relative volume and thresholds in `double`.

None of these values reach position sizing, costs, order prices or booked paper trades. Stored
values are converted at the boundary: live candles go to `candle` as `NUMERIC(18,4)` and signals go
to `intraday_opportunity` as `NUMERIC(18,4)` (prices) and `NUMERIC(18,6)` (relative volume).

## Decision

1. `double` is allowed in the live market-data path for **observations and indicator features**:
   decoded feed prices, in-flight bar state, VWAP, relative volume, scores and thresholds. Reason:
   the feed delivers floating point, the path is latency-sensitive (ADR 0057), and these values only
   rank or describe, they do not move money.
2. Values cross into `BigDecimal` before they are stored, validated as candles, or shown as a price.
   Storage stays `NUMERIC`.
3. `double` stays **forbidden** for anything that books or sizes money: paper fills, costs, P&L,
   position size, stop and limit prices on orders, budget and spend. Those stay `BigDecimal`
   (or paise as `long` where ADR 0024 already does that).
4. Do not round-trip a value that is already `BigDecimal` through `double`. Follow-up: in
   `IntradayCandleAggregator`, derived bars are seeded from minute candles that are already
   `BigDecimal` (`minute.open().doubleValue()` and so on). Keep those as `BigDecimal` so a derived
   bar repeats its minute bars' prices exactly.

## Consequences

- A live price can differ from the exchange tick in the last binary digit until it is stored as
  `NUMERIC(18,4)`. For prices of this size that error is many orders of magnitude below 0.0001, so it
  does not change a value stored or shown at four decimals.
- Reviewers have a rule to check: `double` in `paperbroker`, `backtest` sizing and costs, or
  `llmgateway` budget code is a defect.
- Follow-up (backlog): an ArchUnit rule that forbids `double` fields and parameters in the
  `paperbroker` package, and the aggregator change in point 4.
