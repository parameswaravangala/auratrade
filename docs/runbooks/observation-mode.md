# Observation mode (OM-27 Phase A)

Phase A is an **offline rehearsal**, not live observation. The observation profile turns on nothing
outside the database, so it cannot observe the market. Live observation (a provider, a feed or a
provider window) is a separate phase that needs its own release, entitlement and owner authorisation.

Observation mode is a separate, deployable configuration for the app that turns on nothing outside
the database: no provider, no live feed, no scheduled job, no news or feed poll, no historical
import, no paper activity and no paper-test scope. It is **not started by this change**. Starting
it needs owner authorisation, and any live provider or feed step needs a separate founder
operational release (OM-27 #11061, #11062).

It does not replace restricted mode. The restricted instance (`docker-compose.restricted.yml`,
[restricted-mode.md](restricted-mode.md)) keeps running and is never modified by this runbook.

## What it is

| Item | Where |
| --- | --- |
| Profile `observation` | `src/main/resources/application-observation.yml` |
| Compose override | `docker-compose.observation.yml` (with the base file, `--profile app`): no restart policy, no published host port |
| Startup guard | `ObservationModeGuard` (initializer, before any bean): refuses any outside switch on, the paper-test scope, a job allowlist, or another profile |
| Preflight | `scripts/security/observation-preflight.sh` (resolves the config and prints PASS or FAIL per check; no values) |
| Evidence test | `ObservationProfileIT` (boots the profile; asserts zero scheduled tasks and the paper-test scope off) |

## Dependency matrix

| Switch (observation) | Value | Effect | Checked by |
| --- | --- | --- | --- |
| `AURATRADE_JOBS_ENABLED` | false | No `@ConditionalOnProperty(auratrade.jobs.enabled)` bean is created: paper, watchlist, EOD, ranking, shadow, backfill and overview warm-up are absent | Preflight; `ObservationProfileIT` |
| `AURATRADE_EXTERNAL_FETCH_ENABLED` | false | `ExternalFetchGate` refuses the four outbound paths before any call | Preflight; `ExternalFetchRefusalTest` |
| `AURATRADE_MARKETDATA_UPSTOX_STREAM_ENABLED` | false | No live feed connection and no tick ingestion | Preflight |
| `AURATRADE_MARKETDATA_HISTORICAL_IDENTITY_ENABLED` | false | No historical import | Preflight |
| `AURATRADE_NEWS_SHADOW_REVIEW_ENABLED` | false | No shadow review | Preflight |
| `AURATRADE_NEWS_FEED_MONITOR_ALLOWED_SOURCES` | empty | No feed allowlisted | Preflight |
| `AURATRADE_PAPER_TEST_ENABLED` | false | Paper-test scope off (OM-27) | Preflight; `PaperTestScopeDefaultIT` |
| `env_file` | reset | `.env` is not read, so no Upstox token reaches the container | Preflight |
| Network | `default` and `observation_db` only (internal) | Reaches its own disposable database and nothing else; never the master database | Preflight |

The profile name is `observation`, so `dev`, `prod` and `simulation` are never active, and the
restricted guard is unchanged.

## Evidence that nothing runs on a timer

`ObservationProfileIT` boots the application with profile `observation` and reads every
`ScheduledTaskHolder` bean. The result is an empty list of scheduled tasks. Scheduled tasks are the
only timers the app registers; a passing run therefore means no job, poll, backfill or paper
session is scheduled.

Startup listeners that run once at ready time, not on a timer:

* `MoveWatchService.warm` (ApplicationReady): computes the move watch from stored candles in the
  database. It makes no provider or outside call.
* `StartupCatchUpCompleted` listeners (intelligence, paper, watchlist): only fire when the job
  runner starts, which needs `auratrade.jobs.enabled`, so they do not run under observation.
* `OwnerBootstrap` (ApplicationRunner): creates the first owner from `.env` values only when they
  are set; the observation container has no `.env`, so it does nothing.

The MoveWatch warm-up is a database read, not a provider contact, and is accepted for Phase A. It
is recorded here rather than changed.

## Feed persistence

Under Phase A the live feed is off, so observation writes nothing from a feed: no ticks, quotes or
candles arrive. Apart from sign-in and audit rows written by user actions, observation writes nothing to any database except its own disposable copy, where Flyway creates the
schema. Turning the feed on in a later phase changes this and needs its own
release, which is why it is out of this change.

## Start (not to be run without owner authorisation)

```
bash scripts/security/observation-preflight.sh
docker compose -p auratrade-observation -f docker-compose.yml -f docker-compose.observation.yml --profile app up -d app
```

Run the preflight first. It must print `PREFLIGHT PASS`. The start command uses its own project
name. The app waits for `observation-db` to report healthy; the command never starts the master `db`. Never run `up`
without `-p auratrade-observation` and the observation overlay pair (`-f docker-compose.yml -f docker-compose.observation.yml`). Set `OBSERVATION_DB_PASSWORD` in the shell first.

## Bounded run, stop and rollback

* Runtime: the owner names an end time when authorising the start. The stop is performed at that
  time; nothing restarts the container automatically (`restart` is not set in the override).
* Stop:
  `docker compose -p auratrade-observation -f docker-compose.yml -f docker-compose.observation.yml stop app`
* Rollback: stop the observation app as above, then remove only that container with
  `docker compose -p auratrade-observation -f docker-compose.yml -f docker-compose.observation.yml rm -f app`.
  The restricted instance and the main stack are not touched.
* Abort (stop immediately, then report): any scheduled task or outside call appears in the logs; a
  refused flag check fails at start; the database or the restricted instance shows an unexpected
  change.

## Not covered here

* Provider entitlement, the calendar window and the live feed. Phase A connects to nothing.
* Phase B: named job allowlist, single-account and date-window enforcement before lease, plan and
  execute, and the owner master-switch decision. Those are separate steps.
* Container health and startup in a real deployment. The preflight checks the resolved
  configuration, and `ObservationProfileIT` checks the application under the profile. Neither starts
  the container.
