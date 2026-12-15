#!/usr/bin/env bash
# Read-only D5 completeness and impact report for the regime index (Issue #157, Slice 2 review).
#
# Run from the repository root in Git Bash, with the local database up (docker compose up -d db):
#   bash regime-d5-completeness.sh > regime-d5-report.txt
#
# It only reads: one transaction that is rolled back at the end. Nothing is written.
# Settings (environment variables, all optional):
#   FROM=2019-01-01   first as-of session to assess
#   CUTOFF=           last session to assess; default: the last eod-candles window that SUCCEEDED
#                     or was PARTIAL in job_run (the authoritative "data should exist" point)
#   SYMBOL=NIFTY      index trading symbol (auratrade.screener.benchmark)
#   SOURCE=UPSTOX     candle source (UpstoxCandleProvider.NAME, the dev default provider)
#   CAL=src/main/resources/calendar/nse-calendar.csv
#
# The assessed range is FROM..CUTOFF, built from the calendar alone. It does not depend on which bars
# exist, so missing leading, interior and trailing sessions are all found and reported separately.
# A range that reaches into a year the calendar does not cover is reported as UNASSESSABLE.
#
# Assumptions, stated so the reviewer can check them:
#   - Expected sessions come from the calendar file: weekdays that are not HOLIDAY, plus SPECIAL days,
#     only in COVERS years (an uncovered year is reported, not guessed).
#   - A methodology's window starts no earlier than the first stored bar of the index: sessions before
#     the stored history are "not yet held", not "missing" (the methodology then has a shorter window
#     and needs its minimum: 201 bars for nifty-trend, 200 for nifty-above-sma200).
#   - D5 strict: any expected session without a bar inside the window makes the reading UNKNOWN.
#   - Raw stored bars are counted. Adjustment does not add or remove bars, so it cannot change
#     completeness; adjustment rows for the index are listed separately.
set -euo pipefail

FROM=${FROM:-2019-01-01}
CUTOFF=${CUTOFF:-}
SYMBOL=${SYMBOL:-NIFTY}
SOURCE=${SOURCE:-UPSTOX}
CAL=${CAL:-src/main/resources/calendar/nse-calendar.csv}
# How to reach the database. Default: the compose service. Override for another setup, e.g.
#   PSQL="psql -h localhost -p 5433 -U aura -d auratrade"
PSQL=${PSQL:-docker compose exec -T db psql -U aura -d auratrade}

[ -f "$CAL" ] || { echo "calendar file not found: $CAL (run from the repository root)" >&2; exit 1; }

values() { # $1 = row type; prints a SQL VALUES list of dates, or a NULL row when there are none
  local list
  list=$(tr -d '\r' < "$CAL" | grep -E "^$1," | cut -d, -f2 | sed "s/.*/('&'::date)/" | paste -sd, -)
  if [ -z "$list" ]; then echo "(NULL::date)"; else echo "$list"; fi
}
HOL=$(values HOLIDAY)
SPE=$(values SPECIAL)
COV=$(tr -d '\r' < "$CAL" | grep -E '^COVERS,' | cut -d, -f2 | sed "s/.*/(&)/" | paste -sd, -)
[ -n "$COV" ] || { echo "no COVERS rows in $CAL" >&2; exit 1; }

$PSQL -v ON_ERROR_STOP=1 -P pager=off \
  -v from="$FROM" -v cutoff="$CUTOFF" -v symbol="$SYMBOL" -v source="$SOURCE" <<SQL
-- One REPEATABLE READ transaction, rolled back at the end: the temporary views below vanish and
-- nothing is written. (READ ONLY is not used because PostgreSQL refuses CREATE TEMP VIEW in it.)
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ;

CREATE TEMP VIEW d5_cutoff AS
SELECT coalesce(nullif(:'cutoff', '')::date,
                (SELECT max(window_to) FROM job_run
                  WHERE job_name = 'eod-candles' AND status IN ('SUCCEEDED', 'PARTIAL'))) AS cutoff,
       CASE WHEN nullif(:'cutoff', '') IS NOT NULL THEN 'CUTOFF setting'
            ELSE 'last SUCCEEDED/PARTIAL eod-candles window' END AS cutoff_source;

