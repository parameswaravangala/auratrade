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
| No `.env`, no host port, no restart policy | Compose | Start |

## Preflight

```
export PAPER_TEST_ACCOUNT_ID=<id> PAPER_TEST_FROM=<yyyy-MM-dd> PAPER_TEST_TO=<yyyy-MM-dd>
bash scripts/security/paper-test-preflight.sh
```

It must print `PREFLIGHT PASS`. It cannot check the account, the calendar or the session data; the
app checks the account and the calendar before each run and refuses otherwise. Session data
(completed end-of-day bars, radar ranking) is not checked yet, so a run can simply find nothing to do. Do not print the resolved config: it shows secret values. Set the three
variables in the shell only, never in a committed file.

## Start (not to be run without written authorisation)

```
docker compose -p auratrade-paper-test -f docker-compose.yml -f docker-compose.paper-test.yml --profile app up -d --no-deps app
```

## Bounded run, stop and rollback

* Window: `PAPER_TEST_FROM` to `PAPER_TEST_TO`, both inclusive, in IST. The window must sit inside
  calendar-covered years. After the last day, every run is refused.
* Stop: `docker compose -p auratrade-paper-test -f docker-compose.yml -f docker-compose.paper-test.yml stop app`
* Rollback: stop as above, then `rm -f app` with the same project name. The restricted instance,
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
2. **Sign in as the owner**: `scripts/dev/aura-curl.sh signin <owner>`.
3. **Grant** the marker, with the reason and the authorisation reference in the note:

   ```
   scripts/dev/aura-curl.sh POST /api/v1/owner/accounts/<id>/paper-test/grant '{"note":"<reason and reference>"}'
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
   scripts/dev/aura-curl.sh POST /api/v1/owner/accounts/<id>/paper-test/revoke '{"note":"<reason>"}'
   ```

   A revoked marker is terminal for that account. A new run needs a new dedicated account (the
   founder confirms this rule; it is the current design).

The owner routes refuse, before sign-in, a Host that is not loopback and a cross-origin `Origin`
(403). A write without the `X-XSRF-TOKEN` header is refused (403). The compose file publishes no
port, so the operator works from the same machine as the app. The tests `PaperTestGrantRouteIT`
(these refusals, and the loopback hosts reaching the route) and `PaperTestTraceIT` (grant, propose,
approve, fill, revoke, refusal, and the audit order) cover this path.

## Not covered here

* Automatic freshness gating. The job does not check session data before it runs; step 1 above is manual.
* A network operator console. Approvals and the grant use the loopback routes above, from the operator's own machine; no approval channel is set up beyond that.

* The live provider and the feed. Phase B needs the candle prerequisite, so it depends on entitlement.
* The owner's master switch and account autonomy. This runbook sets neither.
* Live-market observation (Phase A is an offline rehearsal, see observation-mode.md).
