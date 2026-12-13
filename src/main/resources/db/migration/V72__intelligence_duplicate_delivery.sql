-- Each repeat resolved by ingestion, including a concurrent delivery that loses the insert race.
create table market_intelligence_duplicate_delivery (
  id bigint generated always as identity primary key,
  event_id bigint not null references market_intelligence_event(id),
  received_at timestamptz not null
);

create index market_intelligence_duplicate_delivery_received_idx
  on market_intelligence_duplicate_delivery (received_at, event_id);

create trigger market_intelligence_duplicate_delivery_no_change
  before update or delete on market_intelligence_duplicate_delivery
  for each row execute function strategy_run_append_only();
create trigger market_intelligence_duplicate_delivery_no_truncate
  before truncate on market_intelligence_duplicate_delivery
  for each statement execute function strategy_run_append_only();

-- Support the daily report's exact evaluation-to-publication join.
create index recommendation_revision_eod_evaluation_idx
  on recommendation_revision (run_id, instrument_id, session_date, published_at desc)
  where state = 'PUBLISHED';
