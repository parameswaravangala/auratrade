-- Stable trace IDs identify persisted evidence revisions. Older observations retain unknown timings.
ALTER TABLE market_intelligence_event
  ADD COLUMN trace_id UUID NOT NULL DEFAULT gen_random_uuid(),
  ADD COLUMN ingestion_started_at TIMESTAMPTZ,
  ADD COLUMN ingestion_recorded_at TIMESTAMPTZ,
  ADD CONSTRAINT uq_mi_event_trace_id UNIQUE (trace_id);

CREATE INDEX idx_mi_event_created ON market_intelligence_event(created_at DESC);
