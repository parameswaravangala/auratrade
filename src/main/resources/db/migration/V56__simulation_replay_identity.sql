-- Local run identity is distinct from the external master database identity.
-- No foreign key crosses database boundaries; no historical candles are copied.
CREATE TABLE simulation_replay_identity (
  simulation_instrument_id BIGINT PRIMARY KEY,
  master_instrument_id BIGINT NOT NULL CHECK (master_instrument_id > 0),
  master_symbol TEXT NOT NULL CHECK (length(btrim(master_symbol)) > 0),
  master_isin TEXT NOT NULL CHECK (length(btrim(master_isin)) > 0),
  session_date DATE NOT NULL,
  candle_source TEXT NOT NULL CHECK (length(btrim(candle_source)) > 0),
  recorded_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX simulation_replay_identity_master_idx
  ON simulation_replay_identity (master_instrument_id, session_date);
COMMENT ON TABLE simulation_replay_identity IS
  'Simulation-only replay lineage, keyed by the unique run-local instrument identity.';
