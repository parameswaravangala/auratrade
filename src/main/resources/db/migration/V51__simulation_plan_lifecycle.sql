-- Simulation-only research plan events. No production recommendation or broker consumers.
ALTER TABLE simulation_research_plan
  ADD COLUMN state TEXT NOT NULL DEFAULT 'PUBLISHED'
    CHECK (state IN ('PUBLISHED', 'INVALIDATED', 'EXPIRED', 'STOPPED')),
  ADD COLUMN state_market_at TIMESTAMPTZ;

CREATE TABLE simulation_plan_alert (
  id BIGSERIAL PRIMARY KEY,
  opportunity_id BIGINT NOT NULL REFERENCES simulation_research_plan(opportunity_id),
  event_type TEXT NOT NULL CHECK (event_type IN ('PUBLISHED', 'INVALIDATED', 'EXPIRED', 'STOPPED')),
  market_at TIMESTAMPTZ NOT NULL,
  recorded_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
  UNIQUE (opportunity_id, event_type)
);

CREATE FUNCTION record_simulation_plan_alert() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN
    IF OLD.state = NEW.state THEN
      RETURN NEW;
    END IF;
    IF OLD.state <> 'PUBLISHED' OR NEW.state = 'PUBLISHED' OR NEW.state_market_at IS NULL THEN
      RAISE EXCEPTION 'invalid simulation plan transition';
    END IF;
  END IF;
  INSERT INTO simulation_plan_alert (opportunity_id, event_type, market_at)
    VALUES (NEW.opportunity_id, NEW.state, coalesce(NEW.state_market_at, NEW.observed_at));
  RETURN NEW;
END;
$$;

CREATE TRIGGER simulation_plan_alert_trigger
  AFTER INSERT OR UPDATE OF state ON simulation_research_plan
  FOR EACH ROW EXECUTE FUNCTION record_simulation_plan_alert();
