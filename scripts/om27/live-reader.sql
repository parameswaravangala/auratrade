-- OM-27 live reader and exposure checks, after V82 (instrument_live exists). Run after Step 1, after Step 5 and after Step 6.
-- Run with: -v max_id=<largest instrument id at V78>. The first line uses the same projection and label as digests.sql,
-- so it must equal the 'instrument' line of pre.txt exactly. It reads the whole live view, not only the pre-run ids:
-- a row added by the run with a higher id must not reach the live reader either.
select 'instrument', count(*), encode(sha256(convert_to(coalesce(string_agg(x, E'\n' order by x), ''), 'UTF8')), 'hex')
  from (select (id, exchange, trading_symbol, series, segment, instrument_type, name, exchange_token, tick_size, lot_size, first_seen_on, last_seen_on, isin)::text as x
          from instrument_live) s;
select 'live_not_live_master', count(*) from instrument_live where identity_scope <> 'LIVE_MASTER';
select 'historical_only_rows', count(*) from instrument where identity_scope = 'HISTORICAL_ONLY';
select 'exposure_watchlist', count(*) from watchlist_item w join instrument i on i.id = w.instrument_id where i.identity_scope = 'HISTORICAL_ONLY';
select 'exposure_paper_position', count(*) from paper_position p join instrument i on i.id = p.instrument_id where i.identity_scope = 'HISTORICAL_ONLY';
select 'exposure_paper_order', count(*) from paper_order o join instrument i on i.id = o.instrument_id where i.identity_scope = 'HISTORICAL_ONLY';
