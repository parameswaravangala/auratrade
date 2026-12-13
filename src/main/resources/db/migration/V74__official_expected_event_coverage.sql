-- Provisioned by source qualification from an independent expected-event inventory.
create table official_source_expected_event (
  source_name text not null check (btrim(source_name) <> ''),
  external_id text not null check (btrim(external_id) <> ''),
  available_at timestamptz not null,
  qualified_at timestamptz not null check (qualified_at >= available_at),
  reference_url text not null check (reference_url ~ '^https://'),
  qualification_version text not null check (btrim(qualification_version) <> ''),
  allowed_delay_seconds integer not null check (allowed_delay_seconds between 0 and 86400),
  primary key (source_name, external_id)
);
create index official_source_expected_event_available_idx
  on official_source_expected_event (available_at);
create trigger official_source_expected_event_no_change
  before update or delete on official_source_expected_event
  for each row execute function strategy_run_append_only();
create trigger official_source_expected_event_no_truncate
  before truncate on official_source_expected_event
  for each statement execute function strategy_run_append_only();
