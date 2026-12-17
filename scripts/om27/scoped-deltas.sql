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
