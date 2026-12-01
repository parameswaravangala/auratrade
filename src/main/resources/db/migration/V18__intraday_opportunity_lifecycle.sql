CREATE TABLE intraday_opportunity (
  id BIGSERIAL PRIMARY KEY,
  instrument_id BIGINT NOT NULL REFERENCES instrument(id),
  signal_type TEXT NOT NULL CHECK (signal_type IN ('OPENING_RANGE_BREAKOUT','VWAP_RECLAIM','FAILED_BREAKOUT')),
  candle_time TIMESTAMPTZ NOT NULL,
  session_date DATE NOT NULL,
  close_price NUMERIC(18,4) NOT NULL CHECK (close_price > 0),
  observed_vwap NUMERIC(18,4) NOT NULL CHECK (observed_vwap >= 0),
  reference_price NUMERIC(18,4) NOT NULL CHECK (reference_price >= 0),
  relative_volume NUMERIC(18,6) NOT NULL CHECK (relative_volume >= 0),
  score INT NOT NULL CHECK (score BETWEEN 0 AND 100),
  rationale TEXT NOT NULL,
  state TEXT NOT NULL DEFAULT 'DISCOVERED'
    CHECK (state IN ('DISCOVERED','QUALIFIED','CONFIRMED','INVALIDATED','EXPIRED')),
  version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
  created_at TIMESTAMPTZ NOT NULL,
  updated_at TIMESTAMPTZ NOT NULL,
  CONSTRAINT uq_intraday_opportunity_signal UNIQUE (instrument_id, signal_type, candle_time)
);
CREATE INDEX idx_intraday_opportunity_state_time ON intraday_opportunity (state, candle_time DESC);
CREATE INDEX idx_intraday_opportunity_instrument_session ON intraday_opportunity (instrument_id, session_date DESC);

CREATE TABLE intraday_opportunity_transition (
  id BIGSERIAL PRIMARY KEY,
  opportunity_id BIGINT NOT NULL REFERENCES intraday_opportunity(id),
  from_state TEXT NOT NULL,
  to_state TEXT NOT NULL,
  actor TEXT NOT NULL,
  note TEXT,
  transitioned_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_intraday_opportunity_transition_opportunity
  ON intraday_opportunity_transition (opportunity_id, transitioned_at DESC);
