# ADR 0079: Account management (sign-in, lifecycle, audit)

- Status: Accepted (owner decisions recorded 2026-12-03; delivered in slices, see "Delivery status")
- Date: 2026-12-03
- Related: ADR 0005 (paper first, human approves every trade), 0024 (paper trading), 0074 (shadow
  accounts), 0075 (watchlists per account), 0076 (autonomy switches and owner console); backlog
  B-031 (authentication and an audit trail)

## Context

Accounts are the unit (owner decision 2026-12-03): each paper account has its own portfolio,
watchlist and mode, and the owner manages all of them. What exists is spread over four modules:

| Area | Module | Today |
|---|---|---|
| Paper accounts | `paperbroker` (V9) | Open via `POST /api/v1/paper/accounts`; an `active` boolean; settings fixed at creation |
| Shadow accounts | `shadow` (V24) | Create, list, deactivate under `/dev/shadow/accounts` |
| Watchlists | `watchlist` (V26) | One per paper account |
| Autonomy | `platform.autonomy` (V27) | Master and per-account switches, every change logged, owner console `/v2/accounts` |

Gaps:

1. **Nobody signs in.** Everything runs in the dev profile behind `LocalRequestGuard` (loopback
   Host and Origin only). `decided_by` on an order is free text from the request body, and
   autonomy changes are recorded as `owner`. B-031 says this must land before any non-dev profile
   serves `/api/v1/paper`, and the autonomy switches now let accounts trade without a click.
2. **No lifecycle.** An account is active or not. There is no pause, no orderly close, no way to
   start a variant of an account, and no screen for any of it.
3. **No single audit trail.** Order decisions, autonomy changes and account changes are each
   recorded differently, and nothing stops a row being edited afterwards.
4. Shadow accounts are not on the owner console.

## Options considered

### Sign-in

| Option | For | Against |
|---|---|---|
| **A. Spring Security form login with users stored in the database (BCrypt hashes)** (owner decision: password) | No external service, works offline; session cookie and CSRF protection come with it; the principal becomes `decided_by` | Passwords to manage, including first-time setup for each user |
| B. OAuth2 / OIDC login (for example GitHub or Google) | No password stored here; mature Spring support | Needs internet and an app registration; an outside provider in the trust path of a local tool; more moving parts |
| C. Passkeys (WebAuthn) | Strongest against phishing; no shared secret | Newest piece; support and setup in Spring Security 7 to be checked against its docs before choosing |
| D. Keep `LocalRequestGuard` and add a static API token | Least work | Identifies a machine, not a person, so it does not meet B-031 |

### Who may do what

| Option | For | Against |
|---|---|---|
| **A. Two roles: OWNER (everything, every account) and ACCOUNT_USER (own accounts only), checked in one place per account** | Matches the owner decision; one rule to test | Per-account sharing (two users on one account) is not possible |
| B. Per-account permission grants (read, decide, edit) | Flexible | More to build and test than needed now |

### Account model

| Option | For | Against |
|---|---|---|
| **A. Keep `paper_account` and `shadow_account` separate; one read model on the owner console** | No migration of live data; shadow accounts keep their frozen-replay rules (ADR 0074) | Two lifecycles to show side by side |
| B. One `account` table with a type column | One list, one lifecycle | Rewrites working tables and every foreign key (V9 to V27) for little gain; shadow accounts have no cash, orders or approvals |

### Changing an account's strategy

| Option | For | Against |
|---|---|---|
| A. Trading settings frozen; a change means a new account ("clone with changes") | Results stay comparable with the backtest and the go-live criteria (ADR 0005); matches ADR 0074 | More accounts; no way to tune an account in place |
| **B. Settings editable per account, versioned, effective from the next session; platform strategy versions are opt-in per account** (owner decision) | An account keeps its history and identity while it evolves; a new platform version never changes an account silently | One account's history spans several settings, so performance and the go-live check must be read per settings version |

## Proposed decision

