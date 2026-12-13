-- Independently reproducible swing snapshots. Paper and broker orders never reference these rows.
create table swing_shadow_replay (
  id bigint generated always as identity primary key,
  recommendation_id bigint not null,
  publication_revision integer not null,
  evaluated_through timestamptz not null,
  execution_policy text not null check (execution_policy = 'DAILY_PLAN_OHLC_V1'),
  inputs jsonb not null check (jsonb_typeof(inputs) = 'object'),
  result jsonb not null check (jsonb_typeof(result) = 'object'),
  unique (recommendation_id, publication_revision, evaluated_through, execution_policy),
  foreign key (recommendation_id, publication_revision)
    references recommendation_revision (recommendation_id, revision) on delete restrict
);
create trigger swing_shadow_replay_no_change
  before update or delete on swing_shadow_replay
  for each row execute function strategy_run_append_only();
create trigger swing_shadow_replay_no_truncate
  before truncate on swing_shadow_replay
  for each statement execute function strategy_run_append_only();
