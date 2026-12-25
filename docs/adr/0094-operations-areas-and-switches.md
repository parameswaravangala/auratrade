# ADR 0094: Operations Center in seven areas, with a switch for each job and source

Status: accepted (owner decision, 25 December 2026). Replaces the page layout of ADR 0080, 0082 and 0090; their rules for
who may do what are unchanged.

## Context

Operations Center, Data Health and Data & Calendar showed the same facts in several places, in one long page. A job could
be paused for at most four hours, and live prices could be turned off only in the server's own settings, with a restart.

## Decision

- Seven areas: Home, Jobs, Data, News checks, Strategies, System, Settings. Each has its own address
  (`/v2/operations?area=…&panel=…`). A fact has one home; elsewhere there is only a short status with a link.
- Data Health and Data & Calendar are part of the Data area for an owner, and their old addresses lead there. An account
  user keeps the two simple pages, without controls.
- Every panel can be opened, closed, moved, made wide or narrow, and hidden. The browser remembers this
  (`auratrade.operations.layout`). A closed panel asks the server for nothing.
- A job can be turned off until it is turned on again (`minutes: -1`), beside the pauses of 15, 60 and 240 minutes. It
  no longer starts by itself. A run in progress continues, and Run now still works. The audit log records `JOB_TURNED_OFF`.
- Live prices have a switch: configuration scope `live-prices`, `{"enabled": true}` at first (migration V102). Off closes the
  Upstox connection and drops prices still on their way; on connects again. The choice survives a restart. When the
  server's own settings keep live prices off, the switch cannot turn them on (409).
- Every switch asks first. Who, when and why are kept, and a change made on top of an outdated version is refused.

## Consequences

- With live prices off, screens keep the last price and its time, and price warnings wait. OMEGA's own price feed is not
  affected.
- A job turned off stays off, also after a restart. Home names it, so it is not forgotten.
