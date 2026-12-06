-- Append-only screening decisions for evidence that entered the assessment workflow.
CREATE TABLE market_intelligence_assessment (
  event_id BIGINT PRIMARY KEY REFERENCES market_intelligence_event(id),
  screened_at TIMESTAMPTZ NOT NULL,
  specialist TEXT NOT NULL CHECK (specialist IN ('CORPORATE', 'REGULATORY', 'MACRO', 'GENERAL')),
  stage TEXT NOT NULL CHECK (stage IN ('PRELIMINARY', 'QUARANTINED')),
  reason TEXT NOT NULL
);

COMMENT ON TABLE market_intelligence_assessment IS
  'Persisted intake decisions. Screening has no authority to publish interpretations or place orders.';
