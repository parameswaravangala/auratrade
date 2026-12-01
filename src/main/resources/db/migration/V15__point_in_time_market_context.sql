-- ADR 0054: append-only point-in-time context observations.
-- source_available_at is the authoritative "known by the market" timestamp.
-- ingested_at is operational metadata and MUST NOT be used as a historical availability proxy.

CREATE TABLE market_context_observation (
  id BIGSERIAL PRIMARY KEY,
  context_type TEXT NOT NULL CHECK (
    context_type IN ('SECTOR', 'INSTITUTIONAL', 'FUNDAMENTAL', 'NEWS_EVENT')
  ),
  subject_type TEXT NOT NULL CHECK (
    subject_type IN ('INSTRUMENT', 'ISSUER', 'SECTOR', 'MARKET', 'INDEX')
  ),
  subject_key TEXT NOT NULL,
  context_key TEXT NOT NULL,
  effective_from TIMESTAMPTZ,
  effective_to TIMESTAMPTZ,
  event_at TIMESTAMPTZ,
  published_at TIMESTAMPTZ,
  source_available_at TIMESTAMPTZ NOT NULL,
  timestamp_quality TEXT NOT NULL CHECK (
    timestamp_quality IN ('VERIFIED', 'PROVIDER_ASSERTED', 'DATE_ONLY', 'UNKNOWN')
  ),
  source_name TEXT NOT NULL,
  source_record_id TEXT NOT NULL,
  revision INTEGER NOT NULL DEFAULT 1 CHECK (revision > 0),
  supersedes_id BIGINT REFERENCES market_context_observation(id),
  is_retraction BOOLEAN NOT NULL DEFAULT FALSE,
  payload_schema_version TEXT NOT NULL,
  payload JSONB NOT NULL,
  provenance JSONB NOT NULL DEFAULT '{}'::jsonb,
  quality_status TEXT NOT NULL DEFAULT 'VALID' CHECK (
    quality_status IN ('VALID', 'STALE', 'PARTIAL', 'QUARANTINED')
  ),
  ingested_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT ck_market_context_effective_window
    CHECK (effective_to IS NULL OR effective_from IS NULL OR effective_to > effective_from),
  CONSTRAINT uq_market_context_source_revision
    UNIQUE (source_name, source_record_id, revision)
);

CREATE INDEX idx_market_context_asof
  ON market_context_observation
    (context_type, subject_type, subject_key, context_key, source_available_at DESC);

CREATE INDEX idx_market_context_source_record
  ON market_context_observation (source_name, source_record_id, revision DESC);

CREATE INDEX idx_market_context_payload
  ON market_context_observation USING GIN (payload);

-- Observations are append-only. Corrections/retractions are new rows linked by supersedes_id.
CREATE FUNCTION prevent_market_context_mutation() RETURNS trigger AS $$
BEGIN
  RAISE EXCEPTION 'market_context_observation is append-only; insert a new revision';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_market_context_append_only
  BEFORE UPDATE OR DELETE ON market_context_observation
  FOR EACH ROW EXECUTE FUNCTION prevent_market_context_mutation();