1. **Users and sign-in (option A), in `platform.security`.**
   - `app_user`: username, display name, BCrypt password hash, role `OWNER` or `ACCOUNT_USER`,
     status `ACTIVE` or `DISABLED`, must-change-password flag, created by and at. Never deleted,
     only disabled, so history keeps its actors.
   - The first owner is created at startup from `.env` (`AURATRADE_OWNER_USERNAME`,
     `AURATRADE_OWNER_PASSWORD_HASH`) only if no owner exists; no password or hash is in git or in a
     migration.
   - The owner creates account users with a one-time password handed over in person or by another
     channel the owner chooses (no email service exists); the user must change it at first sign-in.
     The owner can reset a password and disable a user.
   - Spring Security form login, server session cookie (HttpOnly, SameSite Strict), CSRF on,
     logout, session timeout. After 5 failed sign-ins a username is locked for 15 minutes.
     `LocalRequestGuard` stays as a second layer.
   - Every actor (`decided_by`, autonomy changes, settings edits, audit rows) is the signed-in
     user, never a value from the request body; the paper job's own approvals stay `autonomous`.
   - The UI gets a sign-in page and a change-password page; the API client treats 401 as "sign in
     again". No read-only viewer role (owner decision).
2. **Account ownership and access (option A).**
   - `paper_account.holder_user_id` names the user who holds the account; existing accounts go
     to the owner. Only the owner opens accounts and assigns or reassigns the holder (audited).
   - OWNER: every account and every platform action: users, the platform autonomy switch,
     publishing strategy versions, shadow accounts, the owner console.
   - ACCOUNT_USER: only accounts they hold: view, decide orders, watchlist, settings edits,
     opting in to a strategy version, pausing, and the account's autonomy switch (on or off).
   - Autonomy has two levels (owner decision; this amends ADR 0076). The platform switch is the
     owner's alone. While it is **on**, each account's own switch decides whether that account
     is autonomous.
   - Turning the platform switch **off** turns every account switch off (each change audited,
     actor the owner, reason "platform switch off") and locks the account switches: nobody can
     turn one on while the platform switch is off.
   - Approvals the paper job made as `autonomous` that have not filled yet go back to
     `PROPOSED`, so a person decides them before the 09:15 IST deadline. Fail closed: no order
     placed on autonomy survives the switch being turned off.
   - Every affected account holder gets an in-app notification (see below) saying autonomy was
     turned off by the platform and their orders now need their decision.
   - Turning the platform switch back **on** turns no account on. Holders are notified that they
     may turn their account's autonomy on again; each holder is responsible for that decision.
   - Every switch change is audited with its actor.
   - One check, `AccountAccess.require(user, accountId, action)`, guards every account-scoped
     endpoint. Another user's account answers 404, not 403, so account ids cannot be probed. A
     test walks every account-scoped endpoint as a second user and expects 404.
   - What the owner does on someone else's account is audited with the owner as actor and is
     visible to that account's holder in its history.
3. **Account lifecycle on paper accounts.** Replace the meaning of `active` with
   `status`: `ACTIVE`, `PAUSED`, `CLOSING`, `CLOSED`.
   - `PAUSED`: no new entries are proposed; exits (stop, holding limit, corporate-action review)
     are still proposed and managed, so a pause never leaves positions unwatched.
   - `CLOSING`: the paper job proposes exits for every holding at the next open; approval follows
     the account's mode, as for any order. When it has no holdings, it becomes `CLOSED`.
   - `CLOSED`: read-only, kept for history; never deleted.
   - Autonomy is forced off on any move out of `ACTIVE` and must be switched on again by hand
     (owner decision). So the exits of a closing account always wait for a human approval by
     the holder or the owner.
   - Every transition is a row in `paper_account_event` (who, when, from, to, note).
4. **Account-level strategy settings, versioned (option B, owner decision).**
   - Each account has its own strategy settings (screen or strategy version, sizing, stop, holding
     limit, regime filter, slippage). They are stored as versions in `paper_account_settings`
     (account, version number, settings, reason, who, effective session). The account row points
     at the current version.
   - Editing creates a new version for that account only, effective from the next trading
     session; never backdated, never in the middle of a session. Open positions keep the stop and
     holding limit they were entered with; new proposals use the new version. Every edit is in the
     audit log.
   - The platform owner publishes strategy versions (the strategy lifecycle, ADR 0051 and 0063).
     A new version never changes an account by itself: the account shows "new version available"
     with the change notes, and the account's holder (or the owner) opts in, which is an ordinary settings edit
     (next session, audited). Accounts can stay on an older version.
   - An older version must therefore stay runnable while any account uses it: a strategy version
     is never edited in place, only superseded (each strategy already declares `version()`). If
     an account's version is withdrawn, the account stops proposing entries (exits still run)
     until its user chooses another version: fail closed.
   - Performance is reported per settings version as well as in total. The go-live check (ADR
     0005) counts only from the start of the current trading settings, so a change restarts its
     12-month and 50-trade clock; an edit to name or notes does not.
   - "Clone with changes" stays available for a side-by-side comparison as a new account.
