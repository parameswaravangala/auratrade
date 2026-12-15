-- OM-36: ledger of synthetic research runs handed to the Omega research runner (signed offline
-- file handoff, ChatGPT-approved Option 1). A run ID is readable through the API only if it is here,
-- so the API never reads arbitrary outbox files. Synthetic provenance only.
CREATE TABLE omega_handoff_run (
  run_id         UUID PRIMARY KEY,
  experiment     TEXT NOT NULL CHECK (experiment = 'power.required_n'),
  request_sha256 TEXT NOT NULL CHECK (request_sha256 ~ '^[0-9a-f]{64}$'),
  submitted_by   TEXT NOT NULL CHECK (length(submitted_by) BETWEEN 1 AND 100),
  created_at     TIMESTAMPTZ NOT NULL,
  expires_at     TIMESTAMPTZ NOT NULL,
  CHECK (expires_at > created_at)
);
