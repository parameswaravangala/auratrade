# ADR 0068: Sources for corporate actions and delisted shares

- Status: Accepted
- Date: 2026-12-02
- Related: backlog B-020 (corporate-action adjustment), priority 8 (delisted instruments), ADR 0016,
  ADR 0021, ADR 0039, data-source register S-01 to S-07

## Context

Every backtest and gate report carries two caveats that can flip a verdict: prices are not
adjusted for corporate actions, and the universe is today's listed shares (survivorship bias).
Before building a fix we checked the free sources at the source on 2026-12-02.

What we found:

1. **Our stored candles are raw.** Split-sized one-day drops exist in `candle` (source UPSTOX), for
   example TECHM 1,854.70 to 907.00 on 2026-11-27 and VEDL 773.60 to 271.55 on 2026-04-30. The
   Upstox v3 historical page does not say whether candles are adjusted; our data shows they are not.
2. **Upstox has a corporate-actions endpoint**, `GET /v2/fundamentals/{isin}/corporate-actions`
   ([docs](https://upstox.com/developer/api-documentation/get-corporate-actions/)): dividends,
   bonus issues, splits and rights, with ex-date and ratio. It works with our Analytics token.
   Tested 2026-12-02:
   - TECHM returned a 1:1 bonus with ex-date 30 Nov 2026. Our candles halve on 27 Nov. The dates
     disagree; which is right is not verified.
   - VEDL returned only dividends, nothing for the 2026-04-30 drop. The endpoint's stated scope
     does not include demergers or other actions.
   - Four split-sized drops from 2021 to 2022 (DRCSYSTEMS, BSHSL twice, AJOONI) returned no events
     at all. The endpoint holds recent events only, so it cannot adjust our 2019 to 2023 history.
3. **Upstox has no delisted equities.** The instruments page says the BOD file "will not include
   delisted stocks or expired contracts". The expired-instruments API covers derivatives only and
   needs an Upstox Plus plan.
4. **Upstox usage policy** ([api-usage-policy](https://upstox.com/developer/api-documentation/api-usage-policy/)):
   market data is for the account holder's private use; storing it locally is allowed for private
   use; showing it to other users is not, even on paper-trading platforms. Phase 1 is personal, so
   this fits; it confirms risk R-01 for any SaaS phase.
5. **NSE website terms** ([Terms of Use](https://www.nseindia.in/static/nse-terms-of-use), updated
   29/10/2025, read in a browser because automated fetches timed out):
   - "User is prohibited to conduct any systematic or automated data collection activities"
     (scraping, data mining, extraction, harvesting).
   - Content may not be used "for any gaming, virtual trading or simulation activities".
   So scheduled downloads of NSE's corporate-actions files or bhavcopy archive are not allowed, and
   backtests or paper trading on that content are excluded too.

## Options

| Option | Corporate actions | Delisted shares | Cost | Automated | Quality |
|---|---|---|---|---|---|
| A. Infer from our own prices | yes: gaps matching split or bonus ratios | no | free | yes | inferred; misses demergers and odd ratios; can mistake a real crash |
| B. Upstox endpoint, forward from now | yes, recent events | no | free | yes | official-looking, but the TECHM date disagrees |
| C. NSE research data application (S-06) | maybe | maybe | unknown | no (application) | exchange |
| D. Licensed vendor or NSE Data & Analytics (S-07) | yes | yes | paid, quote needed | yes | exchange |
| E. Scrape NSE | | | | | **excluded by NSE's terms** |

## Decision

The first plan (Upstox events plus inference) changed after one more check the same day:

**Upstox serves history adjusted for splits and bonuses as of the day it is asked; it does not
adjust for dividends.** Asked on 2026-12-02, Upstox returned TECHM's 2026-11-26 close as 927.40
and volume 4,286,808. We had stored 1,854.70 and 2,143,404 for that day before the bonus: exactly
double the price and half the volume. Across TECHM's 2026-10-23 dividend the ratio stays 0.5000.
VEDL's 2026-04-30 gap is in Upstox's own history too.

So our raw gaps come mostly from our own appends: the EOD job adds new sessions and never re-reads
old ones, so bars stored before an event keep the old scale.

1. **Re-sync first.** A daily job `price-adjustments` (20:00 IST, after the EOD candles and before
   paper trading) scans every share for deep opening gaps (open at 70% or less of the previous
   close). For each gap not checked before, it asks the provider once for the session before the
   gap. If the provider's close differs from ours by more than 2%, the share's whole stored range
   is re-loaded from the provider (validated like any ingestion) and scanned again. At most 300
   provider checks per run.
2. **Infer only what the provider still shows.** `SplitDetector` classifies each remaining gap:
   - ACTIVE: the open is within 4% of a standard split or bonus factor (1/2, 1/3, 1/4, 1/5, 1/10,
     2/3, 2/5), the close stays within 15% of it, and median volume over the next 20 sessions
     reaches at least 75% of the expected 1/factor;
   - PENDING: fewer than 3 sessions since the gap;
   - UNCONFIRMED: the ratio matches but volume does not confirm it;
   - UNMATCHED: no standard ratio, or the close does not hold (demergers, rights issues, crashes).

   Rows live in `price_adjustment` (V22). A human can set a row ACTIVE or REJECTED with a note
   (`POST /dev/marketdata/adjustments/review`); reviewed rows are never overwritten.
3. **Apply on read.** `CandleSeriesReader` multiplies prices before the ex-date by ACTIVE factors
   and divides volume by them, only for ex-dates on or before the read's as-of date, so a backtest
   never sees an event from its future. `raw()` reads stored prices. Indices are not adjusted.
   `auratrade.marketdata.adjust-prices` (default true) turns it off.
4. **Dividends are not adjusted**: NIFTY 50 is a price index, and the provider does not adjust
   them either.
5. **The Upstox corporate-actions endpoint is not used for factors.** Of 15 deep gaps in the last
   18 months only TECHM's bonus appeared, three days off our price gap, and MONEYBOXX's bonus was
   dated two months after its gap. It may serve later as a review aid.
6. **Survivorship: no free automated source exists.** The founder decides on C (apply to NSE) or
   D (paid quote). No spending without approval.
7. **Compliance follow-up:** `scripts/calendar/probe-nse-trading-days.sh` reads NSE's bhavcopy
   archive for calendar reconciliation. Under the terms above that is automated collection.
   Review the script and the runbook before the 2027 calendar load (R0-03).

## Consequences

- First run on real data (2026-12-02, 2,433 shares, 142 s): 143 gaps checked with the provider,
  one re-scaled (TECHM, re-synced); of the 142 the provider also shows, 22 ACTIVE, 31 UNCONFIRMED,
  89 UNMATCHED.
- Research reads (screener, discovery, backtests, gate, selection) and paper trading's indicators
  see adjusted history. The latest bar is always the raw traded price, so paper fills are
  unchanged; the V11 guard still holds exits across a gap.
- Re-syncs rewrite stored history with the provider's own adjusted history, validated before
  storing; nothing is invented.
- UNCONFIRMED and UNMATCHED gaps stay unadjusted until reviewed; the 40% guard stays.
- Survivorship bias remains the largest known flattering bias in momentum results.
