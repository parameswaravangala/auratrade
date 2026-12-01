-- Phase 1 Market Intelligence Agent: immutable source-document and classified-event ledger.
CREATE TABLE market_intelligence_source_document (
  id BIGSERIAL PRIMARY KEY,
  source_name TEXT NOT NULL,
  external_id TEXT NOT NULL,
  canonical_url TEXT NOT NULL,
  title TEXT NOT NULL,
  published_at TIMESTAMPTZ,
  source_seen_at TIMESTAMPTZ NOT NULL,
  source_available_at TIMESTAMPTZ,
  licence_name TEXT NOT NULL,
  licence_url TEXT,
  content_hash CHAR(64) NOT NULL,
  raw_payload JSONB NOT NULL,
  normalized_text TEXT,
  ingestion_status TEXT NOT NULL DEFAULT 'RECEIVED'
    CHECK (ingestion_status IN ('RECEIVED','NORMALIZED','QUARANTINED')),
  quarantine_reason TEXT,
  ingested_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uq_mi_source_document_revision
    UNIQUE (source_name, external_id, content_hash),
  CHECK (canonical_url ~ '^https?://'),
  CHECK (licence_url IS NULL OR licence_url ~ '^https?://')
);

CREATE INDEX idx_mi_source_document_seen
  ON market_intelligence_source_document(source_seen_at DESC);
CREATE INDEX idx_mi_source_document_status
  ON market_intelligence_source_document(ingestion_status, ingested_at DESC);

CREATE TABLE market_intelligence_event (
  id BIGSERIAL PRIMARY KEY,
  source_document_id BIGINT NOT NULL
    REFERENCES market_intelligence_source_document(id),
  event_type TEXT NOT NULL,
  materiality TEXT NOT NULL CHECK (materiality IN ('LOW','MEDIUM','HIGH','UNKNOWN')),
  subject_name TEXT NOT NULL,
  resolution_status TEXT NOT NULL
    CHECK (resolution_status IN ('RESOLVED','AMBIGUOUS','UNRESOLVED','REVIEW_REQUIRED')),
  instrument_id BIGINT REFERENCES instrument(id),
  resolution_evidence JSONB NOT NULL DEFAULT '{}'::jsonb,
  facts JSONB NOT NULL DEFAULT '{}'::jsonb,
  interpretation JSONB,
  interpretation_status TEXT NOT NULL DEFAULT 'NOT_REQUESTED'
    CHECK (interpretation_status IN ('NOT_REQUESTED','PENDING','PUBLISHED','QUARANTINED')),
  event_at TIMESTAMPTZ,
  published_at TIMESTAMPTZ,
  source_available_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uq_mi_event_source_subject UNIQUE(source_document_id, subject_name),
  CHECK (
    (resolution_status = 'RESOLVED' AND instrument_id IS NOT NULL)
    OR (resolution_status <> 'RESOLVED' AND instrument_id IS NULL)
  )
);

CREATE INDEX idx_mi_event_instrument_time
  ON market_intelligence_event(instrument_id, source_available_at DESC);
CREATE INDEX idx_mi_event_status_time
  ON market_intelligence_event(resolution_status, created_at DESC);

COMMENT ON TABLE market_intelligence_source_document IS
  'Immutable source evidence; content hash allows distinct source revisions without overwriting.';
COMMENT ON TABLE market_intelligence_event IS
  'Deterministically classified events. Facts and model interpretation are separate; unresolved issuers remain unlinked.';
