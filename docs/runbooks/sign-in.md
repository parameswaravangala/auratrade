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
