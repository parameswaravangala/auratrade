# ADR 0076: Autonomy switches and the owner console

- Status: Accepted
- Date: 2026-12-03

## Context

The owner wants to watch, for a few days, how paper trading behaves when nobody approves each order,
for swing trading now and intraday later. The owner decided (2026-12-03) that accounts are the unit:
each paper account has its own portfolio, watchlist and mode; the platform owner sees and manages
all of them; one global switch can stop every autonomous account at once. Account 1
(`relative-strength-1`) keeps human approval (ADR 0005, ADR 0024). Shadow accounts (ADR 0074) are
research-only and already trade without approval; this ADR does not change them.

## Decision

1. Migration V26 adds `autonomy_master` (a single row, seeded off), `paper_account_autonomy` (one
   row per account that has ever had its switch set; absent means off) and `autonomy_switch_event`
   (every change: which switch, on or off, when, by whom, an optional note of at most 500 chars).
2. `platform.autonomy.AutonomySwitches` lives in the shared kernel so the paper broker and the
   watchlist can ask "is this account autonomous?" without depending on each other. An account is
   autonomous only while the master switch and its own switch are both on.
3. Autonomous swing trading reuses the existing pipeline. After the `paper-trading` job proposes
   orders for an account, `PaperTradingService.autoApprove` approves that account's PROPOSED orders
   as decided by `autonomous`, through the same `decideAll` path a human uses. So the 09:15 IST
   decision deadline, sizing, risk checks, bracket exits and costs are unchanged; the order log
   shows who decided. The switches add no other path that approves orders.
4. Automatic watchlist (`watchlist.WatchlistAutoUpdate`, job `watchlist-auto` after
   `discovery-ranking`, at 20 and 50 minutes past each hour from 20:20 to 23:50 IST, plus startup
   catch-up): for each active autonomous account, add shares that newly qualify on the stored radar (score at least 60 with a
   tag, not qualified the session before), at most 10 a session, best first, marked `AUTO`; drop
   `AUTO` items once they have been off the radar for 10 sessions. Shares the owner added are never
   removed. Accounts that are not autonomous are left alone.
5. Owner console: `GET /api/v1/owner/accounts` (every paper account with equity at the last EOD
   valuation, return, positions, proposed and approved orders waiting, watchlist size, its switch
   and whether it is autonomous now), `GET /api/v1/owner/autonomy/events`,
   `POST /api/v1/owner/autonomy` and `POST /api/v1/owner/accounts/{id}/autonomy` with
   `{"enabled": true, "note": "..."}`. Dev profile and local requests only until authentication
   exists, because it can let accounts trade on their own. Changes are recorded as by `owner`.
   UI: V2 "Accounts" screen (`/v2/accounts`).

## Consequences

- Everything starts off. Turning autonomy on needs two deliberate owner actions, and the master
  switch stops all autonomous accounts with one.
- An autonomous account still only trades on paper and within the same deadline and risk rules; it
  is a monitoring experiment, not a step towards live orders.
- Model output never triggers approval: proposals come from code (screens, sizing), and the switch
  is the owner's decision.
- Intraday autonomy needs an intraday paper engine first (separate change); this ADR covers the
  switches and swing trading.
- Shadow accounts are not on the console yet.
