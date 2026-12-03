# ADR 0075: Watchlists per paper account

- Status: Accepted
- Date: 2026-12-03

## Context

The owner had no way to keep a share found on the Opportunity Radar or a stock page: the "Add to
Watchlist" button was disabled. The owner decided (2026-12-03) that watchlists and portfolios belong
to a paper account, not to the platform. Several accounts will run side by side (account 1 with
human approval, autonomous accounts later), and the owner monitors all of them.

## Decision

1. Migration V25 adds `watchlist` (one per paper account, created on first use) and `watchlist_item`
   (share, when and by whom it was added — `OWNER` or `AUTO` — where from, the latest stored close
   and the radar's score and tags at that moment, and an optional note of at most 500 characters).
2. Module `watchlist` (`WatchlistService`, `WatchlistRepository`, pure `WatchlistView`). It reads
   candles, the stored discovery ranking and the live quote cache; it never proposes or places an
   order, and nothing in trading depends on it.
3. API, dev profile only like the rest of the paper API until authentication exists:
   `GET /api/v1/paper/accounts/{id}/watchlist`,
   `POST /api/v1/paper/accounts/{id}/watchlist/items` (`{symbol, from, note}`),
   `DELETE /api/v1/paper/accounts/{id}/watchlist/items/{instrumentId}`. Unknown account or share:
   404; already listed or the list is full (200 shares): 409.
4. "Since added" is measured from the bar of the session the share was added in, read from the same
   split- and bonus-adjusted series as the latest close, so a later split is not shown as a loss.
   The stored `added_close` is kept as recorded. A share with no bars is listed with nothing
   computed rather than zero.
5. Live prices come from the Upstox feed's quote cache (NIFTY 500 only, `double`, ADR 0066) and are
   shown only when fresh; they are never booked.
6. UI: a toggle on the Opportunity Radar's detail panel and the V2 stock page (one checkbox per
   account when there are several), and a Watchlist tab on V2 Paper Trading for the selected
   account.

## Consequences

- Every test that truncates `instrument` or `paper_account` also truncates the two new tables.
- Automatic additions and removals for autonomous accounts (`added_by = 'AUTO'`) come with the
  autonomy switch; they will never remove a share the owner added.
- Alerts on watchlist shares wait for the alert channel decision (B-027).
