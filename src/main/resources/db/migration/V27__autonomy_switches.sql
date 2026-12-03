-- Autonomy switches (ADR 0076). A paper account trades without per-order approval only while BOTH
-- the global master switch and its own switch are on. Everything starts off. Every change is kept
-- in autonomy_switch_event. Paper only: nothing here reaches a broker.

CREATE TABLE autonomy_master (
  id          BOOLEAN PRIMARY KEY CHECK (id),            -- exactly one row
  enabled     BOOLEAN NOT NULL,
  changed_at  TIMESTAMPTZ NOT NULL,
  changed_by  TEXT NOT NULL CHECK (length(trim(changed_by)) > 0),
  note        TEXT
);

INSERT INTO autonomy_master (id, enabled, changed_at, changed_by, note)
VALUES (true, false, now(), 'migration V27', 'off until the owner turns it on');

CREATE TABLE paper_account_autonomy (
  account_id  BIGINT PRIMARY KEY REFERENCES paper_account (id),
  enabled     BOOLEAN NOT NULL,
  changed_at  TIMESTAMPTZ NOT NULL,
  changed_by  TEXT NOT NULL CHECK (length(trim(changed_by)) > 0),
  note        TEXT
);

CREATE TABLE autonomy_switch_event (
  id          BIGSERIAL PRIMARY KEY,
  -- Null for the master switch, else the account whose switch changed.
  account_id  BIGINT REFERENCES paper_account (id),
  enabled     BOOLEAN NOT NULL,
  changed_at  TIMESTAMPTZ NOT NULL,
  changed_by  TEXT NOT NULL CHECK (length(trim(changed_by)) > 0),
  note        TEXT
);

CREATE INDEX idx_autonomy_switch_event_time ON autonomy_switch_event (changed_at DESC);
