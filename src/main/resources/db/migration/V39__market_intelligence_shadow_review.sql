CREATE TABLE market_intelligence_shadow_review (
  event_id BIGINT PRIMARY KEY REFERENCES market_intelligence_assessment(event_id),
  lease_token UUID NOT NULL,
  attempts INTEGER NOT NULL CHECK (attempts BETWEEN 1 AND 2),
  state TEXT NOT NULL CHECK (state IN ('RUNNING', 'RETRYABLE', 'REVIEW_REQUIRED', 'QUARANTINED')),
  started_at TIMESTAMPTZ NOT NULL,
  lease_until TIMESTAMPTZ NOT NULL,
  finished_at TIMESTAMPTZ,
  model TEXT,
  model_run_id TEXT,
  summary TEXT,
  reason TEXT,
  CHECK (summary IS NULL OR (length(summary) BETWEEN 1 AND 600 AND state = 'REVIEW_REQUIRED'))
);

COMMENT ON TABLE market_intelligence_shadow_review IS
  'Private specialist review drafts. Structurally checked output still requires independent validation.';
