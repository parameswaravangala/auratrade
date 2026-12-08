-- Preserve the knowledge time of future adjustment changes. Never backdate existing rows.
CREATE TABLE price_adjustment_observation (
  id BIGSERIAL PRIMARY KEY,
  instrument_id BIGINT NOT NULL,
  candle_source TEXT NOT NULL,
  ex_date DATE NOT NULL,
  factor NUMERIC(12,8),
  status TEXT NOT NULL,
  observed_at TIMESTAMPTZ NOT NULL,
  removed BOOLEAN NOT NULL
);
CREATE INDEX idx_adjustment_observation_lookup
  ON price_adjustment_observation(instrument_id,candle_source,ex_date,observed_at DESC,id DESC);

CREATE FUNCTION observe_price_adjustment() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' OR TG_OP = 'UPDATE' THEN
    INSERT INTO price_adjustment_observation
      (instrument_id,candle_source,ex_date,factor,status,observed_at,removed)
    VALUES (OLD.instrument_id,OLD.candle_source,OLD.ex_date,OLD.factor,
            OLD.status,clock_timestamp(),true);
  END IF;
  IF TG_OP <> 'DELETE' THEN
    INSERT INTO price_adjustment_observation
      (instrument_id,candle_source,ex_date,factor,status,observed_at,removed)
    VALUES (NEW.instrument_id,NEW.candle_source,NEW.ex_date,NEW.factor,
            NEW.status,clock_timestamp(),false);
  END IF;
  RETURN NULL;
END;
$$;
CREATE TRIGGER trg_observe_price_adjustment
  AFTER INSERT OR UPDATE OR DELETE ON price_adjustment
  FOR EACH ROW EXECUTE FUNCTION observe_price_adjustment();
INSERT INTO price_adjustment_observation
  (instrument_id,candle_source,ex_date,factor,status,observed_at,removed)
SELECT instrument_id,candle_source,ex_date,factor,status,clock_timestamp(),false
FROM price_adjustment;
CREATE TRIGGER trg_price_adjustment_observation_immutable
  BEFORE UPDATE OR DELETE ON price_adjustment_observation
  FOR EACH ROW EXECUTE FUNCTION prevent_market_context_mutation();
