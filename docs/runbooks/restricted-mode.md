# Restricted mode (OM-27)

Restricted mode runs the app with no outside fetches, no scheduled or manual jobs, no live feed,
no historical import, no shadow review and no feed allowlist. It is for an owner-controlled
restart while the OM-27 review is open. It does not change scientific gates or owner switches.

## Start

Only with owner authorisation. Use the override in the repository root and the app profile:

```
bash scripts/security/restricted-preflight.sh
docker compose -p auratrade-restricted -f docker-compose.yml -f docker-compose.restricted.yml --profile app up -d --no-deps app
```

Run the preflight first; it must print `PREFLIGHT PASS`. The start command uses its own project
name and `--no-deps`, so it creates only the restricted app and never recreates or removes the
main stack's containers. Never run `up` without `-p auratrade-restricted` and `--no-deps`.

Do not print the resolved config: `docker compose config` shows secret values. The preflight is the
only check. It needs docker compose and jq, and prints check names with PASS or FAIL only.

## What is enforced, and where

| Control | Set by | Checked by |
| --- | --- | --- |
| Profile `restricted` | `docker-compose.restricted.yml` (env), `application-restricted.yml` | Preflight; guard |
| No `.env` read | `env_file: !reset []` in the override | Preflight (no env_file; no UPSTOX_ keys) |
| External fetch off | `AURATRADE_EXTERNAL_FETCH_ENABLED=false`, `application-restricted.yml` | Guard; `ExternalFetchGate` on the four reviewed outbound paths: exchange RSS collect, feed poll, Upstox news, MOSPI CPI |
| Jobs off | `AURATRADE_JOBS_ENABLED=false` | Guard; `JobRunner` refuses every trigger |
| Live feed off | `AURATRADE_MARKETDATA_UPSTOX_STREAM_ENABLED=false` | Guard |
| Historical import off | `AURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ENABLED=false` | Guard |
| Shadow review off | `AURATRADE_NEWS_SHADOW_REVIEW_ENABLED=false` | Guard |
| Feed allowlist empty | `AURATRADE_NEWS_FEED_MONITOR_ALLOWED_SOURCES=""` | Guard |
| Dev profile excluded | Guard refuses `dev`, `prod`, `simulation` combined with `restricted` | Guard (startup, before any bean) |

The guard runs as an application context initializer, before any bean is created. A refusal stops
startup with a message that names the setting. It never prints a value.

## HTTP contract under restricted

Signed-in owner unless stated. Owner-only means `ROLE_OWNER`.

| Route | Result | Why |
| --- | --- | --- |
| Any `/api/v1/**` without sign-in | 401 | Sign-in is required everywhere except health. |
| `GET /api/v1/jobs/dashboard` as an account holder | 403 | Owner-only. |
| `GET /api/v1/jobs/dashboard` as owner | 200 | Read-only dashboard (`JobsDashboardController`, profile `dev` or `restricted`). |
| `POST /api/v1/jobs/{name}/run` as owner | 409 | Refused before any lease, plan or execute (`JobRunner.ExecutionDisabled`). |
| `POST /api/v1/jobs/backfills/{id}/cancel`, `.../executions/{id}/cancel` | Allowed | Cancellation only; no provider call. |
| `POST /api/v1/operations/intelligence/exchange-feeds/{feed}/collect` | 503 | Refused by `ExternalFetchGate` before any fetch or write. |
| `GET /api/v1/operations/intelligence/instrument-news` | 503 | Refused before any Upstox call. |
| `GET /api/v1/operations/intelligence/macro/india-cpi` | 503 | Refused before any MOSPI call. |
| `/dev/**` endpoints and other `@Profile("dev")` controllers | 404 | No bean under restricted. Checked by source search: every `/dev` mapping is in a `@Profile("dev")` controller. |

The 503 body is a problem detail whose detail says "external fetches are disabled"; no outside
call is made and nothing is written.

Covered by `RestrictedProfileIT` (full context, real security filters) and by the unit tests in
`ExternalFetchRefusalTest`, `ExternalFetchAdviceTest` and `RestrictedModeGuardTest`.

## Not covered here

- The `.env` file still holds Upstox tokens in the main checkout. The override keeps them out of
  the container; whether they should stay on the host is an owner decision.
- Restart, import, job and feed activation need owner authorisation. None is given by this runbook.
