# Simulation: dual datasource

Simulation runs against the isolated transactional database on port 5434 and reads historical candles directly from the existing master on port 5433. The master connection is intentionally not a Spring DataSource bean, so Flyway and the existing transaction manager cannot select it.

## One-time master role setup

Connect to the existing local auratrade database as its administrator (not the simulation database). Create a dedicated login, set its password interactively in psql, and grant only the required reads:

```sql
CREATE ROLE aura_simulation_reader LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
GRANT CONNECT ON DATABASE auratrade TO aura_simulation_reader;
GRANT USAGE ON SCHEMA public TO aura_simulation_reader;
GRANT SELECT ON TABLE public.instrument, public.candle TO aura_simulation_reader;
ALTER ROLE aura_simulation_reader SET default_transaction_read_only = on;
```

In psql use `\\password aura_simulation_reader` to set a strong password without committing it. Ensure the role has no inherited write privileges or CREATE on public. Do not use the normal database owner credentials. The application checks these restrictions on startup.

Set SIMULATION_MASTER_PASSWORD and SIMULATION_DB_PASSWORD in the environment before starting the simulation profile. The existing owner bootstrap credentials are still required for the simulation database. Select a historical symbol and date, check availability, then replay. Missing minute candles block replay; repair the master through the normal data recovery workflow, not the simulation.

## Scope

This slice routes historical replay reads only. The current synthetic instrument identity and experimental research records remain in the isolated database. Other master repositories, shared strategy evaluation, virtual clock, multi-stock replay and point-in-time regime/news access are not yet migrated. No candle copying or provider API calls occur on this path.
