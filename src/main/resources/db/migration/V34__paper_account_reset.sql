-- ADR 0085: an owner may reset a paper account's portfolio. The account's orders, positions,
-- trades, equity, corporate-action reviews and signal snapshots are copied here as JSON, then
-- removed from the live tables, in one transaction. Cash goes back to the initial capital and the
-- account starts again. Nothing is lost: a reset row keeps the whole record, and a trigger refuses
-- UPDATE, DELETE and TRUNCATE.
create table paper_account_reset (
    id                   bigserial     primary key,
    -- No foreign key, as for audit_event: an append-only record must outlive any later change to
    -- the account rows.
    account_id           bigint        not null,
    reset_at             timestamptz   not null,
    reset_by             text          not null,
    reason               text          not null,
    previous_started_on  date          not null,
    started_on           date          not null,
    previous_cash        numeric(18,2) not null,
    cash                 numeric(18,2) not null,
    summary              jsonb         not null,
    archive              jsonb         not null,
    constraint paper_account_reset_reason_chk check (length(btrim(reason)) between 1 and 500),
    constraint paper_account_reset_by_chk check (length(reset_by) between 1 and 100)
);
create index paper_account_reset_account_idx on paper_account_reset (account_id, reset_at desc);

create function paper_account_reset_append_only() returns trigger language plpgsql as $$
begin
    raise exception 'paper_account_reset is append-only: % is not allowed', tg_op;
end;
$$;

create trigger paper_account_reset_no_change before update or delete on paper_account_reset
    for each row execute function paper_account_reset_append_only();
create trigger paper_account_reset_no_truncate before truncate on paper_account_reset
    for each statement execute function paper_account_reset_append_only();

comment on table paper_account_reset is
    'Paper account resets (ADR 0085): the archived record of each reset. Append-only.';
