create table specialist_validation_control (
    singleton boolean primary key default true check (singleton),
    enabled boolean not null default false,
    changed_at timestamptz,
    changed_by text,
    check ((changed_at is null) = (changed_by is null))
);

insert into specialist_validation_control (singleton) values (true);

alter table market_intelligence_shadow_review
    add column automatic boolean not null default false;
