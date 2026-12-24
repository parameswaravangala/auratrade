-- Omega Track B's read-only door to the market database: views of market data, and one login that can read
-- only those views. Adds a schema and two roles; changes no table, no row and no application setting.
--   Install: psql --single-transaction -v ON_ERROR_STOP=1 -f omega-market-reader.sql   (as the administrator)
--   Then set the password with \password omega_market_ro. Until then nobody can sign in with it.
--   Remove:  drop schema omega_market cascade; drop owned by omega_market_owner, omega_market_ro;
--            drop role omega_market_ro, omega_market_owner;
create role omega_market_owner nologin nosuperuser nocreatedb nocreaterole noinherit noreplication nobypassrls;
create role omega_market_ro login nosuperuser nocreatedb nocreaterole noinherit noreplication nobypassrls
  connection limit 3;
alter role omega_market_ro set default_transaction_read_only = on;
alter role omega_market_ro set statement_timeout = '30s';
alter role omega_market_ro set lock_timeout = '2s';
alter role omega_market_ro set idle_in_transaction_session_timeout = '30s';
alter role omega_market_ro set max_parallel_workers_per_gather = 0;
alter role omega_market_ro set work_mem = '16MB';
alter role omega_market_ro set temp_file_limit = '256MB';
alter role omega_market_ro set search_path = omega_market;

create schema omega_market;
grant usage on schema public to omega_market_owner;
grant usage on schema omega_market to omega_market_owner, omega_market_ro;
-- The views read with their owner's rights, so the owner may read exactly these tables and nothing else.
grant select on public.instrument, public.instrument_live, public.instrument_provider_key, public.index_constituent,
  public.nifty500_observation, public.nifty500_observation_member, public.candle_day, public.candle_m1,
  public.price_adjustment, public.price_adjustment_observation, public.market_intelligence_source_document,
  public.market_intelligence_event, public.news_shown to omega_market_owner;

create view omega_market.instrument as
  select i.id, i.exchange, i.trading_symbol, i.series, i.segment, i.name, i.isin, i.tick_size, i.lot_size,
         i.first_seen_on, i.last_seen_on, k.provider, k.provider_key
  from public.instrument_live i left join public.instrument_provider_key k on k.instrument_id = i.id;
-- Members as each snapshot was observed, so a past day never sees today's list.
create view omega_market.nifty500_member as
  select o.observed_at, o.source_url, m.isin, m.trading_symbol, m.company_name, m.industry
  from public.nifty500_observation o join public.nifty500_observation_member m on m.observation_id = o.id;
-- ts is the bar's start and ingested_at when this database first had it (point-in-time availability).
-- Prices are as stored: not adjusted here for later splits.
create view omega_market.candle_daily as
  select instrument_id, ts, open, high, low, close, volume, source, ingested_at, history_confirmed_at
  from public.candle_day;
create view omega_market.candle_minute as
  select instrument_id, ts, open, high, low, close, volume, source, ingested_at
  from public.candle_m1 where bar_interval = 'MINUTE_1';
create view omega_market.price_adjustment as
  select instrument_id, candle_source, ex_date, factor, status, detected_at from public.price_adjustment;
create view omega_market.price_adjustment_observation as
  select instrument_id, candle_source, ex_date, factor, status, observed_at, removed
  from public.price_adjustment_observation;
create view omega_market.news as
  select d.id, d.source_name, d.canonical_url, d.title, d.published_at, d.source_available_at, d.ingested_at,
         d.ingestion_status, e.event_type, e.materiality, e.instrument_id, e.resolution_status, e.event_at
  from public.market_intelligence_source_document d
  left join public.market_intelligence_event e on e.source_document_id = d.id;
-- How long news took to arrive here and to reach a screen.
create view omega_market.news_shown as
  select story_id, headline, published_at, received_at, shown_at from public.news_shown;

do $$ declare v text; begin
  for v in select viewname from pg_views where schemaname = 'omega_market' loop
    execute format('alter view omega_market.%I owner to omega_market_owner', v);
    execute format('grant select on omega_market.%I to omega_market_ro', v);
  end loop;
end $$;
