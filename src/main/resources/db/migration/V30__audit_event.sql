-- ADR 0079 slice 3: one append-only audit log for sign-in, user changes, order decisions,
-- autonomy switches and account changes. A trigger rejects UPDATE, DELETE and TRUNCATE, so a row
-- can never be edited or removed after the fact.
create table audit_event (
    id           bigserial primary key,
    at           timestamptz not null,
    actor        text        not null,
    action       text        not null,
    target_type  text        not null,
    target_id    text,
    account_id   bigint,
    details      jsonb       not null default '{}'::jsonb,
    constraint audit_event_actor_chk check (length(actor) between 1 and 100),
    constraint audit_event_action_chk check (action ~ '^[A-Z][A-Z_]{1,59}$')
);
create index audit_event_at_idx on audit_event (at desc, id desc);
create index audit_event_account_idx on audit_event (account_id, at desc) where account_id is not null;

create function audit_event_append_only() returns trigger language plpgsql as $$
begin
    raise exception 'audit_event is append-only: % is not allowed', tg_op;
end;
$$;

create trigger audit_event_no_change before update or delete on audit_event
    for each row execute function audit_event_append_only();
create trigger audit_event_no_truncate before truncate on audit_event
    for each statement execute function audit_event_append_only();

comment on table audit_event is 'Append-only audit log (ADR 0079). Never updated or deleted.';
