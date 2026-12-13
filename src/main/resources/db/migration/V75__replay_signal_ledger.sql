-- Pin the initial eligible publication for an isolated research replay signal.
create table replay_signal (
  recommendation_id bigint primary key,
  publication_revision integer not null,
  outcome_policy text not null check (outcome_policy = 'CLOSE_ENTRY_OHLC_V1'),
  foreign key (recommendation_id, publication_revision)
    references recommendation_revision (recommendation_id, revision) on delete restrict
);

create trigger replay_signal_no_change
  before update or delete on replay_signal
  for each row execute function strategy_run_append_only();
create trigger replay_signal_no_truncate
  before truncate on replay_signal
  for each statement execute function strategy_run_append_only();

create index replay_signal_candidates_session_idx
  on recommendation (signal_session, id) where style = 'INTRADAY';

-- Record why an eligible frame could not support a simulated execution.
create table replay_signal_coverage (
  recommendation_id bigint not null references replay_signal(recommendation_id) on delete restrict,
  candle_time timestamptz not null,
  reason text not null check (reason in ('MISSING_OR_INCOMPLETE_BAR','NO_TRADED_VOLUME')),
  primary key (recommendation_id, candle_time)
);
create trigger replay_signal_coverage_no_change
  before update or delete on replay_signal_coverage
  for each row execute function strategy_run_append_only();
create trigger replay_signal_coverage_no_truncate
  before truncate on replay_signal_coverage
  for each statement execute function strategy_run_append_only();
