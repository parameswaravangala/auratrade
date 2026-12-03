-- Stored discovery ranking, one snapshot per session and candle source (ADR 0071). Filled by the
-- discovery-ranking job after the EOD candles; read by /dev/discovery and the rank lookup.
CREATE TABLE discovery_run (
  as_of DATE NOT NULL,
  candle_source TEXT NOT NULL,
  evaluated INT NOT NULL CHECK (evaluated >= 0),
  scored INT NOT NULL CHECK (scored >= 0),
  -- Skip reasons and counts, for example {"STALE": 12, "SHORT_HISTORY": 40}.
  skipped JSONB NOT NULL,
  computed_at TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (as_of, candle_source)
);

-- Every scored share, not only qualified ones, so any minimum score can be applied when reading.
CREATE TABLE discovery_ranking (
  as_of DATE NOT NULL,
  candle_source TEXT NOT NULL,
  instrument_id BIGINT NOT NULL REFERENCES instrument(id),
  symbol TEXT NOT NULL,
  name TEXT,
  -- 1 = best score among all scored shares that session (ties broken by symbol).
  score_rank INT NOT NULL CHECK (score_rank >= 1),
  score NUMERIC(7, 2) NOT NULL CHECK (score >= 0 AND score <= 100),
  -- Pattern tags as a JSON array of strings, for example ["volume-expansion"].
  patterns JSONB NOT NULL CHECK (jsonb_typeof(patterns) = 'array'),
  -- [{"id":..,"score":..,"weight":..,"evidence":..}], as the scorer produced them.
  factors JSONB NOT NULL,
  unavailable_factors JSONB NOT NULL,
  -- Metrics unconstrained so stored values equal the computed BigDecimals exactly.
  return_20d NUMERIC,
  return_60d NUMERIC,
  relative_strength_60d NUMERIC,
  volume_ratio_20d NUMERIC,
  rsi_14 NUMERIC,
  distance_from_52w_high NUMERIC,
  PRIMARY KEY (as_of, candle_source, instrument_id),
  UNIQUE (as_of, candle_source, score_rank),
  FOREIGN KEY (as_of, candle_source) REFERENCES discovery_run(as_of, candle_source)
    ON DELETE CASCADE
);
CREATE INDEX idx_discovery_ranking_symbol ON discovery_ranking(symbol, as_of DESC);
