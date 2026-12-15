-- OM-36: ledger of synthetic research runs handed to the Omega research runner (signed offline
-- file handoff, ChatGPT-approved Option 1). A run ID is readable through the API only if it is here,
-- so the API never reads arbitrary outbox files. Synthetic provenance only.
--
-- State (host-owned, never read from the research side):
--   SUBMITTING  capacity reserved, request file not yet published (adopted or failed by the host)
--   PENDING     request file published; open until a decided outcome or its deadline
--   TERMINAL    outcome decided and persisted; never changes again (monotonic)
--   FAILED      the request file could not be published; never counted as open
--   CLOSED      request file removed after the retention period
-- Only SUBMITTING and PENDING runs with expires_at in the future count against max-pending.
-- The outcome columns are written once, with the transition to TERMINAL, and are what status reads.
-- outcome_envelope_sha256 and outcome_signed_at record the verified envelope that decided a run, so
-- the decision can be audited after the file is gone. Both are empty for a timeout.
CREATE TABLE omega_handoff_run (
  run_id           UUID PRIMARY KEY,
  experiment       TEXT NOT NULL CHECK (experiment = 'power.required_n'),
  request_sha256   TEXT NOT NULL CHECK (request_sha256 ~ '^[0-9a-f]{64}$'),
  submitted_by     TEXT NOT NULL CHECK (length(submitted_by) BETWEEN 1 AND 100),
  max_n            INTEGER NOT NULL CHECK (max_n BETWEEN 1 AND 1000000),
  state            TEXT NOT NULL CHECK (state IN ('SUBMITTING', 'PENDING', 'TERMINAL', 'FAILED', 'CLOSED')),
  created_at       TIMESTAMPTZ NOT NULL,
  expires_at       TIMESTAMPTZ NOT NULL,
  outcome_state    TEXT CHECK (outcome_state IN ('SUCCEEDED', 'FAILED', 'REJECTED', 'EXPIRED', 'TIMED_OUT')),
  outcome_reason   TEXT,
  outcome_n        TEXT,
  outcome_engine   TEXT,
  outcome_verified BOOLEAN,
  outcome_envelope_sha256 TEXT CHECK (outcome_envelope_sha256 IS NULL OR outcome_envelope_sha256 ~ '^[0-9a-f]{64}$'),
  outcome_signed_at TIMESTAMPTZ,
  decided_at       TIMESTAMPTZ,
  CHECK (expires_at > created_at),
  CHECK (state <> 'TERMINAL' OR (outcome_state IS NOT NULL AND decided_at IS NOT NULL))
);

CREATE INDEX omega_handoff_run_state_expiry ON omega_handoff_run (state, expires_at);
