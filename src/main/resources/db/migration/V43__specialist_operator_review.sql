CREATE TABLE specialist_operator_review (
  event_id BIGINT NOT NULL REFERENCES market_intelligence_shadow_review(event_id),
  draft_version UUID NOT NULL,
  reviewer TEXT NOT NULL,
  decision TEXT CHECK (decision IN ('APPROVED', 'REJECTED', 'RETURNED')),
  reason TEXT,
  decided_at TIMESTAMPTZ,
  PRIMARY KEY (event_id, draft_version),
  CHECK ((decision IS NULL AND reason IS NULL AND decided_at IS NULL)
      OR (decision IS NOT NULL AND reason IS NOT NULL AND decided_at IS NOT NULL))
);
