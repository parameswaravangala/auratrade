-- ADR 0079 slice 4: account lifecycle. "status" replaces the meaning of "active".
--   ACTIVE   proposes entries and exits
--   PAUSED   no new entries; exits and reviews still managed
--   CLOSING  the paper job proposes exits for every holding; CLOSED once nothing is held or open
--   CLOSED   read-only, kept for history, never deleted
ALTER TABLE paper_account
  ADD COLUMN status TEXT NOT NULL DEFAULT 'ACTIVE'
    CHECK (status IN ('ACTIVE', 'PAUSED', 'CLOSING', 'CLOSED'));

UPDATE paper_account SET status = 'CLOSED' WHERE NOT active;

-- "active" stays readable for existing queries: true until the account is closed.
ALTER TABLE paper_account DROP COLUMN active;
ALTER TABLE paper_account
  ADD COLUMN active BOOLEAN GENERATED ALWAYS AS (status <> 'CLOSED') STORED;

-- Every transition (who, when, from, to, note).
CREATE TABLE paper_account_event (
  id          BIGSERIAL PRIMARY KEY,
  account_id  BIGINT NOT NULL REFERENCES paper_account (id),
  from_status TEXT NOT NULL,
  to_status   TEXT NOT NULL,
  changed_by  TEXT NOT NULL,
  changed_at  TIMESTAMPTZ NOT NULL,
  note        TEXT,
  CHECK (from_status <> to_status)
);

CREATE INDEX idx_paper_account_event_account ON paper_account_event (account_id, changed_at DESC);
