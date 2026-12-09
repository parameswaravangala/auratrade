-- I2: freeze the intraday observation window and evidence without relaxing the
-- recommendation publication guard. Runs remain research-only.
CREATE TABLE intraday_run_window (
  run_id BIGINT PRIMARY KEY REFERENCES strategy_run(id) ON DELETE RESTRICT,
  window_start TIMESTAMPTZ NOT NULL,
  window_end TIMESTAMPTZ NOT NULL,
  membership_date DATE NOT NULL,
  candle_source TEXT NOT NULL CHECK (length(btrim(candle_source)) > 0),
  CHECK (window_end > window_start),
  CHECK (window_end - window_start = interval '1 minute')
);

-- Copy the observed candle values: the source candle table can be repaired later.
-- A missing candle or quality row is not evidence of coverage.
CREATE TABLE intraday_evaluation_evidence (
  run_id BIGINT NOT NULL REFERENCES intraday_run_window(run_id) ON DELETE RESTRICT,
  instrument_id BIGINT NOT NULL,
  candle_time TIMESTAMPTZ,
  observed_at TIMESTAMPTZ,
  open NUMERIC,
  high NUMERIC,
  low NUMERIC,
  close NUMERIC,
  volume BIGINT,
  volume_complete BOOLEAN NOT NULL,
  evidence JSONB NOT NULL CHECK (jsonb_typeof(evidence) = 'object'),
  PRIMARY KEY (run_id, instrument_id),
  FOREIGN KEY (run_id, instrument_id)
    REFERENCES strategy_evaluation(run_id, instrument_id) ON DELETE RESTRICT,
  CHECK (NOT volume_complete OR candle_time IS NOT NULL),
  CHECK (
    (candle_time IS NULL AND observed_at IS NULL AND open IS NULL AND high IS NULL
      AND low IS NULL AND close IS NULL AND volume IS NULL)
    OR
    (candle_time IS NOT NULL AND observed_at IS NOT NULL
      AND open IS NOT NULL AND high IS NOT NULL AND low IS NOT NULL
      AND close IS NOT NULL AND volume IS NOT NULL
      AND low > 0 AND high >= greatest(open, close)
      AND low <= least(open, close) AND volume >= 0
      AND observed_at >= candle_time + interval '1 minute')
  )
);

CREATE FUNCTION intraday_evaluation_evidence_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  w intraday_run_window%ROWTYPE;
  e strategy_evaluation%ROWTYPE;
  s strategy_run%ROWTYPE;
BEGIN
  SELECT * INTO STRICT w FROM intraday_run_window WHERE run_id = NEW.run_id;
  SELECT * INTO STRICT e FROM strategy_evaluation
    WHERE run_id = NEW.run_id AND instrument_id = NEW.instrument_id;
  SELECT * INTO STRICT s FROM strategy_run WHERE id = NEW.run_id;
  IF NEW.candle_time IS NOT NULL AND
      (NEW.candle_time <> w.window_start OR NEW.observed_at > s.completed_at) THEN
    RAISE EXCEPTION 'intraday candle outside evaluation window';
  END IF;
  IF e.evaluation_status = 'PASSED' AND
      (NOT NEW.volume_complete OR NEW.candle_time IS NULL
        OR s.status = 'FAILED_CLOSED') THEN
    RAISE EXCEPTION 'passing intraday evaluation requires complete candle evidence';
  END IF;
  RETURN NEW;
END;
$$;
CREATE TRIGGER intraday_evaluation_evidence_guard_insert
  BEFORE INSERT ON intraday_evaluation_evidence
  FOR EACH ROW EXECUTE FUNCTION intraday_evaluation_evidence_guard();
CREATE TRIGGER intraday_window_no_change BEFORE UPDATE OR DELETE ON intraday_run_window
  FOR EACH ROW EXECUTE FUNCTION strategy_run_append_only();
CREATE TRIGGER intraday_window_no_truncate BEFORE TRUNCATE ON intraday_run_window
  FOR EACH STATEMENT EXECUTE FUNCTION strategy_run_append_only();
CREATE TRIGGER intraday_evidence_no_change BEFORE UPDATE OR DELETE ON intraday_evaluation_evidence
  FOR EACH ROW EXECUTE FUNCTION strategy_run_append_only();
CREATE TRIGGER intraday_evidence_no_truncate BEFORE TRUNCATE ON intraday_evaluation_evidence
  FOR EACH STATEMENT EXECUTE FUNCTION strategy_run_append_only();

COMMENT ON TABLE intraday_run_window IS
  'Immutable one-minute evaluation window; publication remains blocked until the evaluator is wired.';
COMMENT ON TABLE intraday_evaluation_evidence IS
  'Pinned per-instrument candle evidence and coverage, not an order or independent feed verification.';
