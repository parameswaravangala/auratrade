alter table strategy_evaluation
    add column validated_events jsonb not null default '[]'::jsonb
      check (jsonb_typeof(validated_events) = 'array');

comment on column strategy_evaluation.validated_events is
    'Exact validated event releases visible at the evaluation cutoff. Context does not alter scores or orders.';

create index strategy_evaluation_validated_events_idx
    on strategy_evaluation using gin (validated_events jsonb_path_ops);

create table eod_intelligence_report (
    id bigserial primary key,
    session_date date not null,
    recorded_at timestamptz not null,
    evidence jsonb not null check (jsonb_typeof(evidence) = 'array'),
    trace_ids jsonb not null check (jsonb_typeof(trace_ids) = 'array'),
    snapshot_hash text not null check (snapshot_hash ~ '^[0-9a-f]{64}$'),
    unique (session_date, snapshot_hash)
);
create index eod_intelligence_report_trace_idx
    on eod_intelligence_report using gin (trace_ids jsonb_path_ops);
create trigger eod_intelligence_report_no_change
    before update or delete on eod_intelligence_report
    for each row execute function strategy_run_append_only();
create trigger eod_intelligence_report_no_truncate
    before truncate on eod_intelligence_report
    for each statement execute function strategy_run_append_only();
