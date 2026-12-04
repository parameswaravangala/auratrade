-- ADR 0079 slice 1: people who sign in. Passwords are BCrypt hashes only; no password or hash is
-- ever written by a migration (the first owner comes from the environment at startup).
create table app_user (
    id                   bigserial primary key,
    username             text        not null,
    display_name         text        not null,
    password_hash        text        not null,
    role                 text        not null,
    status               text        not null default 'ACTIVE',
    must_change_password boolean     not null default true,
    failed_attempts      integer     not null default 0,
    locked_until         timestamptz,
    last_sign_in_at      timestamptz,
    password_changed_at  timestamptz,
    created_at           timestamptz not null,
    created_by           text        not null,
    constraint app_user_role_chk check (role in ('OWNER', 'ACCOUNT_USER')),
    constraint app_user_status_chk check (status in ('ACTIVE', 'DISABLED')),
    constraint app_user_username_chk check (username ~ '^[a-z][a-z0-9._-]{2,39}$'),
    constraint app_user_display_name_chk check (length(display_name) between 1 and 80),
    constraint app_user_failed_attempts_chk check (failed_attempts >= 0)
);

-- Usernames are stored in lower case (CHECK above), so a plain unique index is case-insensitive.
create unique index app_user_username_uq on app_user (username);

comment on table app_user is
    'People who sign in (ADR 0079). Never deleted, only disabled, so history keeps its actors.';
