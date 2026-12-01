-- Persist human-governed strategy approval and paper-deployment registration.
CREATE TABLE strategy_lifecycle (
  id UUID PRIMARY KEY,
  strategy_id TEXT NOT NULL,
  strategy_ref TEXT NOT NULL,
  validation_job_id UUID NOT NULL REFERENCES execution_job(id),
  status TEXT NOT NULL CHECK (status IN ('APPROVED','PAPER_TRADING','PAUSED','RETIRED')),
  approved_by TEXT NOT NULL,
  approval_note TEXT NOT NULL,
  approved_at TIMESTAMPTZ NOT NULL,
  deployed_by TEXT,
  deployment_note TEXT,
  deployed_at TIMESTAMPTZ,
  updated_at TIMESTAMPTZ NOT NULL,
  UNIQUE (strategy_id, strategy_ref),
  CHECK ((status = 'APPROVED' AND deployed_at IS NULL) OR status <> 'APPROVED')
);
CREATE INDEX idx_strategy_lifecycle_strategy ON strategy_lifecycle(strategy_id, updated_at DESC);

CREATE TABLE strategy_lifecycle_event (
  id BIGSERIAL PRIMARY KEY,
  lifecycle_id UUID NOT NULL REFERENCES strategy_lifecycle(id) ON DELETE CASCADE,
  from_status TEXT,
  to_status TEXT NOT NULL,
  actor TEXT NOT NULL,
  note TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_strategy_lifecycle_event ON strategy_lifecycle_event(lifecycle_id, id);
