# Runbook: sign-in and users (ADR 0079)

Every endpoint except `/actuator/health` and `/actuator/info` needs a signed-in session. Without one
the answer is 401 (`code: SIGN_IN_REQUIRED`), never a redirect. `LocalRequestGuard` still runs first,
so the app still serves only this machine.

## First owner

The first owner comes from the environment at startup, only while no active owner exists. No
password or hash is ever in git or in a migration.

1. Make a BCrypt hash (Git Bash; needs Java and one earlier Maven build):

   ```
   scripts/security/hash-password.sh
   ```

   The password is read without echo; the script prints only the hash (it starts with `$2a$12$`).

2. Put both values in `.env` (git-ignored). **Single-quote the hash**: Docker Compose would expand
   every `$` in it otherwise; the app removes the quotes.

   ```
   AURATRADE_OWNER_USERNAME=owner
   AURATRADE_OWNER_PASSWORD_HASH='$2a$12$...'
   ```

3. Start the app. The log says `Created the first owner account ...`. Open the UI and sign in.

After that the two values are no longer read (an owner exists); you may remove the hash from
`.env`. Without them and without an owner, the log warns that nobody can sign in.

Lost the owner password with no second owner: stop the app, then in `psql` set the owner's status
to `DISABLED` (`update app_user set status = 'DISABLED' where username = '...'`); put a new hash in
`.env` under a **new** username and start again. The old row stays for history.

## Rules

- Usernames: 3 to 40 characters, lower case, a letter first, then letters, digits, `.`, `_`, `-`.
- Passwords: at least 12 characters (at most 72 bytes), not containing the username. BCrypt cost 12.
- Five failed sign-ins in a row lock a username for 15 minutes. The answer is the same for a wrong
  password, an unknown username and a locked one.
- A user created or reset by the owner gets a one-time password and must choose their own before
  anything else works (403, `code: PASSWORD_CHANGE_REQUIRED`).
- A disabled user is signed out on their next request (401, `code: ACCOUNT_DISABLED`).
- The session lasts 8 hours of inactivity. Cookie `JSESSIONID`: HttpOnly, SameSite Strict.
- Writes need the CSRF token: the readable `XSRF-TOKEN` cookie sent back as header `X-XSRF-TOKEN`.
  `GET /api/v1/auth/csrf` sets the cookie. The UI does this for you.
- The actor of every change (order decisions, reviews, autonomy switches, strategy approvals) is the
  signed-in user; a name in a request body is ignored. The paper job's own approvals stay
  `autonomous`.

## Calling the API from a shell

```
scripts/dev/aura-curl.sh signin owner
scripts/dev/aura-curl.sh GET /dev/jobs/runs
scripts/dev/aura-curl.sh POST /dev/jobs/eod-candles/run
scripts/dev/aura-curl.sh signout
```

The session is kept in `~/.auratrade/cookies.txt`. Set `AURATRADE_API` for another port.

## Endpoints

| Method | Path | |
|---|---|---|
| GET | `/api/v1/auth/csrf` | sets the `XSRF-TOKEN` cookie (no session needed) |
| POST | `/api/v1/auth/login` | form fields `username`, `password`; 204 or 401 |
| POST | `/api/v1/auth/logout` | 204 |
| GET | `/api/v1/auth/me` | id, username, display name, role, must change password |
| POST | `/api/v1/auth/password` | `{"currentPassword", "newPassword"}`; 204 or 400 |

## People and accounts (slice 2)

- **Add a user:** V2 "Accounts" screen, Users, Add user. The response shows a one-time password once;
  hand it over yourself (no email exists). The user must change it at first sign-in.
- **Reset a password:** Users, Reset password; a new one-time password is shown once.
- **Disable:** Users, Disable. They are signed out on their next request. The last active owner
  cannot be disabled.
- **Give someone an account:** Paper accounts, Holder. "Platform (owners)" means only owners see it.
  The new holder is notified. Another user's account answers 404. A transfer notifies the previous holder
  too, and switches the account's autonomy off if it was on, so the new holder turns it on
  knowingly. Choosing the current holder again changes nothing.
- **Who may do what:** owners everything. Account users see and act on the accounts they hold
  (decide orders, watchlist, the account's autonomy switch) and may read market research
  (`GET /dev/discovery`, screener, stocks, candles, backtests). Everything else under `/dev`, the
  owner console, strategy health and the copilot are owner-only.
- **Platform autonomy switch off:** every account switch goes off and stays locked until it is on
  again; orders the paper job approved as `autonomous` that have not filled go back to PROPOSED for
  a person to decide before 09:15 IST; holders are notified. On again turns no account on.

## Audit log (slice 3)

- Every sign-in (and failed sign-in), sign-out, user change, holder change, autonomy switch,
  account opening, order decision and review resolution is a row in `audit_event`. The table is
  append-only: the database refuses UPDATE, DELETE and TRUNCATE on it, so a mistaken row stays and
  a later row corrects it.
- Owners: Accounts screen, Audit log, or `GET /api/v1/owner/audit?limit=100&accountId=&actor=`.
- Account holders: Paper Trading, Account history, or `GET /api/v1/paper/accounts/{id}/history`.
- The paper job's own approvals appear as actor `autonomous`; returns to PROPOSED after the platform
  switch goes off appear as `ORDER_RETURNED_TO_PROPOSED`.

## Pausing and closing an account (slice 4)

- **Pause:** Accounts screen (or Paper Trading header), Pause. No new BUY proposals; stops,
  holding limits and corporate-action reviews still run. Unfilled BUY orders are withdrawn and the
  account's autonomy switch goes off. Resume turns entries back on; switch autonomy on again by hand.
- **Close:** Close…, then "Sell everything and close". The paper job proposes a SELL (reason CLOSE)
  for every holding at its next run; a person approves them before 09:15 IST as usual. Once nothing
  is held and no order is open, the job marks the account CLOSED. An account with nothing held
  closes at once. Resume cancels a close that has not finished.
- **Closed** accounts are read-only and kept; they cannot be reopened. Open a new account (or,
  from slice 6, clone it) instead.
- Every change is in `paper_account_event` and the audit log; the holder is notified when the owner
  does it.

## Changing an account's settings (slice 5)

- Paper Trading, Rules, Settings versions: change the screen, sizing, stop, holding limit, regime
  filter or slippage, write why, and save. The change is a new version for this account only and
  applies from the next trading session (the paper job processes tonight's session with the old
  version if you edit before it runs).
- Open positions keep their stop and the holding limit they were bought under.
- A trading-settings change restarts the go-live clock (12 months and 50 trades count from the new
  version's first session). Results per version appear under Go-live once there are two versions.
- A closed account's settings are read-only. Every change is in the audit log.

## Clone with changes and shadow accounts (slice 6)

- **Clone:** Accounts screen, Clone with changes: pick the source, a new name and only the settings
  to change (holding limit, stop, risk). The clone starts on the latest session with the source's
  capital and written go-live criteria, its own cash and history, no holder and autonomy off. Owner
  only. The Paper accounts table shows "cloned from" under its name.
- **Shadow accounts** (ADR 0074) are listed read-only under Shadow accounts. Create or stop them
  with the `/dev/shadow/accounts` endpoints as before.