\echo '== Report settings'
SELECT :'from' AS assess_from, c.cutoff AS assess_to, c.cutoff_source, :'symbol' AS symbol,
       :'source' AS candle_source, now() AS run_at
FROM d5_cutoff c;

\echo '== 1. Instrument identity (index rows for the symbol, plus "NIFTY 50" for backlog B-054)'
SELECT i.id, i.exchange, i.segment, i.trading_symbol, i.name,
       (SELECT count(*) FROM candle c WHERE c.instrument_id = i.id AND c.bar_interval = 'DAY') AS day_bars,
       (SELECT string_agg(DISTINCT c.source, ',') FROM candle c
         WHERE c.instrument_id = i.id AND c.bar_interval = 'DAY') AS day_sources
FROM instrument_live i
WHERE i.trading_symbol IN (:'symbol', 'NIFTY 50')
ORDER BY i.id;

CREATE TEMP VIEW d5_base AS  -- temporary, dropped by the ROLLBACK at the end
WITH idx AS (
  SELECT id FROM instrument_live WHERE exchange = 'NSE' AND segment = 'INDEX' AND trading_symbol = :'symbol'
), bars AS (
  SELECT DISTINCT (c.ts AT TIME ZONE 'Asia/Kolkata')::date AS d
  FROM candle c JOIN idx ON c.instrument_id = idx.id
  WHERE c.bar_interval = 'DAY' AND c.source = :'source'
), hol(d) AS (VALUES $HOL), spe(d) AS (VALUES $SPE), cov(y) AS (VALUES $COV),
span AS (
  SELECT least(:'from'::date, (SELECT min(d) FROM bars)) AS start_d,
         (SELECT cutoff FROM d5_cutoff) AS end_d,
         (SELECT min(d) FROM bars) AS first_bar, (SELECT max(d) FROM bars) AS last_bar
), days AS (
  SELECT g::date AS d FROM span, generate_series(span.start_d, span.end_d, interval '1 day') g
), expected AS (
  SELECT d,
         (extract(year FROM d)::int IN (SELECT y FROM cov)) AS covered,
         (d IN (SELECT d FROM spe WHERE d IS NOT NULL)) AS special
  FROM days
  WHERE extract(year FROM d)::int NOT IN (SELECT y FROM cov)          -- uncovered: kept, flagged
     OR (extract(isodow FROM d) < 6 AND d NOT IN (SELECT d FROM hol WHERE d IS NOT NULL))
     OR d IN (SELECT d FROM spe WHERE d IS NOT NULL)
)
SELECT e.d, e.covered, e.special, (b.d IS NOT NULL) AS present,
       CASE WHEN b.d IS NOT NULL THEN NULL
            WHEN (SELECT first_bar FROM span) IS NULL THEN 'NO_BARS_AT_ALL'
            WHEN e.d < (SELECT first_bar FROM span) THEN 'LEADING'
            WHEN e.d > (SELECT last_bar FROM span) THEN 'TRAILING'
            ELSE 'INTERIOR' END AS gap_kind,
       row_number() OVER (ORDER BY e.d) AS rn
FROM expected e LEFT JOIN bars b ON b.d = e.d
WHERE e.covered;

CREATE TEMP VIEW d5_uncovered AS
SELECT DISTINCT extract(year FROM g)::int AS y
FROM generate_series(least(:'from'::date, (SELECT cutoff FROM d5_cutoff)),
                     (SELECT cutoff FROM d5_cutoff), interval '1 day') g
WHERE extract(year FROM g)::int NOT IN (VALUES $COV);

