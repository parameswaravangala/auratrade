-- AT-20: bounded read-only evidence for an explicit inclusive session range.
-- Execute through psql with -v from=YYYY-MM-DD -v through=YYYY-MM-DD.
\set ON_ERROR_STOP on
\pset pager off
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL statement_timeout = '60s';
SET LOCAL lock_timeout = '5s';
SET LOCAL TIME ZONE 'Asia/Kolkata';

-- Fail closed on reversed or unreasonably large ranges.
SELECT 1 / CASE WHEN :'through'::date - :'from'::date BETWEEN 0 AND 31
                THEN 1 ELSE 0 END AS range_valid;

\echo '== Evidence metadata (stored input identity, not a full dataset checksum)'
SELECT current_timestamp AS captured_at, :'from'::date AS from_session,
       :'through'::date AS through_session, current_setting('server_version') AS postgres_version,
       current_setting('transaction_read_only') AS read_only;

\echo '== EOD and strategy job attempts (includes retries; no raw exception text)'
SELECT id, job_name, status, window_from, window_to, items_ok, items_failed,
       started_at, finished_at,
       round(extract(epoch FROM finished_at - started_at)::numeric, 3) AS elapsed_seconds
FROM job_run
WHERE job_name IN ('eod-candles', 'eod-strategy-runs')
  AND window_from <= :'through'::date AND window_to >= :'from'::date
ORDER BY started_at, id;

\echo '== Stored runs, actual row reconciliation and input identity'
WITH selected AS (
  SELECT r.*, row_number() OVER (
    PARTITION BY strategy_id, strategy_version, session_date ORDER BY id DESC
  ) AS newest_rank
  FROM strategy_run r
  WHERE session_date BETWEEN :'from'::date AND :'through'::date
), actual AS (
  SELECT e.run_id, count(*) AS actual_rows,
         count(*) FILTER (WHERE evaluation_status = 'PASSED') AS passed,
         count(*) FILTER (WHERE evaluation_status = 'PARTIAL') AS partial,
         count(*) FILTER (WHERE evaluation_status = 'FAILED') AS failed,
         count(*) FILTER (WHERE evaluation_status = 'NOT_EVALUATED') AS not_evaluated,
         count(*) FILTER (WHERE evaluation_status = 'SKIPPED') AS skipped,
         count(*) FILTER (WHERE evaluation_status = 'ERROR') AS errors
  FROM strategy_evaluation e JOIN selected s ON s.id = e.run_id
  GROUP BY e.run_id
)
SELECT s.id, s.strategy_id, s.strategy_version, s.session_date, s.status,
       s.newest_rank = 1 AS latest, s.provider, s.universe_scope,
       s.universe_count AS recorded_universe, s.covered_count, s.coverage_pct,
       s.evaluation_count AS recorded_rows, coalesce(a.actual_rows, 0) AS actual_rows,
       s.passed_count, s.partial_count, s.failed_count, s.not_evaluated_count,
       s.skipped_count, s.error_count,
       CASE WHEN s.evaluation_count = coalesce(a.actual_rows, 0)
         AND s.passed_count = coalesce(a.passed, 0)
         AND s.partial_count = coalesce(a.partial, 0)
         AND s.failed_count = coalesce(a.failed, 0)
         AND s.not_evaluated_count = coalesce(a.not_evaluated, 0)
         AND s.skipped_count = coalesce(a.skipped, 0)
         AND s.error_count = coalesce(a.errors, 0)
         THEN 'MATCH' ELSE 'MISMATCH' END AS row_reconciliation,
       s.failure_code, s.supersedes_run_id, s.app_version, s.data_as_of,
       s.universe_hash, s.input_hash, s.idempotency_key,
       md5(v.descriptor::text) AS descriptor_identity_md5,
       md5(v.parameters::text) AS parameters_identity_md5,
       s.started_at, s.completed_at,
       round(extract(epoch FROM s.completed_at - s.started_at)::numeric, 3) AS elapsed_seconds
FROM selected s JOIN strategy_version v
  ON v.strategy_id = s.strategy_id AND v.version = s.strategy_version
LEFT JOIN actual a ON a.run_id = s.id
ORDER BY s.session_date, s.strategy_id, s.strategy_version, s.id;

\echo '== EOD windows without any stored run on their ending session'
SELECT DISTINCT j.window_to AS session_date
FROM job_run j
WHERE j.job_name = 'eod-candles' AND j.status IN ('SUCCEEDED', 'PARTIAL')
  AND j.window_to BETWEEN :'from'::date AND :'through'::date
  AND NOT EXISTS (SELECT 1 FROM strategy_run r WHERE r.session_date = j.window_to)
ORDER BY 1;
-- This is an observed job-window check, not an exchange-calendar completeness proof.

\echo '== Physical storage, all history, including indexes'
SELECT rel, pg_table_size(rel::regclass) AS table_bytes,
       pg_indexes_size(rel::regclass) AS index_bytes,
       pg_total_relation_size(rel::regclass) AS total_bytes
FROM (VALUES ('strategy_version'), ('strategy_run'), ('strategy_evaluation')) AS t(rel)
ORDER BY rel;

ROLLBACK;
\echo '== Capture finished (read-only; no job triggered)'
