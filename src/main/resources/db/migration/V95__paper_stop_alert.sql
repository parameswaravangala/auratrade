-- One alert per account, share and session when a held paper share trades at or below its stop.
-- No foreign keys: an alert already sent stays on record after an account reset.
create table paper_stop_alert (
    account_id    bigint         not null,
    instrument_id bigint         not null,
    session       date           not null,
    price         numeric(18, 4) not null,
    stop_price    numeric(18, 4) not null,
    alerted_at    timestamptz    not null,
    primary key (account_id, instrument_id, session)
);
