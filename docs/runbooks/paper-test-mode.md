# Paper-test mode (OM-27 Phase B)

Paper-test mode runs one bounded paper test: one paper account, one session window, the paper job
alone. It is **not started by this change**. Starting it needs all of these, in writing:

1. Founder operational release for the window (OM-27 #11061 and #11062 cover engineering only).
2. Verified provider entitlement. Candle loading needs a live provider, so this is a prerequisite,
   not an authorisation to connect.
3. A calendar check: the window's years must be covered by `TradingCalendar` (the app refuses
   otherwise, before any lease).
4. A fresh backup and a stated rollback.
5. The owner's decision on the master autonomy switch and on the test account's autonomy. The
   paper-test scope does not change either switch, and the owner must set them separately.

No broker route exists in the code base. This mode is paper only, with zero real orders and zero
added spend.

## What is enforced, and where

| Control | Where | When |
| --- | --- | --- |
| Profile `paper-test` | `docker-compose.paper-test.yml` (env), `application-paper-test.yml` | Start |
| Scope: one account, one window (all three values required) | Compose `${VAR:?}`; `PaperTestScopeGuard` | Before any bean (initializer) |
| Job allowlist = `paper-trading-test` only | `auratrade.jobs.allowlist`; `PaperTestScopeGuard`; `JobRunner` | Before any lease |
| Window, calendar coverage and account existence | `PaperTradingJob.refusal` | Before any lease, on every run (`JobRunner`) |
| Profile exclusivity (`paper-test` only) and outside switches off | `PaperTestScopeGuard` | Before any bean (initializer) |
| Autonomy never approves; autonomous fills refused | `PaperTradingService.decide`, `autoApprove`, `fillDuringSession` | Every call |
| Plan and execute limited to the window; no owed catch-up | `PaperTradingJob` | Plan and execute |
| Account and session checks at the service boundary | `PaperScopeGuard.checkSession` in `PaperTradingService.process` and `decide` | Every call |
| No autonomous fills under the scope | Fill worker; `processInTx` | Every fill |
| Standalone news and intelligence timers off | `PaperTestScopeGuard` (startup refusal) and Compose | Start |
| No outside fetch, live feed, import or shadow review | Compose; `application-paper-test.yml` | Start |
| No `.env`; one loopback-only host port `127.0.0.1:8090 -> 8080` (never 8080, the dev stack's); no restart policy | Compose; preflight; `paper-test-target-check.sh` before each operator session | Start |

## Identity marker (once per disposable database)

The disposable database carries an identity marker: one row in `paper_test_identity.marker`, created
by the bootstrap and never by Flyway. The app reads it over a real connection before Flyway and
refuses to start on a wrong, absent or immutable-violating marker (`PaperTestIdentityGuard`).

```
bash scripts/security/paper-test-identity-bootstrap.sh
```

It refuses when the marker already exists (a marker is never replaced) and when the container is not
the paper-test database. It prints `PAPER_TEST_DB_MARKER=<uuid>`; set that value in the environment
for compose, and keep it with the disposable configuration. The marker is an identifier, not a secret.

## Preflight

```
export PAPER_TEST_ACCOUNT_ID=<id> PAPER_TEST_STARTS_AT=<yyyy-MM-ddTHH:mm:ss+05:30> PAPER_TEST_ENDS_AT=<yyyy-MM-ddTHH:mm:ss+05:30> PAPER_TEST_DB_PASSWORD=<disposable-db-password> PAPER_TEST_DB_MARKER=<uuid from the identity bootstrap>
bash scripts/security/paper-test-preflight.sh
```

It must print `PREFLIGHT PASS`. It cannot check the account, the calendar or the session data; the
app checks the account and the calendar before each run and refuses otherwise. Session data
(completed end-of-day bars, radar ranking) is not checked yet, so a run can simply find nothing to do. Do not print the resolved config: it shows secret values. Set the three
variables in the shell only, never in a committed file.

## Start (not to be run without written authorisation)

```
docker compose -p auratrade-paper-test -f docker-compose.yml -f docker-compose.paper-test.yml --profile app up -d app
```

The app waits for `paper-test-db` to report healthy before it starts. The command does not use `--no-deps`, and `depends_on` names only `paper-test-db`, so the master `db` service is never started by it. Stop with `stop app` and never with `down -v`: the disposable database's volume is the evidence and is kept.

Database isolation (OM-27 review P0): the app uses its own disposable PostgreSQL, `paper-test-db`, on an internal network (`paper_test_db`). It never joins `auratrade_default` and never reaches the master database (host `db`, database `auratrade`). The app refuses to start on the master identity, and preflight checks the resolved wiring. Set `PAPER_TEST_DB_PASSWORD` in the shell before the start (required; never a committed value). The first start applies every migration to the empty database; the master schema is not touched. The app keeps the default network so the loopback publish works; outside fetches and the provider stay off by the flags.

## Bounded run, stop and rollback

* Window: `PAPER_TEST_STARTS_AT` to `PAPER_TEST_ENDS_AT`, exact instants with an offset (IST is +05:30). A date-only value is refused; the app derives the session dates from the instants. The window must sit inside
  The window starts Friday 2026-12-18 at 20:00 IST, after the EOD close, so the 20:15 run can propose entries for Monday's open. This processes Friday's session, which the reviewer rule excluded; reviewer sign-off is not yet recorded. A grant is only made while the window is open, so it is made on or after Friday 20:00 IST. The window ends Monday 2026-12-21 at 15:30 IST, so the paper job takes no later run.
  calendar-covered years. After the last day, every run is refused.
* Stop: `docker compose -p auratrade-paper-test -f docker-compose.yml -f docker-compose.paper-test.yml stop app`
* Rollback: stop as above, then `stop paper-test-db`, then `rm -f app paper-test-db` with the same project name. Containers only: never `-v`, so the disposable database's volume (the evidence) is kept. The restricted instance,
  the observation container and the main stack are not touched.
* Abort (stop, then report): any refusal that should not happen; any job other than
  `paper-trading-test` in the logs; any order not decided by a human; any outside call.

## Operator path: check, grant, watch, abort (OM-27)

The grant and the revocation are the only switches for the paper-test marker. Run these steps only
after the written authorisation above. Every step is a loopback request through
`scripts/dev/aura-curl.sh`; nothing reaches a provider or a broker.

1. **Check data before the window.** `GET /api/v1/marketdata/freshness` must show the window's
   sessions as completed, and `GET /api/v1/calendar/coverage` must cover the window's years. The
   app refuses an uncovered calendar, but it does not refuse stale data: a session with no
   completed bars simply proposes nothing. For a radar account, the paper job waits until the
   ranking for that session is stored, so an account that never proposes may be waiting on data.
2. **Confirm the target**: `scripts/security/paper-test-target-check.sh 8090` must print `PAPER-TEST TARGET CONFIRMED`. It checks that the port belongs to the paper-test app container (compose project and service, profile, job allowlist, the only published port `127.0.0.1:8090 -> 8080`) and that health answers `UP` there. It refuses 8080. Run it again before every session, and before every sign-in.
3. **Sign in as the owner**: `OM27_WINDOW=1 OM27_API_BASE=http://127.0.0.1:8090 OM27_COOKIE_JAR="$HOME/.auratrade-om27/paper-test.txt" OM27_EVIDENCE_DIR="<evidence-dir>" scripts/dev/aura-curl.sh signin <owner>`. `<evidence-dir>` is an existing directory outside the repository, and the cookie jar's directory (`$HOME/.auratrade-om27`) must exist. Every call carries the same pins, because a command's environment does not carry over to the next one. The helper does not check the target itself; step 2 does.
3. **Grant** the marker, with the reason and the authorisation reference in the note:

   ```
   OM27_WINDOW=1 OM27_API_BASE=http://127.0.0.1:8090 OM27_COOKIE_JAR="$HOME/.auratrade-om27/paper-test.txt" OM27_EVIDENCE_DIR="<evidence-dir>" scripts/dev/aura-curl.sh POST /api/v1/owner/accounts/<id>/paper-test/grant '{"note":"<reason and reference>"}'
   ```

   Expect `"eligible":true`. The grant is refused (409) for any account other than the configured
   one, for an account that is not ACTIVE, outside the window, with unsettled orders or historical
   exposure, or after a revocation for that account.
4. **Watch.** `GET /api/v1/owner/audit` shows `PAPER_TEST_GRANTED`. Each proposal and its decision
   show under `GET /api/v1/paper/accounts/<id>/orders`. Nothing fills without a human approval.
5. **Abort at any time.** Revoke the marker. It takes effect at once: every scoped path refuses the
   account, and the job refuses before taking its lease. The revocation works after the window has
   ended, because it is the abort:

   ```
   OM27_WINDOW=1 OM27_API_BASE=http://127.0.0.1:8090 OM27_COOKIE_JAR="$HOME/.auratrade-om27/paper-test.txt" OM27_EVIDENCE_DIR="<evidence-dir>" scripts/dev/aura-curl.sh POST /api/v1/owner/accounts/<id>/paper-test/revoke '{"note":"<reason>"}'
   ```

   A revoked marker is terminal for that account. A new run needs a new dedicated account (the
   founder confirms this rule; it is the current design).

The owner routes refuse, before sign-in, a Host that is not loopback and a cross-origin `Origin`
(403). A write without the `X-XSRF-TOKEN` header is refused (403). The app is published on loopback only, at `127.0.0.1:8090` (`PAPER_TEST_HTTP_PORT` changes the
port; 8080 is the dev stack and is refused by preflight). Nothing else is published. The operator works
from the same machine and pins `OM27_WINDOW=1 OM27_API_BASE=http://127.0.0.1:8090` (with the cookie jar and
evidence directory, step 3) on each `aura-curl.sh` call, so the helper cannot reach the dev stack: it refuses
any other `AURATRADE_API`, and it refuses a missing pin in an OM-27 window. Before the first grant, check the target: `GET /api/v1/auth/me`
must answer for the operator account, and `docker compose ... ps` must show the app bound to
`127.0.0.1:8090->8080`. The tests `PaperTestGrantRouteIT`
(these refusals, and the loopback hosts reaching the route) and `PaperTestTraceIT` (grant, propose,
approve, fill, revoke, refusal, and the audit order) cover this path.

## Not covered here

* Automatic freshness gating. The job does not check session data before it runs; step 1 above is manual.
* A network operator console. Approvals and the grant use the loopback routes above, from the operator's own machine; no approval channel is set up beyond that.

* The live provider and the feed. Phase B needs the candle prerequisite, so it depends on entitlement.
* The owner's master switch and account autonomy. This runbook sets neither.
* Live-market observation (Phase A is an offline rehearsal, see observation-mode.md).
