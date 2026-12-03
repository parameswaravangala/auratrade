# ADR 0075: Move watch (likely to move, no direction)

- Status: Accepted (owner decision 2026-12-03)
- Date: 2026-12-03
- Related: ADR 0020 (screener and guards), 0044 (selection), 0056 (live feed), 0059 (intraday
  candidates); research `docs/research/2026-12-03-next-day-top-gainers.md`

## Context

The owner asked whether next-day top-10 gainers can be predicted. The 2026-12-03 study
(2,150 sessions, about 1,211 liquid shares a day) found no tradable direction signal in daily
bars. It did find a stable *movement* signal: the most volatile tenth of shares by 20-day
volatility of daily returns was 2.8 times as likely as a random share to be a next-day top-10
gainer and 3.7 times as likely to be a top-10 loser. The lift was the same in 2018-22 and
2023-26. A list built on it is useful for watching and sizing, but it would mislead if anyone
showed it as "likely gainers".

## Decision

1. `screener.MoveWatchService` ranks guarded shares (the screener's STALE, SHORT_HISTORY,
   ILLIQUID under INR 1 crore, and POSSIBLE_CORPORATE_ACTION guards, 61 sessions) by the sample
   standard deviation of the last 20 close-to-close returns. Plain Java, BigDecimal, no LLM.
2. It is **not a `Screen`**. Screens feed backtests, selection and paper trading as entry
   signals; the move watch must never reach them. It has no score and no direction.
3. Each row also carries facts the study measured separately, as notes, not filters:
   `CLOSED_AT_HIGH_AFTER_RISE` (up 4.5% or more and closed at the high: in the study the
   next-day gain came almost entirely in the opening gap, and from the open the average was
   negative), `CLOSED_NEAR_LOW` (bottom tenth of the day's range: more often a top loser),
   `VOLUME_SPIKE` (3x the 20-session average).
4. Dev endpoint `GET /dev/screener/movers?asOf=&limit=20` (at most 50). The response carries a
   `basis` sentence saying it predicts movement, not direction. A full pass over every share
   takes about a minute, so the top 50 for a session is computed once (warmed in the background
   at startup) and kept in memory until a newer session is asked for. A same-day history re-sync
   (ADR 0068) is not picked up until the next session or a restart. The UI shows it in the Stock
   scanner under that label.
5. It is an end-of-day list for the next session. A live overlay (today's move against the
   share's usual range, from the NIFTY 500 live feed) is a separate later step. Intraday
   prediction needs months of 1-minute history and is untested.

## Consequences

- An honest watchlist for the next session, measured against history.
- The notes mention price-band behaviour inferred from data (closes clustering just below +5%,
  +10% and +20%). The exchange's band rules have not been checked at the source; no rule here
  depends on them.
- Survivorship bias in the study (delisted shares missing) may overstate the lift somewhat.
