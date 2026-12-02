# ADR 0070: Market overview from stored end-of-day index and share candles

- Status: Accepted
- Date: 2026-12-02
- Related: ADR 0017 (scheduled jobs), ADR 0025 (EOD from quote snapshots), ADR 0048 (market
  regime filter), ADR 0068 (corporate actions), ADR 0019 (web UI)

## Context

The V2 Intelligence Center (design reference supplied by the owner on 2026-12-02) shows a header
ticker (NIFTY, BANKNIFTY, INDIA VIX), key indices with sparklines, a market regime with a
"confidence" and a checklist, a market story with tags, sector leadership and market breadth. Only
NIFTY was stored, so these panels said "Not connected" or "Not available". The reference also
shows numbers we cannot back: a regime "confidence 87%", a per-stock "confidence 91%", earnings
counts and a macro event (RBI) tag.

## Decision

1. **Context indices in the EOD job.** `auratrade.jobs.eod-candles.context-indices` lists optional
   indices (today BANKNIFTY, INDIA VIX, NIFTY MIDCAP 100, NIFTY SMLCAP 100 and ten sector indices).
   They load after the shares and benchmarks, from history plus the quote snapshot for the last
   session. A failure is listed in the run detail and never fails the run; benchmarks stay
   required. An index with no stored history is loaded from `context-history-from` (default
   2019-01-01) on its first run, so adding one needs no manual backfill. Before 2018-12 Upstox
   returns duplicate daily bars for some indices (seen on NIFTY AUTO), which the validator
   rejects, hence 2019.
2. **`GET /api/v1/market/overview`** (`overview` module, read-only) computes from stored candles:
   - indices: last close, change, change %, last 30 closes;
   - sectors (`auratrade.overview.sectors`, `Label=SYMBOL`): one- and five-session change, close
     above EMA50, best first;
   - breadth on the regime index's session over today's listed shares of the configured series
     (fund units excluded): advances, declines, unchanged, and shares above their 50-session
     average; a one-day move over 40% is skipped as a possible corporate action;
   - regime: the ADR 0048 label, unchanged, plus six conditions (NIFTY above EMA 20, 50 and 200;
     at least 50% of shares above their 50-day average; at least half the sector indices above
     their EMA50; INDIA VIX at or below its one-year median). Each is met, not met, or unknown
     when its input is not loaded. The UI shows "conditions met", a count, not a probability.
   - story: a headline, body and tags written by code from those numbers. No language model, so
     nothing in it can be invented or injected.
   - market status from the trading calendar and clock (pre-open, open, closed, non-trading day).
   The result is reused for 10 minutes (the breadth query takes about 2 s).
3. **Not shown**, because no source backs them: confidence percentages, earnings catalysts and
   macro events. Per-stock "confidence" is replaced in a later slice by the tag's measured
   historical hit rate (ADR 0067 results), labelled as such.

## Consequences

- The header ticker, Key Indices, regime checklist, Market Story, Sector Leadership and Market
  Breadth show real end-of-day data. Everything is end of day; the UI labels it so.
- The nightly EOD run makes about 14 more history calls, plus the indices in the snapshot call.
- Breadth uses raw closes and today's share list (survivorship), as the caveats say.
- An LLM-written story can come later (B-041), with every number checked against this fact sheet.