5. **In-app notifications.** `user_notification` (user, kind, message, link, created at, read
   at) shown under the header's notification bell and at sign-in. In-app only: there is no email
   or SMS service, and adding one would cost money (decide separately). First kinds: platform
   autonomy off, platform autonomy on, account paused or closed by the owner, new strategy version
   available.
6. **One append-only audit log.** `audit_event` (actor, action, target type and id, details as
   JSON, at, from an injected Clock) for sign-in, order decisions and edits, autonomy changes and
   account transitions. A database trigger rejects UPDATE and DELETE on it. The existing
   `autonomy_switch_event` rows stay; new changes write both until the console reads the audit log.
7. **Owner console** lists shadow accounts next to paper accounts (option A of the account model),
   read-only for shadow accounts at first, and gains lifecycle actions, settings versions, strategy
   version opt-in, clone and the audit log.

## Delivery in slices (each its own PR)

1. Users, sign-in and actor from the principal (closes most of B-031): `app_user`, owner
   bootstrap from `.env`, sign-in and change-password pages, lockout; every endpoint returns 401
   without a session.
2. Account holders and `AccountAccess`; user management on the owner console; the
   second-user 404 test over every account-scoped endpoint; in-app notifications; the platform
   switch turning account switches off and locking them, with autonomous approvals reverted.
3. `audit_event` with the append-only trigger; decisions, autonomy and sign-in write to it.
4. Lifecycle: migration from `active` to `status` (existing active accounts become `ACTIVE`,
   inactive ones `CLOSED`), the paper job honouring `PAUSED` and `CLOSING`, console actions.
5. Versioned account settings and strategy version opt-in; performance per settings version.
6. Clone with changes; shadow accounts on the owner console.

## Consequences

- The paper API can leave the dev profile once slice 1 lands, which B-031 required.
- Decisions become attributable to a signed-in person, so autonomy changes are accountable.
- Accounts evolve in place, so every report must say which settings version it covers; mixing
  them would mislead the go-live check.
- Keeping old strategy versions runnable costs code: superseded versions stay in the code base
  until no account uses them.
- Other people will sign in, but the app still accepts only local requests (`LocalRequestGuard`).
  Letting account users reach it from their own machines is a hosting decision with its own ADR
  first: TLS, where it runs, backups, and reviewing sign-in limits for an open network. Until
  then, users sign in on this machine.
- Two people cannot share one account; per-account grants would be a later change.
- Live trading (Phase 2) is still out of scope; nothing here places a real order.

## Owner decisions (2026-12-03)

1. Sign-in: password.
2. Closing an account switches its autonomy off, so a person approves its exits.
6. Autonomy has two levels. When the owner turns the platform switch off, every account switch is
   turned off and locked, and holders are notified. When it is turned on again, each holder
   decides for their own account.
3. Strategy settings are maintained per account; a change applies only to that account. A new
   platform strategy version is published, and each account opts in by choice.
4. No read-only viewer role.
5. Other people will hold accounts; the platform owner has full access to manage every account.

## Delivery status

- Slice 1 (2026-12-03): `app_user` (V28), owner bootstrap from `.env`, form login with session
  cookie and CSRF, lockout, forced change of one-time passwords, disabled users signed out on their
  next request, `/api/v1/owner/**` for owners only, actor from the signed-in user (order decisions,
  reviews, autonomy switches, strategy approvals and deployments, intraday transitions). UI sign-in
  gate, password page, user menu. Runbook `docs/runbooks/sign-in.md`.
- Slice 2 (2026-12-03): V29 `paper_account.holder_user_id` (NULL means the platform, so existing
  accounts stay with the owner) and `user_notification`. `paperbroker.AccountAccess` guards every
  account-scoped endpoint (404 for another user's account, order or review; `AccountAccessIT`
  walks every `/api/v1/paper/**` mapping with an id as a second user). Owner user management
  (`/api/v1/owner/users`: create with a server-generated one-time password shown once, reset,
  disable or enable; the last active owner cannot be disabled) and holder assignment
  (`POST /api/v1/owner/accounts/{id}/holder`). The platform switch off turns every account switch
  off, locks them (409 while off), returns unfilled `autonomous` approvals to PROPOSED and notifies
  holders; on again turns nothing on and notifies holders. Holders switch their own account at
  `/api/v1/paper/accounts/{id}/autonomy`. In-app notifications `/api/v1/notifications`. The paper,
  watchlist and owner APIs leave the dev profile. Access rules: `/api/v1/owner/**`, opening
  accounts, replaying a session, strategy health and the copilot (they list every account) and all
  `/dev/**` except GET market research reads are owner-only.
