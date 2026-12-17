-- OM-27 Step 5 scoped deltas. Input: a session that first creates and fills temp table om27_scope(isin)
-- from the pinned quarantine list (all 942 ISINs, the header line excluded; see the runbook, Step 5, which pipes it in).
-- Run with: -v run_start=<RUN_START>. Each new row is counted and, separately, counted if its ISIN is in scope.
select 'scope_rows', count(*) from om27_scope;
select 'scope_historical_only', count(*) from instrument i join om27_scope s on s.isin = i.isin where i.identity_scope = 'HISTORICAL_ONLY';
select 'scope_live_master', count(*) from instrument i join om27_scope s on s.isin = i.isin where i.identity_scope = 'LIVE_MASTER';
select 'new_selections', count(*), count(*) filter (where isin in (select isin from om27_scope))
  from nse_bhavcopy_import_selection where selected_at >= :'run_start'::timestamptz;
select 'new_absences', count(*), count(*) filter (where isin in (select isin from om27_scope))
  from nse_bhavcopy_absence where recorded_at >= :'run_start'::timestamptz;
select 'new_raw_candles', count(*), count(*) filter (where i.isin in (select isin from om27_scope))
  from candle_day c join instrument i on i.id = c.instrument_id
 where c.source = 'NSE_BHAVCOPY_RAW' and c.ingested_at >= :'run_start'::timestamptz;
select 'new_extractions', count(*), count(*) filter (where isin in (select isin from om27_scope))
  from historical_identity_extraction where extracted_at >= :'run_start'::timestamptz;

-- Observation rows (the table is empty before the run: Step 2 checks it). Their sum is the number of
-- EQ, BE, BZ, SM, IL and BL rows of the scoped ISINs: 882074.
select 'observation_rows_sum', count(*), coalesce(sum(row_count), 0) from historical_identity_observation;

-- Exact key sets of the rows this run wrote. Each line is: label | count | digest. The digest is the
-- SHA-256 of the sorted keys, one per line with a trailing newline, ordered by byte value ("C"), so it
-- equals the digest the restored rehearsal writes to expected-keys.txt. Step 5 compares the two.
select 'key_selections', count(*), encode(sha256(convert_to(string_agg(x, E'\n' order by x collate "C") || E'\n', 'UTF8')), 'hex')
  from (select s.isin || '|' || a.trading_date::text as x
          from nse_bhavcopy_import_selection s join nse_bhavcopy_archive a on a.id = s.archive_id
         where s.bar_interval = 'DAY' and s.selected_at >= :'run_start'::timestamptz) k;
select 'key_absences', count(*), encode(sha256(convert_to(string_agg(x, E'\n' order by x collate "C") || E'\n', 'UTF8')), 'hex')
  from (select b.isin || '|' || a.trading_date::text as x
          from nse_bhavcopy_absence b join nse_bhavcopy_archive a on a.id = b.archive_id
         where b.recorded_at >= :'run_start'::timestamptz) k;
select 'key_extractions', count(*), encode(sha256(convert_to(string_agg(x, E'\n' order by x collate "C") || E'\n', 'UTF8')), 'hex')
  from (select e.isin || '|' || a.trading_date::text as x
          from historical_identity_extraction e join nse_bhavcopy_archive a on a.id = e.archive_id
         where e.extracted_at >= :'run_start'::timestamptz) k;
select 'key_observations', count(*), encode(sha256(convert_to(string_agg(x, E'\n' order by x collate "C") || E'\n', 'UTF8')), 'hex')
  from (select o.isin || '|' || a.trading_date::text || '|' || o.series || '|' || o.symbol || '|' || o.row_count::text as x
          from historical_identity_observation o join nse_bhavcopy_archive a on a.id = o.archive_id) k;
