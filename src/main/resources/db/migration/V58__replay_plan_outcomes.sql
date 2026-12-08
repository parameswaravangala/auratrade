-- Historical research observations, not brokerage orders or verified fills.
CREATE TABLE replay_plan_outcome (
  recommendation_id BIGINT NOT NULL REFERENCES recommendation(id) ON DELETE RESTRICT,
  stage TEXT NOT NULL CHECK (stage IN ('ENTRY','EXIT')),
  outcome TEXT NOT NULL CHECK (outcome IN
    ('ENTRY_CLOSE','STOP','STOP_GAP','TARGET','AMBIGUOUS','SESSION_CLOSE')),
  candle_time TIMESTAMPTZ NOT NULL,
  market_time TIMESTAMPTZ NOT NULL,
  price NUMERIC CHECK (price > 0),
  open NUMERIC NOT NULL,
  high NUMERIC NOT NULL,
  low NUMERIC NOT NULL,
  close NUMERIC NOT NULL,
  volume BIGINT NOT NULL CHECK (volume > 0),
  policy TEXT NOT NULL CHECK (policy='CLOSE_ENTRY_OHLC_V1'),
  PRIMARY KEY (recommendation_id,stage),
  CHECK (market_time=candle_time+interval '1 minute'),
  CHECK ((stage='ENTRY')=(outcome='ENTRY_CLOSE')),
  CHECK ((outcome='AMBIGUOUS')=(price IS NULL))
);
CREATE TRIGGER replay_plan_outcome_no_change BEFORE UPDATE OR DELETE ON replay_plan_outcome
  FOR EACH ROW EXECUTE FUNCTION strategy_run_append_only();
CREATE TRIGGER replay_plan_outcome_no_truncate BEFORE TRUNCATE ON replay_plan_outcome
  FOR EACH STATEMENT EXECUTE FUNCTION strategy_run_append_only();
