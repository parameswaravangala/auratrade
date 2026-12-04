# ADR 0084: Separate swing and intraday intelligence on the NIFTY 500

- Status: Proposed (owner direction 2026-12-04; built slice by slice)
- Date: 2026-12-04

## Context

The owner wants swing trading and intraday trading. Both need dynamic suggestions, risk alerts and
new opportunities from real-time data, and each needs its own intelligence for finding the best
shares. The first target is the NIFTY 500 for both styles.

What exists:

- **End of day.** The Radar (stored discovery ranking, ADR 0067, 0071) and the screens (ADR 0020).
  Portfolio backtests cover the screens only (ADR 0022, 0023). The Radar is an entry source since
  ADR 0083.
- **Live.** The Upstox live feed over the NIFTY 500 (ADR 0056 to 0058): 501 constituents, 495
  mapped on 2026-12-04. One-minute live candles (ADR 0065). Intraday signal candidates
  (ADR 0059): opening-range breakout, VWAP reclaim and failed breakout. Their lifecycle is in
  ADR 0060.
- **History.** One-minute history from 2022-01 (ADR 0078).

Upstox limits, from its developer documentation read 2026-12-04 (market data feed V3, rate
limiting, OHLC quote V3):

- 2 feed connections per user.
- Full mode: 2,000 instruments alone, 1,500 when combined with another mode.
- Quotes: 500 instruments per call; 50 calls a second, 500 a minute, 2,000 per 30 minutes.

The NIFTY 500 plus a few holdings fits in Full mode. A market-wide intraday scan is not needed for
this first target.

Gaps found on 2026-12-04:

1. **Late stops.** Paper stops act a session later than the backtest. The backtest closes at the
   stop when the low reaches it, or at the open on a gap. Paper proposes a SELL in the evening and
   fills it at the next open.
2. **Holdings without live prices.** Live prices exist only for NIFTY 500 holdings: on 2026-12-04,
   9 of auto-swing-1's 10 approved buys had none.
3. **No live alerts** of any kind.

## Decision

Build two intelligence engines with different horizons, data and rules over one shared live
feed. They share infrastructure, not logic. Each has its own scoring, alerts and evidence.

| | Swing intelligence | Intraday intelligence |
|---|---|---|
| Horizon | Days to weeks (holding limit up to 120 sessions) | Minutes to hours; flat by the close |
| Selection | End of day: the Radar or a screen, only NIFTY 500 members | Live: completed one-minute candles of NIFTY 500 members |
| What makes a share best | Trend, relative strength over 60 to 126 sessions, breakout or pullback setup, liquidity (Radar composite) | Today's setup (opening range, VWAP, gap), relative volume against the same minute of past sessions, strength against Nifty today, liquidity |
| Live role | Confirms or warns about an end-of-day pick. Never picks a new share on its own | The live data is the signal |
| Risk alerts | Holding near or at its stop; gap down beyond one ATR; a fall of two ATR in the day; heavy volume against the position; Nifty losing its regime in the day | Signal failed (back below the range or VWAP); stop near or hit; time stop; daily loss limit near |
| Opportunity alerts | A Radar top-20 share crosses its trigger (prior high) on volume running at least 1.5 times its usual pace for the time of day | A signal is qualified (lifecycle, ADR 0060) and ranks in today's intraday top list |
| Exits | Stop booked as in the backtest from the day's bar; holding limit | Stop, target or signal failure on completed one-minute bars; forced square-off before the close |
| Booking money | End-of-day bar, exact decimals (unchanged) | Completed one-minute bars, checked after the close against Upstox minute history (an exception to booking from the end-of-day bar, decided here) |
| Evidence before autonomy | Screen backtests exist; the Radar forward test runs on paper | Backtests on stored minute history, then a pre-registered gate (ADR 0042, 0045) |

Common rules:

- **Trading style per account.** Each paper account sets a style, `SWING` or `INTRADAY` (owner
  direction 2026-12-04).
  - The style decides which strategies the account may choose:
    - a swing account picks a screen or the Radar;
    - an intraday account picks an intraday strategy, which is a set of signal types with their
      entry, stop, target and square-off rules.
  - The style also decides which intelligence, alerts, exit rules and money booking apply.
  - The style is part of the versioned settings (ADR 0079 slice 5). Changing it is allowed only
    while the account holds nothing and has no open orders, so swing and intraday positions never
    mix in one account.
  - Existing accounts are `SWING`.
- **Universe.** NIFTY 500 membership comes from `index_constituent`, the latest snapshot. Each
  account sets its own universe (`ALL` or `NIFTY500`). Account 1 keeps `ALL`, because its written
  go-live criteria were set on that universe. auto-swing-1 moves to the Radar with `NIFTY500`.
- **Feed coverage.** The live feed subscribes to the NIFTY 500, plus every paper holding and
  approved order, so a holding outside the index still gets live prices and risk alerts. Full mode
  stays under 1,500 instruments.
- **Alerts.**
  - Alerts are notifications (`platform.notifications`) with a kind, the share and the numbers
    behind them.
  - Each alert fires once per share, kind and session, so the list stays short.
  - V2 shows an alert feed.
  - Alerts are research, never approvals. No alert creates an order on its own.
- **Code computes, the LLM explains.**
  - Scores, levels and alerts are plain Java.
  - The local LLM may explain an alert on request, from computed facts only.
  - News and model output stay untrusted (case n21).
- **Approximate live data.** Live observations remain approximate (ADR 0066) and are labelled so.
  The observed VWAP is approximate (ADR 0059).
- **Autonomy.** Autonomy stays paper-only. An intraday autonomous account needs its gate passed
  first.

## Plan (each slice is its own PR, verified before the next)

1. **Swing risk.**
   - Book stops from the day's bar as in the backtest.
   - Add the per-account style (`SWING`, `INTRADAY`) and universe.
   - Widen feed coverage to holdings and approved orders.
   - Add live risk alerts for holdings and the V2 alert feed.
2. **Swing opportunities.** The live overlay on Radar candidates (trigger, volume pace, strength
   against Nifty) and new-opportunity alerts.
3. **Intraday intelligence.**
   - A volume profile by time of day, from minute history.
   - An intraday ranking of NIFTY 500 signals, with the context attached.
   - Intraday alerts.
4. **Intraday paper account.**
   - Same-day positions, fills from one-minute bars, forced square-off and intraday costs.
   - The square-off time and Zerodha's intraday charges are to be verified at the source before
     this slice.
5. **Intraday evidence.** A one-minute replay backtest of the intraday rules on NIFTY 500 minute
   history, then the pre-registered gate.

## Consequences

- Swing results become comparable with the backtest once stops are booked the same way.
- Intraday suggestions have no evidence until slice 5. Until then they are labelled research
  candidates.
- Live intelligence needs the app running in market hours (always-on stack) and a valid Upstox
  access token. How often the token must be renewed is not verified here.
- A full-market intraday scanner is deferred. It would need a quote-snapshot funnel, because the
  feed can't carry every share in Full mode.
