# ADR 0081: Manual paper buys from the Radar, stock page and watchlist

- Status: Accepted (owner request 2026-12-03)
- Date: 2026-12-03
- Related: ADR 0005 (paper first, a human approves every trade), 0024 (paper trading), 0075
  (watchlists per paper account), 0076 (autonomy)

## Context

Until now every paper BUY was a proposal from an account's strategy, approved by the owner before
09:15 IST. The owner wants to buy a share they found on the Opportunity Radar, the stock page or a
watchlist directly, choosing the paper account the way the watchlist toggle does.

## Decision

1. A **Buy (paper)** button on the Radar detail panel, the V2 stock page and each watchlist row.
   It lists the active paper accounts and the owner picks one; on a watchlist row the account is
   that watchlist's.
2. `GET /api/v1/paper/accounts/{id}/manual-buy?symbol=` previews the order in Java and changes
   nothing: the latest stored close, an ATR stop at the account's multiple, the suggested quantity
   (the least of the account's risk per trade, its position cap and the cash not committed to
   approved buys), free slots, the fill date (today before 09:15 IST on a trading day, else the
   next trading day), **blockers** (inactive account, unknown or inactive share, no bar or too
   little history, already held, an open order for the same open, no free slot, not enough cash,
   decision window closed) and **warnings** (the account's regime filter says no; prices older
   than the session before the fill).
3. `POST /api/v1/paper/accounts/{id}/manual-buy` re-runs the preview, refuses on any blocker, and
   records a BUY with reason `MANUAL`, approved at once by the owner, for 1 up to the suggested
   quantity and an optional limit price. It fills at the open like any approved entry, with the
   preview's stop, and is then managed by the account's exits (stop, holding limit).
4. Warnings do not block, but the UI requires "Buy anyway" first, and the order's detail records
   what was acknowledged.
5. The strategy's entry proposals now count approved buys for the next open (manual ones
   included) against the account's maximum positions.

Owner's choice: any account may take manual buys. The orders carry reason `MANUAL`, so they can be
told apart, but a strategy account's results then include the owner's picks. A dedicated account
keeps a strategy's forward test clean.

Paper only. Nothing is sent to a broker; agents still never place orders (ADR 0005).

## Consequences

- Performance and go-live views include manual trades in the account's totals; splitting them out
  by reason is a later step.
- A manual buy sized at the signal-day close may fill fewer shares at the open if cash is short:
  the fill already caps quantity to cash.
