-- Curated evidence for isolated historical replay. No application endpoint writes this table.
create table replay_roster_evidence (
  session_date date not null,
  policy text not null check (policy = 'NSE_EQ_REGULAR_INTRADAY_V1'),
  observation_id bigint not null check (observation_id > 0),
  source_uri text not null check (source_uri like 'https://%'),
  source_sha256 text not null check (source_sha256 ~ '^[0-9a-f]{64}$'),
  source_available_at timestamptz not null,
  source_availability_evidence text not null check (length(btrim(source_availability_evidence)) > 0),
  captured_at timestamptz not null,
  recorded_at timestamptz not null default clock_timestamp(),
  identities jsonb not null check (jsonb_typeof(identities) = 'object'),
  primary key (session_date,policy),
  check (source_available_at <= captured_at and captured_at <= recorded_at)
);
create trigger replay_roster_evidence_no_change
  before update or delete on replay_roster_evidence
  for each row execute function strategy_run_append_only();
create trigger replay_roster_evidence_no_truncate
  before truncate on replay_roster_evidence
  for each statement execute function strategy_run_append_only();