- Slice 3 (2026-12-04): V30 `audit_event`, append-only (a trigger refuses UPDATE, DELETE and
  TRUNCATE). `platform.audit.AuditLog` records sign-in, failed sign-in and sign-out; user created,
  password changed and reset, user enabled and disabled; holder set; autonomy switches (platform
  and account); account opened; order approved or rejected (with quantity, limit and note);
  review resolved; autonomous approvals returned to PROPOSED. Each row has the actor, action,
  target, account and JSON details. Owners read `GET /api/v1/owner/audit?limit=&accountId=&actor=`
  (Audit log on the Accounts screen); an account's holder reads
  `GET /api/v1/paper/accounts/{id}/history` (Account history on Paper Trading).
- Slice 4 (2026-12-04): V31 `paper_account.status` (ACTIVE, PAUSED, CLOSING, CLOSED; inactive
  accounts became CLOSED; `active` is now a generated column, true until CLOSED) and
  `paper_account_event`. `paperbroker.AccountLifecycle`: ACTIVE and PAUSED go either way or to
  CLOSING; CLOSING can be cancelled back to ACTIVE or PAUSED; CLOSED is final and reached only by
  the paper job (actor `paper-job`) once a closing account holds nothing and has no open order, or
  at once when closing an empty account. Leaving ACTIVE turns the account switch off and withdraws
  unfilled BUY orders (EXPIRED, "withdrawn: account paused"); autonomy cannot be switched on again
  until ACTIVE (409). The paper job proposes no entries unless ACTIVE, still manages stops, holding
  limits and reviews, and on a closing account proposes a SELL (reason CLOSE) for every holding,
  approved by a person. A BUY cannot be approved on a non-ACTIVE account; a CLOSED account's orders
  are read-only. The holder is notified when someone else pauses or closes the account.
  `POST /api/v1/paper/accounts/{id}/status` (holder or owner), `GET .../status-events`. UI: status
  and Pause, Resume, Close (two clicks) on the Accounts screen and the Paper Trading header.
- Slice 5 (2026-12-04): V32 `paper_account_settings` (account, version, screen, sizing, stop,
  holding limit, regime filter, slippage, effective session, reason, who). Version 1 of every account
  is its opening settings (backfilled; a trigger adds it for each new account).
  `paperbroker.AccountSettingsService` stores an edit as the next version, for that account only,
  effective from the next trading session after the edit (IST), with a required reason; refused on a
  closed account, for no change or an unknown screen; audited as `SETTINGS_CHANGED` with the changed
  fields. `paper_account` keeps the latest version's values; the paper job uses the version in
  effect on the session it processes. A position keeps its stop and the holding limit it was bought
  under (`paper_position.max_hold_sessions`). Performance reports each version's window (return,
  Nifty, drawdown, closed trades, net P&L), and the go-live criteria count from the start of the
  current version (`goLiveFrom`). `GET` and `POST /api/v1/paper/accounts/{id}/settings`. UI:
  settings versions and an edit form under Rules, results by version under Go-live.
  Not done: paper accounts run screens, which have no versions, so "new strategy version
  available" has no source yet. Choosing another screen is the opt-in for now; the notification
  kind exists for when strategy-bound accounts arrive.
- Slice 6 (2026-12-04): V33 `paper_account.cloned_from`. `paperbroker.AccountCloning` opens a new
  account from another's current settings with the given changes (name required and unique;
  capital, go-live criteria and start session default to the source's, the criteria, and the latest
  session); it is opened like any account (version 1, own cash and history, no holder, autonomy off)
  and audited as `ACCOUNT_CLONED` with the changed fields. `POST /api/v1/paper/accounts/{id}/clone`
  is owner-only (opening accounts is). The owner console lists shadow accounts (ADR 0074)
  read-only next to paper accounts (strategy and version, equity booked, return, trades, drift)
  and shows which account a clone came from. All six slices are delivered.