\echo '== 2. Stored history span, calendar coverage of the assessed range, bars on unexpected days'
WITH idx AS (
  SELECT id FROM instrument_live WHERE exchange = 'NSE' AND segment = 'INDEX' AND trading_symbol = :'symbol'
), bars AS (
  SELECT DISTINCT (c.ts AT TIME ZONE 'Asia/Kolkata')::date AS d
  FROM candle c JOIN idx ON c.instrument_id = idx.id
  WHERE c.bar_interval = 'DAY' AND c.source = :'source'
)
SELECT (SELECT min(d) FROM bars) AS first_bar, (SELECT max(d) FROM bars) AS last_bar,
       (SELECT count(*) FROM bars) AS stored_bars,
       (SELECT cutoff FROM d5_cutoff) AS assess_to,
       (SELECT string_agg(y::text, ',' ORDER BY y) FROM d5_uncovered) AS uncovered_years_in_range,
       (SELECT count(*) FROM bars
         WHERE d <= (SELECT cutoff FROM d5_cutoff) AND d NOT IN (SELECT d FROM d5_base)
           AND extract(year FROM d)::int NOT IN (SELECT y FROM d5_uncovered)) AS bars_on_unexpected_days;

\echo '== 3. Completeness of the assessed range (covered years only; see section 2 for uncovered)'
SELECT count(*) AS expected_sessions,
       count(*) FILTER (WHERE present) AS present_bars,
       count(*) FILTER (WHERE NOT present) AS missing_bars,
       count(*) FILTER (WHERE gap_kind = 'LEADING') AS missing_leading,
       count(*) FILTER (WHERE gap_kind = 'INTERIOR') AS missing_interior,
       count(*) FILTER (WHERE gap_kind = 'TRAILING') AS missing_trailing,
       round(100.0 * count(*) FILTER (WHERE present) / nullif(count(*), 0), 3) AS coverage_pct,
       count(*) FILTER (WHERE special) AS special_sessions,
       count(*) FILTER (WHERE special AND NOT present) AS special_missing
FROM d5_base WHERE d >= :'from'::date;

\echo '== 4. Every missing expected bar in the assessed range and the history before it'
SELECT d AS missing_date, to_char(d, 'Dy') AS weekday, special, gap_kind
FROM d5_base WHERE NOT present ORDER BY d;

\echo '== 5. Bars stored on days the calendar does not expect (first 50)'
WITH idx AS (
  SELECT id FROM instrument_live WHERE exchange = 'NSE' AND segment = 'INDEX' AND trading_symbol = :'symbol'
)
SELECT DISTINCT (c.ts AT TIME ZONE 'Asia/Kolkata')::date AS bar_date
FROM candle c JOIN idx ON c.instrument_id = idx.id
WHERE c.bar_interval = 'DAY' AND c.source = :'source'
  AND (c.ts AT TIME ZONE 'Asia/Kolkata')::date <= (SELECT cutoff FROM d5_cutoff)
  AND (c.ts AT TIME ZONE 'Asia/Kolkata')::date NOT IN (SELECT d FROM d5_base)
  AND extract(year FROM c.ts AT TIME ZONE 'Asia/Kolkata')::int NOT IN (SELECT y FROM d5_uncovered)
ORDER BY 1 LIMIT 50;

CREATE TEMP VIEW d5_impact AS
WITH cm AS (
  SELECT d, special, present, rn,
         sum(CASE WHEN present THEN 0 ELSE 1 END) OVER (ORDER BY rn) AS miss_upto
  FROM d5_base
), calc AS (
  SELECT a.d, a.present, a.rn,
         least(a.rn, 1000) AS trend_window,
         a.miss_upto - coalesce((SELECT miss_upto FROM cm b WHERE b.rn = a.rn - least(a.rn, 1000)), 0)
           AS trend_missing,
         CASE WHEN a.rn >= 200
              THEN a.miss_upto - coalesce((SELECT miss_upto FROM cm b WHERE b.rn = a.rn - 200), 0)
         END AS sma_missing
  FROM cm a
)
SELECT d, rn,
  CASE WHEN NOT present THEN 'UNKNOWN_ASOF_BAR_MISSING'
       WHEN trend_window < 201 THEN 'UNKNOWN_SHORT_HISTORY'
       WHEN trend_missing > 0 THEN 'UNKNOWN_GAP_IN_WINDOW'
       ELSE 'EVALUABLE' END AS trend_status,
  CASE WHEN NOT present THEN 'UNKNOWN_ASOF_BAR_MISSING'
       WHEN sma_missing IS NULL THEN 'UNKNOWN_SHORT_HISTORY'
       WHEN sma_missing > 0 THEN 'UNKNOWN_GAP_IN_WINDOW'
       ELSE 'EVALUABLE' END AS sma_status,
  trend_window, trend_missing, sma_missing
