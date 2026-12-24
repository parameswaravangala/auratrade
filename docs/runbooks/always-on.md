# Runbook: always-on paper environment

The scheduled jobs (instrument master 07:00, EOD candles 19:30, price adjustments 20:00, paper
trading from 20:15, backfill every 15 minutes; all IST) run only while a backend with jobs enabled
is running. This stack keeps one running in Docker and backs the database up every night.

## What runs

`docker compose --profile app up -d` from the main checkout (`C:\WorkSpace\auratrade`) starts:

| Service | What | Restart |
|---|---|---|
| `db` | PostgreSQL 17 + pgvector, `127.0.0.1:5433` | unless stopped |
| `app` | The backend built from this checkout, dev profile, jobs on, `127.0.0.1:8080` | unless stopped |
| `backup` | One `pg_dump` a day at or after 21:30 IST into `.\backups`, newest 14 kept | unless stopped |

- The app runs the dev profile because the paper API and the `/dev` endpoints the UI calls exist
  only there until sign-in lands (B-031). The local-only request guard still applies, and every
  port is bound to loopback only.
- Secrets come from `.env` (`UPSTOX_ANALYTICS_TOKEN`, `DB_PASSWORD`); see `.env.example`.
- Run compose from the main checkout only. In a worktree, compose uses the folder name as the
  project name and would create a second, empty database volume.
- The UI is not part of the stack. Start it when you want to decide: `npm --prefix ui run dev`
  (http://localhost:5173, proxies to 8080).

## Daily timeline (IST)

| Time | Job | If it was missed |
|---|---|---|
| 07:00 | instrument master | startup catch-up |
| 19:30 | EOD candles | startup catch-up (up to 30 trading days) |
| 20:00 | price adjustments | startup catch-up |
| 20:15, then every 30 min to 23:45 | paper trading: fills, exits, next session's proposals | the next half-hour run, or the startup catch-up |
| 21:30 or later | backup | the next 10-minute check |
| before 09:15 | **you** approve or reject proposals in the paper screen | proposals expire |

## Limits: say these plainly

- **The machine must be awake.** If the laptop sleeps or is off at 19:30 to 23:45, nothing runs.
  The startup catch-up heals data and paper sessions when it wakes, but proposals made after 09:15
  for that day can no longer be decided, so they expire. In Windows power settings, set "When
  plugged in, put the device to sleep after: Never", and start Docker Desktop at sign-in
  (Docker Desktop: Settings > General > "Start Docker Desktop when you sign in").
- Backups are on the same disk as the database. They protect against a bad migration or a broken
  volume, not against losing the laptop. An off-machine copy (R1-10) needs a destination you
  choose.
- Failures are still only log lines (B-027). Check the job history each morning until alerts land.

## Start, update, stop

PowerShell, from `C:\WorkSpace\auratrade`:

```powershell
docker compose --profile app up -d --build
```

Run the same command after pulling new code; it rebuilds the image and restarts the app. The
build takes a few minutes the first time (Maven downloads inside the image).

Before starting the stack, stop any other backend started with `./mvnw spring-boot:run` on port
8080. Research backends for gate runs or sweeps must run with jobs off and on another port:

```powershell
$env:SPRING_PROFILES_ACTIVE="dev"; $env:AURATRADE_JOBS_ENABLED="false"; $env:SERVER_PORT="8082"; ./mvnw spring-boot:run
```

Stop everything (data stays in the volume):

```powershell
docker compose --profile app down
```

## Check that it is healthy

```powershell
docker compose --profile app ps
```

```powershell
curl.exe -s http://localhost:8080/actuator/health
```

```powershell
curl.exe -s http://localhost:8080/dev/jobs/runs
```

```powershell
docker compose logs --tail 50 app
```

The Data Health screen in the UI shows the same job history.

## Backups and restore

Dumps are `.\backups\auratrade-YYYY-MM-DD.dump` (custom format). They leave out the data of the
1-minute candle partitions (`candle_m1_*`) and of `candle_quality` (ADR 0078). After a restore,
1-minute history is empty: load it again with
`POST /dev/marketdata/backfills/intraday?interval=MINUTE_1&from=2022-01-01&to=<yesterday>` (about
two days unattended). With `AURATRADE_JOBS_MINUTE_HISTORY_ENABLED=true` each new session is then
queued by itself after midnight, once no other minute request is open; loading runs 00:00 to 06:00
IST. It adds about 4 GB a month. Live-feed bars of the restored days are lost. Check the newest:

```powershell
docker compose logs --tail 5 backup
```

Restore test into a scratch database, which leaves the real one untouched (Git Bash):

```bash
docker compose exec -T db createdb -U aura restore_check
docker compose exec -T db pg_restore -U aura -d restore_check --no-owner < backups/auratrade-YYYY-MM-DD.dump
docker compose exec -T db psql -U aura -d restore_check -c "select count(*) from candle"
docker compose exec -T db dropdb -U aura restore_check
```

Real restore, after a broken volume or a bad migration. This replaces the live database:

1. Stop the app: `docker compose stop app`.
2. Recreate the database and restore (Git Bash):

   ```bash
   docker compose exec -T db dropdb -U aura auratrade
   docker compose exec -T db createdb -U aura auratrade
   docker compose exec -T db pg_restore -U aura -d auratrade --no-owner < backups/auratrade-YYYY-MM-DD.dump
   ```

3. Start the app: `docker compose --profile app up -d`. Flyway checks the schema at startup, and
   the startup catch-up loads whatever the backup is missing.

## Held shares that leave the EQ series, and stop alerts

- NSE can move a share from EQ to another series such as BE. Strategies still pick EQ shares only, but
  a share that is held or on a watchlist keeps its live price, its daily candles (missing sessions are
  filled first) and its stock page. The `eod-candles` job detail names any it could not load.
- Where live prices are on, held shares are compared with their stops every 30 seconds. A share at or
  below its stop gives one CRITICAL notification per account and session (`paper_stop_alert`) to the
  account's holder, or to the owners. The alert sells nothing; the paper job still proposes the sale.
