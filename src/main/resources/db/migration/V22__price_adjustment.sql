-- Deep price gaps and split/bonus adjustment factors (ADR 0068). Stored candles are the provider's
-- history; when the provider's history no longer shows a gap we stored, the share is re-synced
-- from the provider. Gaps the provider still shows get a row here. Readers multiply prices before
-- ex_date by factor (and divide volume by it) for ACTIVE rows only.
CREATE TABLE price_adjustment (
  instrument_id BIGINT NOT NULL REFERENCES instrument(id),
  candle_source TEXT NOT NULL,
  ex_date DATE NOT NULL,
  factor NUMERIC(12, 8),
  observed_ratio NUMERIC(12, 6) NOT NULL,
  volume_ratio NUMERIC(12, 4),
  source TEXT NOT NULL CHECK (source IN ('INFERRED')),
  status TEXT NOT NULL
    CHECK (status IN ('ACTIVE', 'PENDING', 'UNCONFIRMED', 'UNMATCHED', 'REJECTED')),
  detail TEXT NOT NULL,
  detected_at TIMESTAMPTZ NOT NULL,
  provider_checked_on DATE,
  reviewed_note TEXT,
  PRIMARY KEY (instrument_id, candle_source, ex_date),
  CHECK (factor IS NULL OR (factor > 0 AND factor < 1)),
  CHECK (status NOT IN ('ACTIVE', 'PENDING', 'UNCONFIRMED') OR factor IS NOT NULL)
);
CREATE INDEX idx_price_adjustment_status ON price_adjustment(status, ex_date DESC);
