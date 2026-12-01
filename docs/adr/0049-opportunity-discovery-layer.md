# ADR 0049: Opportunity discovery independent of trade approval

- Status: proposed implementation on `feature/discovery-intelligence-v1`
- Date: 2026-11-30

## Context

The current selection path only promotes a share when at least one strategy is both PASSED and
included in the configured approved-strategy set. That is appropriate for trade readiness, but it
hides early opportunities while strategies are still being validated. Discovery and execution
readiness answer different questions and must not share one hard gate.

## Decision

Add a separate, dev-only OHLCV discovery pass:

- `GET /dev/discovery?asOf=YYYY-MM-DD&limit=30` runs across the same active company-share universe
  and uses the existing freshness, liquidity, history and possible-corporate-action guards.
- The discovery score is independent of the pre-registered strategy pass gate. It ranks research
  candidates; it does not create orders, proposals or paper positions.
- The initial technical score uses 20-session momentum (10%), 60-session momentum (15%), trend
  alignment (20%), volume expansion (15%), 52-week-high proximity (15%), 60-session relative
  strength (15%) and benchmark trend (10%). Weights are normalized over available measurements.
- Strategy-pattern tags are descriptive matches, not approved strategy signals.
- Fundamentals, institutional flows, company/sector news, historical event reaction and sector
  relative strength are explicitly reported as unavailable until verified data connectors exist.
  Missing factors are never imputed as zero or represented as known.
- All input series are bounded by the requested as-of date. The endpoint must be used with local
  historical data for point-in-time replay; a current universe is not a survivorship-free universe.

## Consequences and limitations

- The existing `/dev/selection` and its trade-readiness gate remain unchanged.
- Discovery currently uses technical/benchmark data only. The proposed six-factor intelligence
  layer is not complete until licensed, timestamped fundamentals, institutional, news, sector and
  event-history inputs are integrated.
- Initial weights are transparent hypotheses, not tuned parameters. Validate them with walk-forward
  and out-of-sample testing before relying on the ranking.
- The current market-data schema has no corporate-action-adjusted OHLCV or historical point-in-time
  universe. The existing split-sized-move guard reduces one class of false signals but does not
  remove survivorship or adjustment bias.
- A November 27, 2026 replay must use the local candle store and compare its output with November 30
  outcomes only after candidates have been frozen. Do not use November 30 closes to rank November 27.
