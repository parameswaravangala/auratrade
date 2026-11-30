-- Reusable long-running execution jobs and replayable progress events (SSE).
CREATE TABLE execution_job (
  id UUID PRIMARY KEY,
  job_type TEXT NOT NULL,
  display_name TEXT NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('QUEUED','RUNNING','COMPLETED','FAILED','CANCELLED')),
  stages_json TEXT NOT NULL DEFAULT '[]',
  current_stage_id TEXT,
  progress_completed INT NOT NULL DEFAULT 0,
  progress_total INT NOT NULL DEFAULT 0,
  message TEXT,
  result_json TEXT,
  error TEXT,
  created_at TIMESTAMPTZ NOT NULL,
  started_at TIMESTAMPTZ,
  finished_at TIMESTAMPTZ
);
CREATE INDEX idx_execution_job_created ON execution_job(created_at DESC);
CREATE INDEX idx_execution_job_status ON execution_job(status, created_at DESC);

CREATE TABLE execution_job_event (
  id BIGSERIAL PRIMARY KEY,
  job_id UUID NOT NULL REFERENCES execution_job(id) ON DELETE CASCADE,
  event_type TEXT NOT NULL,
  payload TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_execution_job_event_job_id ON execution_job_event(job_id, id);
