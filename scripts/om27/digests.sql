-- OM-27 pre-run digests over the V78 columns only (docs/runbooks/om27-historical-identity-migration.md, P4 and Step 5).
-- Run with: -v max_id=<largest instrument id at V78> -v run_start=<RUN_START, or infinity for P4>
-- Rows stamped at or after run_start are excluded, so Step 5 compares the pre-existing rows only.
-- Each line is: label | count | sha256 (or a checksum). Compare outputs with diff; any difference stops the run.
select 'instrument', count(*), encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select (id, exchange, trading_symbol, series, segment, instrument_type, name, exchange_token, tick_size, lot_size, first_seen_on, last_seen_on, isin)::text as x
          from instrument where id <= :max_id) s;
select 'provider_keys', count(*), encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select (provider, provider_key, instrument_id, first_seen_on, last_seen_on)::text as x from instrument_provider_key) s;
select 'archives', count(*), encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select (id, trading_date, file_name, file_sha256, file_bytes, data_rows)::text as x from nse_bhavcopy_archive) s;
select 'absences', count(*), encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select (archive_id, isin, reason, recorded_at)::text as x from nse_bhavcopy_absence where recorded_at < :'run_start'::timestamptz) s;
select 'selections', count(*), encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select (archive_id, instrument_id, isin, bar_interval, source, ts, origin, selected_at)::text as x from nse_bhavcopy_import_selection where selected_at < :'run_start'::timestamptz) s;
select 'raw_candles', count(*), encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select (instrument_id, bar_interval, ts, open, high, low, close, volume, source, ingested_at, history_confirmed_at)::text as x
          from candle_day where source = 'NSE_BHAVCOPY_RAW' and ingested_at < :'run_start'::timestamptz) s;
select 'other_day_count', count(*) from candle_day where source <> 'NSE_BHAVCOPY_RAW';
select 'other_intraday_count', count(*) from candle_intraday;
select 'other_candles_checksum', coalesce(sum(hashtext(x)::bigint), 0)::text from (
  select (instrument_id, bar_interval, ts, open, high, low, close, volume, source, ingested_at, history_confirmed_at)::text as x from candle_day where source <> 'NSE_BHAVCOPY_RAW'
  union all
  select (instrument_id, bar_interval, ts, open, high, low, close, volume, source, ingested_at, history_confirmed_at)::text from candle_intraday) s;
