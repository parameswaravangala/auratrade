# ADR 0085: Resetting a paper account's portfolio

- Status: Accepted (owner decision 2026-12-04); the reset call is superseded by ADR 0090
- Date: 2026-12-04

## Context

The owner wants to restart both paper accounts from a clean portfolio. The reasons:
- `relative-strength-1` holds 10 shares from its first week;
- `auto-swing-1` switched to the Radar (ADR 0083) but holds 10 buys from the old screen.

Its forward test would mix both entry sources for months.

Nothing in the platform can do this today:
- **Closing** (ADR 0079 slice 4) sells everything at the next open, then the account is read-only.
- **Cloning** (slice 6) opens a new account with a new id.

Neither keeps the account and gives it an empty portfolio. Deleting rows by hand would lose the
record and bypass the audit log.

Options considered:

1. **Close and clone.** It needs no new code. The cost is new ids and names, the autonomy and
   holder set again, and a sale at the next open.
2. **Delete in the database.** It is quick, but permanent and unaudited. The append-only audit log
   would then name orders that no longer exist.
3. **A reset that archives** (chosen). One owner-only action keeps the account and moves its record
   into an append-only archive.

## Decision

1. **What a reset does.** In one transaction:
   - **Archive.** The account's rows in these tables are copied as JSON into one append-only
     `paper_account_reset` row (V34):
     - `paper_order`, `paper_position`, `paper_trade`, `paper_equity`;
     - `paper_review` and `paper_signal_snapshot`.
   - **Empty.** Those rows are then removed from the live tables, so every existing read sees an
     empty account and no query needed to change.
   - **Restart.** Cash goes back to the initial capital, and `started_on` becomes today's session
     in IST, or the next trading day if today is not one.
2. **What stays:**
   - name, id, holder and status;
   - settings versions;
   - autonomy switches;
   - watchlist;
   - status events and the audit log.

   The go-live clock restarts, because every criterion counts from `started_on`. Settings versions
   replaced on or before the new start get no window in the per-version results.
3. **No look-ahead.** The paper job books a session only after its end-of-day data is in. An
   account reset during or after a session starts with that session:
   - it books an empty equity point at the close;
   - it proposes entries for the next open.

   Orders approved for an open that has already happened are archived, never filled.
4. **Safety:**
   - **Who:** owners only (`/api/v1/owner/**`), with a reason (1 to 500 characters).
   - **Audit:** recorded as `ACCOUNT_RESET`, with the reset id and the row counts.
   - **Holder:** told by notification (`ACCOUNT_RESET`).
   - **Status:** only ACTIVE or PAUSED accounts can be reset. A CLOSING account is selling and a
     CLOSED one is history.
   - **Job lock:** the reset takes the `paper-trading` job lease for its transaction. It is
     refused (409) while the job runs, so it never interleaves with a session being booked.
5. **Archive table:**
   - It has no foreign key, like `audit_event`, so the record outlives any later change to account
     rows.
   - A trigger refuses UPDATE, DELETE and TRUNCATE.
   - The archive is not read back into the live tables. Nothing restores a reset automatically; the
     JSON is there for research and review.
6. **API and UI:**
   - `POST /api/v1/owner/accounts/{id}/reset` with `{"reason": ...}` returns the new start, cash
     and rows archived per table.
   - `GET /api/v1/owner/accounts/{id}/resets` lists earlier resets without the archive.
   - V2 Accounts adds "Reset…" next to Pause and Close. It asks for a reason and a second click.

## Consequences

- An account's performance and go-live progress cover only the time since its last reset. Earlier
  results stay readable in the archive, but they are no longer on the account's page.
- Shadow accounts (ADR 0074) are not covered. They never rewrite booked sessions; a new shadow
  account is the way to restart one.
- A reset is a research decision. Resetting an account to escape a bad stretch would make its
  go-live record meaningless. The reason and the audit log keep that visible.