FROM calc;

\echo '== 6. D5 impact per methodology, as-of sessions from the assessment start'
SELECT 'nifty-trend@1.0.0' AS methodology, trend_status AS status, count(*) AS sessions
FROM d5_impact WHERE d >= :'from'::date GROUP BY 2
UNION ALL
SELECT 'nifty-above-sma200@1.0.0', sma_status, count(*)
FROM d5_impact WHERE d >= :'from'::date GROUP BY 2
ORDER BY 1, 2;

\echo '== 7. UNKNOWN date ranges per methodology (consecutive expected sessions with the same status)'
WITH s AS (
  SELECT 'nifty-trend@1.0.0' AS m, d, rn, trend_status AS st FROM d5_impact WHERE d >= :'from'::date
  UNION ALL
  SELECT 'nifty-above-sma200@1.0.0', d, rn, sma_status FROM d5_impact WHERE d >= :'from'::date
), g AS (
  SELECT m, d, st, rn - row_number() OVER (PARTITION BY m, st ORDER BY rn) AS grp FROM s
)
SELECT m AS methodology, st AS status, min(d) AS from_session, max(d) AS to_session, count(*) AS sessions
FROM g WHERE st <> 'EVALUABLE'
GROUP BY m, st, grp ORDER BY m, from_session;

\echo '== 8. The latest 10 sessions (is the current reading affected?)'
SELECT d, trend_status, trend_window, trend_missing, sma_status, sma_missing
FROM d5_impact ORDER BY d DESC LIMIT 10;

\echo '== 9. Price adjustments recorded for the index (adjustment identity input)'
SELECT pa.ex_date, pa.status, pa.factor, pa.source, pa.candle_source
FROM price_adjustment pa JOIN instrument_live i ON i.id = pa.instrument_id
WHERE i.exchange = 'NSE' AND i.segment = 'INDEX' AND i.trading_symbol = :'symbol'
ORDER BY pa.ex_date;

\echo '== 10. Backfill items for the index that failed or are pending (repair history)'
SELECT r.id AS request_id, bi.status, bi.attempts, bi.candles_stored, bi.last_error, bi.updated_at
FROM backfill_item bi JOIN backfill_request r ON r.id = bi.request_id
JOIN instrument_live i ON i.id = bi.instrument_id
WHERE i.exchange = 'NSE' AND i.segment = 'INDEX' AND i.trading_symbol = :'symbol'
  AND bi.status <> 'DONE'
ORDER BY bi.updated_at DESC LIMIT 20;

\echo '== 11. Latest EOD job runs (current-session readiness)'
SELECT id, job_name, status, window_from, window_to, finished_at
FROM job_run WHERE job_name IN ('eod-candles', 'price-adjustments')
ORDER BY id DESC LIMIT 6;

\echo '== 12. Verdict'
SELECT CASE
         WHEN (SELECT cutoff FROM d5_cutoff) IS NULL THEN 'UNASSESSABLE: no cutoff (no completed eod-candles run and no CUTOFF set)'
         WHEN EXISTS (SELECT 1 FROM d5_uncovered) THEN 'UNASSESSABLE: the calendar does not cover year(s) '
              || (SELECT string_agg(y::text, ',' ORDER BY y) FROM d5_uncovered) || ' in the assessed range'
         WHEN EXISTS (SELECT 1 FROM d5_base WHERE d >= :'from'::date AND NOT present)
              THEN 'INCOMPLETE: ' || (SELECT count(*) FROM d5_base WHERE d >= :'from'::date AND NOT present)
                   || ' expected bar(s) missing'
         ELSE 'COMPLETE: every expected session from ' || :'from' || ' to '
              || (SELECT cutoff FROM d5_cutoff) || ' has a bar'
       END AS verdict;

ROLLBACK;
SQL
