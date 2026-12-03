# ADR 0074: Shadow paper accounts (forward replay of a frozen setting)

- Status: Accepted (owner decision 2026-12-03)
- Date: 2026-12-03
- Related: ADR 0005 (paper first, human approves every trade), 0024 (paper trading), 0042 and 0045
  (the gate), 0041 (plan portfolio simulation); draft ADR 0069 (strategy-driven paper trading,
  not yet in the repo)

## Context

No strategy has passed the gate. The pre-registrations forbid tuning a rejected version again on
the window the gate has already seen: "another exit idea needs a new, untouched period, which
means paper trading". So the honest way to keep learning is forward testing on sessions that did
not exist when a hypothesis was written.

Paper account 1 runs one screen with a human approving every order before 09:15 IST (ADR 0005,
0024). Doing that for several research versions at once is too much daily work. It would also make
results depend on whether the owner was available on a given morning.

The owner decided on 2026-12-03 that research-only "shadow" accounts may follow their plans
without per-trade approval. The main paper account keeps per-trade approval.

## Decision

1. **A shadow account is a frozen forward test, not a broker.** It has:
   - a strategy id and code version, and the full validated parameter values (defaults filled in);
   - a holding limit;
   - a start date;
   - a written hypothesis.

   It has no orders, approvals or cash, and it has no link to `paper_account`. Nothing in it can
   create or change an order.
2. **The start date is always after the creation day.** It is the next trading day, and a database
   CHECK enforces it, so every signal comes from data that did not exist when the hypothesis was
   written. Backdating is impossible.
3. **The gate's own code runs it.** Each night `GateRunService.forward` takes one setting from the
   start date to the last session whose EOD run completed, and runs it through the same pipeline
   as the gate:
   - signal replay;
   - the top 15 signals per session;
   - `PlanPortfolioSimulator` with the gate's portfolio: INR 10 lakh, 5 positions, 0.75% risk,
     20% maximum position, 5 bps slippage, Zerodha delivery costs.

   A shadow result therefore cannot drift from what the gate would compute for the same sessions,
   and it compares directly with the gate report.
4. **Book once, never rewrite.** New closed trades and new sessions are inserted. A replay that
   disagrees with a booked row (for example after a price re-sync, ADR 0068) leaves the row alone
   and records a `shadow_drift` row (`TRADE_CHANGED`, `TRADE_VANISHED`, `EQUITY_CHANGED`). A
   reader sees what the account showed at the time and what changed since.
5. **Fail closed.** The account stops (that account's run fails, the others continue) when:
   - the strategy id is unknown;
   - the parameters fall outside the schema;
   - the holding limit falls outside the strategy's own range;
   - the code version differs from the account's (open a new account for a new version).
6. **Job `shadow-paper`** runs at 20:30 IST and then hourly until 23:30, for the last completed EOD
   session. One replay covers the whole period, so missed nights heal. An account that fails makes
   the run PARTIAL.
7. **A shadow result is evidence, never approval.** A good shadow record can justify writing a
   pre-registration or opening a real paper account with go-live criteria (ADR 0024). It never
   makes a strategy approved by itself, and it adds nothing to the combined selection score.

## Alternatives considered

- **Shadow accounts as `paper_account` rows with auto-approved orders.** This reuses the paper
  tables, but those carry approval, fill and cash semantics that a forward replay does not have,
  and it would put research rows next to the real record. It also needs the order engine of ADR
  0069 first. Rejected for now.
- **An incremental position state machine.** It would be less computation per night, but it is a
  second implementation of the exit rules beside `PlanExecutor` and the simulator, which is exactly
  what must not drift. Rejected. A full replay takes about 30 seconds per account (measured on a
  copy of the real database, 63 sessions).
- **Recompute and overwrite every night.** This is simpler, but it hides any change in past
  results, which makes the record untrustworthy. Rejected in favour of book-once plus drift.

## Consequences

- Several hypotheses can be forward-tested at once with no daily work from the owner.
- Each account costs one universe scan per night (about 30 seconds today; it grows slowly with the
  period). Many accounts should share one scan later if it gets slow.
- Open positions are reported only as a count; their details are not stored.
- The main paper account and ADR 0024 are unchanged. Draft ADR 0069 (strategy-driven main paper
  account, bracket exits) is still open and separate.
- Survivorship bias is smaller here than in the gate, because the forward period starts now.
  Dividends are still not adjusted.

## Endpoints (dev profile, like the rest of the paper API until sign-in)

- `POST /dev/shadow/accounts` with `name`, `strategyId`, `params`, `maxHoldSessions` and
  `hypothesis`.
- `GET /dev/shadow/accounts` and `GET /dev/shadow/accounts/{id}` return trades, equity, drift and
  runs.
- `POST /dev/shadow/accounts/{id}/deactivate`.
- Run by hand: `POST /dev/jobs/shadow-paper/run`.
