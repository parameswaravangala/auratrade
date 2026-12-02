-- Split and bonus adjustment factors (ADR 0068). Stored candles stay raw; readers multiply prices
-- before ex_date by factor (and divide volume by it). Factors are inferred from price gaps that
-- match a standard split or bonus ratio and are confirmed by volume; only ACTIVE rows are applied.
CREATE TABLE price_adjustment (
  instrument_id BIGINT NOT NULL REFERENCES instrument(id),
  candle_source TEXT NOT NULL,
  ex_date DATE NOT NULL,
  factor NUMERIC(12, 8) NOT NULL CHECK (factor > 0 AND factor < 1),
  observed_ratio NUMERIC(12, 6) NOT NULL,
  volume_ratio NUMERIC(12, 4),
  source TEXT NOT NULL CHECK (source IN ('INFERRED')),
  status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'PENDING', 'UNCONFIRMED', 'REJECTED')),
  detail TEXT NOT NULL,
  detected_at TIMESTAMPTZ NOT NULL,
  reviewed_note TEXT,
  PRIMARY KEY (instrument_id, candle_source, ex_date)
);
CREATE INDEX idx_price_adjustment_status ON price_adjustment(status, ex_date DESC);
