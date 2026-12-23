-- The live AuraTrade-Omega link: signed, durable, two-way messages (observations and paper feedback out,
-- recommendations in). AuraTrade keeps account risk, portfolio and paper execution; a message from Omega
-- is untrusted input and never an order. Off unless auratrade.omega.link.enabled=true.

-- Gap-free sequence numbers per direction, allocated under a row lock inside the writer's transaction.
CREATE TABLE omega_link_stream (
  name     TEXT PRIMARY KEY CHECK (name IN ('OUT', 'IN')),
  next_seq BIGINT NOT NULL CHECK (next_seq > 0)
);
INSERT INTO omega_link_stream VALUES ('OUT', 1), ('IN', 1);

CREATE TABLE omega_link_outbox (
  seq            BIGINT PRIMARY KEY,
  message_id     TEXT NOT NULL UNIQUE CHECK (message_id ~ '^[0-9a-f]{64}$'),
  type           TEXT NOT NULL CHECK (type IN ('CONFIG', 'OBSERVATIONS', 'ALERT', 'FEEDBACK')),
  -- What this message is about, so the same fact is never sent twice.
  source_key     TEXT NOT NULL UNIQUE,
  correlation_id TEXT NOT NULL,
  causation_id   TEXT NOT NULL,
  payload        TEXT NOT NULL,
  created_at     TIMESTAMPTZ NOT NULL,
  attempts       INT NOT NULL DEFAULT 0,
  status         TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'ACCEPTED', 'DEAD')),
  reason         TEXT,
  settled_at     TIMESTAMPTZ
);
CREATE INDEX omega_link_outbox_open ON omega_link_outbox (seq) WHERE status <> 'ACCEPTED';

CREATE TABLE omega_link_inbox (
  seq            BIGINT PRIMARY KEY,
  message_id     TEXT NOT NULL UNIQUE CHECK (message_id ~ '^[0-9a-f]{64}$'),
  type           TEXT NOT NULL,
  correlation_id TEXT NOT NULL,
  causation_id   TEXT NOT NULL,
  payload        TEXT NOT NULL,
  created_at     TIMESTAMPTZ NOT NULL,
  received_at    TIMESTAMPTZ NOT NULL,
  -- The authenticated request that carried it.
  request_nonce  TEXT NOT NULL,
  status         TEXT NOT NULL DEFAULT 'WAITING' CHECK (status IN ('WAITING', 'APPLIED', 'DEAD')),
  attempts       INT NOT NULL DEFAULT 0,
  reason         TEXT,
  applied_at     TIMESTAMPTZ
);
CREATE INDEX omega_link_inbox_open ON omega_link_inbox (seq) WHERE status <> 'APPLIED';
CREATE INDEX omega_link_inbox_correlation ON omega_link_inbox (correlation_id, seq);
CREATE INDEX omega_link_outbox_correlation ON omega_link_outbox (correlation_id, seq);

-- One-time request nonces, kept for longer than the accepted clock skew.
CREATE TABLE omega_link_nonce (
  nonce   TEXT PRIMARY KEY CHECK (nonce ~ '^[0-9a-f]{64}$'),
  seen_at TIMESTAMPTZ NOT NULL
);

-- The latest value sent per observation, so a restated bar goes out as a numbered correction.
CREATE TABLE omega_link_observed (
  observation_key TEXT PRIMARY KEY,
  revision        INT NOT NULL CHECK (revision >= 0),
  value_sha256    TEXT NOT NULL
);

CREATE TABLE omega_recommendation (
  recommendation_id TEXT PRIMARY KEY CHECK (recommendation_id ~ '^[0-9a-f]{64}$'),
  message_id        TEXT NOT NULL REFERENCES omega_link_inbox (message_id),
  symbol            TEXT NOT NULL,
  instrument_id     BIGINT REFERENCES instrument (id),
  weight            NUMERIC(12,8) NOT NULL CHECK (weight > 0 AND weight <= 1),
  created_at        TIMESTAMPTZ NOT NULL,
  valid_until       TIMESTAMPTZ NOT NULL,
  -- RESEARCH_ONLY: nothing was executed. PAPER_FIXTURE: labelled acceptance account only. There is no
  -- qualified value because no recommendation can be qualified yet.
  eligibility       TEXT NOT NULL CHECK (eligibility IN ('RESEARCH_ONLY', 'PAPER_FIXTURE')),
  state             TEXT NOT NULL CHECK (state IN
      ('RESEARCH_ONLY', 'BLOCKED', 'PROPOSED', 'OPEN', 'EXITING', 'CLOSED', 'INVALIDATED', 'EXPIRED', 'DECLINED')),
  reason            TEXT NOT NULL,
  account_id        BIGINT REFERENCES paper_account (id),
  entry_order_id    BIGINT UNIQUE,
  exit_order_id     BIGINT,
  exit_id           TEXT,           -- Omega's exit or invalidation recommendation id
  exit_message_id   TEXT,
  invalidated_at    TIMESTAMPTZ,
  forecast          TEXT,
  forecast_revision INT NOT NULL DEFAULT 0,
  updated_at        TIMESTAMPTZ NOT NULL,
  CHECK (eligibility = 'PAPER_FIXTURE' OR (entry_order_id IS NULL AND state IN
      ('RESEARCH_ONLY', 'INVALIDATED', 'EXPIRED')))
);
CREATE INDEX omega_recommendation_live ON omega_recommendation (state)
  WHERE state IN ('PROPOSED', 'OPEN', 'EXITING');

CREATE TABLE omega_link_reconciliation (
  id         BIGSERIAL PRIMARY KEY,
  checked_at TIMESTAMPTZ NOT NULL,
  status     TEXT NOT NULL CHECK (status IN ('MATCHED', 'IN_FLIGHT', 'MISMATCH')),
  issues     TEXT NOT NULL,
  peer       TEXT NOT NULL
);

COMMENT ON TABLE omega_recommendation IS
  'What Omega recommended and what the account did about it. Not an order and not evidence of an edge.';
