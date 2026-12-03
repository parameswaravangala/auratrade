-- ADR 0079 slice 2: who holds each paper account, and in-app notifications.

-- The user who holds the account. NULL means the platform (owners only): existing accounts stay
-- with the owner without needing a user row at migration time.
alter table paper_account add column holder_user_id bigint references app_user (id);
create index paper_account_holder_idx on paper_account (holder_user_id);

-- In-app only: there is no email or SMS service (that would cost money; decide separately).
-- Kinds are checked in code (platform.notifications.NotificationKind) so new kinds need no migration.
create table user_notification (
    id          bigserial primary key,
    user_id     bigint      not null references app_user (id),
    kind        text        not null,
    message     text        not null,
    link        text,
    created_at  timestamptz not null,
    read_at     timestamptz,
    constraint user_notification_message_chk check (length(message) between 1 and 1000)
);
create index user_notification_user_idx on user_notification (user_id, created_at desc);
