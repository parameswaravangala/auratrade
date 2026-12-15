-- OM-36: ledger of synthetic research runs handed to the Omega research runner (signed offline
-- file handoff, ChatGPT-approved Option 1). A run ID is readable through the API only if it is here,
-- so the API never reads arbitrary outbox files. Synthetic provenance only.
--
-- State (host-owned, never read from the research side):
--   SUBMITTING  capacity reserved, request file not yet published (recovered by the host)
--   PENDING     request file published; active until its deadline or a verified result
--   TERMINAL    a verified result or a deadline has closed the run
--   FAILED      the request file could not be published; never counted as pending
--   CLOSED      request file removed after the retention period
-- Only SUBMITTING and PENDING runs with expires_at in the future count against max-pending.
CREATE TABLE omega_handoff_run (
  run_id         UUID PRIMARY KEY,
  experiment     TEXT NOT NULL CHECK (experiment = 'power.required_n'),
  request_sha256 TEXT NOT NULL CHECK (request_sha256 ~ '^[0-9a-f]{64}$'),
  submitted_by   TEXT NOT NULL CHECK (length(submitted_by) BETWEEN 1 AND 100),
  state          TEXT NOT NULL CHECK (state IN ('SUBMITTING', 'PENDING', 'TERMINAL', 'FAILED', 'CLOSED')),
  created_at     TIMESTAMPTZ NOT NULL,
  expires_at     TIMESTAMPTZ NOT NULL,
  CHECK (expires_at > created_at)
);

CREATE INDEX omega_handoff_run_state_expiry ON omega_handoff_run (state, expires_at);
