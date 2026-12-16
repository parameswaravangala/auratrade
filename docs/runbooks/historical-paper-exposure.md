# Runbook: paper exposure on historical identities

Scope: OM-27, PR #248 review (fail-closed path, alert only).

## What the alert means

Each paper session logs at ERROR level when the account holds an open position, or a
PROPOSED or APPROVED order, on an instrument that is not in `instrument_live`:

    Paper account <id> holds <n> open position or order(s) on instruments outside the live
    master, unmanaged until resolved: [...]

The line is written by `PaperTradingService.processInTx`. It is a warning. It does not stop
the session, and it does not change any row.

## Why this exposure is unmanaged

- `PaperPlanSelection.watch` leaves out a position on a historical instrument. Its stop and
  target are not monitored, so no protective exit is proposed.
- `PaperRepository.sessionOrders` leaves out orders on a historical instrument. An approved
  sell is never filled, and an approved buy is never filled either.

Live positions are unaffected. Their protective exits are covered by
`PaperTradingServiceIT.authorizedPlanBooksATargetAndThenAStopWithLinkedPaperActivity` and by
the live controls in `HistoricalPaperGuardIT`.

## Finding the exposure

Read-only query against the live database (replace `<account>` with the account id):

```sql
select 'POSITION' as kind, p.account_id, p.instrument_id, p.symbol,
       p.strategy_entry_order_id as order_id
from paper_position p
where p.account_id = <account>
  and not exists (select 1 from instrument_live il where il.id = p.instrument_id)
union all
select 'ORDER', o.account_id, o.instrument_id, o.symbol, o.id
from paper_order o
where o.account_id = <account> and o.status in ('PROPOSED', 'APPROVED')
  and not exists (select 1 from instrument_live il where il.id = o.instrument_id);
```

## Resolution

No automatic or manual close path exists for these rows yet. The exposure stays open until a
decision is made outside this change. Options, each needing the owner's decision:

1. Resolve the identity to a live master row through the historical identity acceptance
   process. This needs independent acceptance (OM-27 comment 10941, item 5).
2. Close the position by an owner-approved adjustment, recorded in the audit log. This path
   does not exist yet and would need its own design.

Do not clear the alert by editing `identity_scope`, provider keys or order status directly.
Doing so bypasses the acceptance step and the audit trail.
