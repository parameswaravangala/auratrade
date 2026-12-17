-- OM-27 read-only size of the data the backup leaves out: candle_m1_* partitions and candle_quality (ADR 0078).
-- Read-only: catalogue sizes and planner estimates only. No table is scanned, so the run is cheap even on a large
-- minute-data table. Row counts are estimates (pg_class.reltuples); run a counted check only with the owner's go-ahead.
-- Run with: psql -v ON_ERROR_STOP=1 -U aura -d auratrade -At -f scripts/om27/excluded-data-size.sql
-- The filter must stay the same as the backup's --exclude-table-data patterns in the runbook (P2).
select 'excluded|' || c.relname || '|' || pg_total_relation_size(c.oid) || '|' || greatest(c.reltuples, 0)::bigint
from pg_class c
join pg_namespace n on n.oid = c.relnamespace
where n.nspname = 'public'
  and c.relkind = 'r'
  and (c.relname like 'candle\_m1\_%' or c.relname = 'candle_quality')
order by c.relname;

select 'excluded_total|' || count(*) || '|' || coalesce(sum(pg_total_relation_size(c.oid)), 0) || '|' || coalesce(sum(greatest(c.reltuples, 0)), 0)::bigint
from pg_class c
join pg_namespace n on n.oid = c.relnamespace
where n.nspname = 'public'
  and c.relkind = 'r'
  and (c.relname like 'candle\_m1\_%' or c.relname = 'candle_quality');
