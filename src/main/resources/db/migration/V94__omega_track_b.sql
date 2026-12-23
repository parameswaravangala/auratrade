-- Track B (founder approval of 2026-12-23, ADR 0090): Omega's operational research may publish daily
-- forecasts and propose paper trades without Track A qualification. Track A is unchanged. One database
-- serves one track for good, so nothing of one track can be read or answered as the other.
CREATE TABLE omega_link_track (
  one       INT PRIMARY KEY CHECK (one = 1),
  track     TEXT NOT NULL CHECK (track IN ('A', 'B')),
  pinned_at TIMESTAMPTZ NOT NULL
);
-- A database that already exchanged messages did so as Track A.
INSERT INTO omega_link_track
  SELECT 1, 'A', now() WHERE EXISTS (SELECT 1 FROM omega_link_outbox)
     OR EXISTS (SELECT 1 FROM omega_link_inbox);

-- The owner's switch: which paper account may receive Track B proposals. Off unless the newest row
-- says otherwise. A proposal still needs a person's approval.
CREATE TABLE omega_track_b_activation (
  id         BIGSERIAL PRIMARY KEY,
  account_id BIGINT NOT NULL REFERENCES paper_account (id),
  active     BOOLEAN NOT NULL,
  note       TEXT NOT NULL CHECK (length(btrim(note)) BETWEEN 1 AND 500),
  changed_by TEXT NOT NULL,
  changed_at TIMESTAMPTZ NOT NULL
);

ALTER TABLE omega_recommendation
  DROP CONSTRAINT omega_recommendation_eligibility_check,
  DROP CONSTRAINT omega_recommendation_check,
  ADD CONSTRAINT omega_recommendation_eligibility_check
    CHECK (eligibility IN ('RESEARCH_ONLY', 'PAPER_FIXTURE', 'PAPER_TRACK_B')),
  ADD CONSTRAINT omega_recommendation_check
    CHECK (eligibility <> 'RESEARCH_ONLY' OR (entry_order_id IS NULL AND state IN
      ('RESEARCH_ONLY', 'INVALIDATED', 'EXPIRED')));

-- The daily top-10 forecast exactly as received, and later its outcome. Research only, never an order.
CREATE TABLE omega_top10_forecast (
  session           DATE PRIMARY KEY,
  forecast_id       TEXT NOT NULL UNIQUE CHECK (forecast_id ~ '^[0-9a-f]{64}$'),
  message_id        TEXT NOT NULL REFERENCES omega_link_inbox (message_id),
  status            TEXT NOT NULL CHECK (status IN ('PUBLISHED', 'DEGRADED', 'UNAVAILABLE', 'MISSED')),
  reason            TEXT NOT NULL,
  issued_at         TIMESTAMPTZ NOT NULL,
  cutoff            TIMESTAMPTZ NOT NULL,
  -- Our own clock. Only a forecast received by the cutoff is proven here to be made in time.
  received_at       TIMESTAMPTZ NOT NULL,
  model             TEXT NOT NULL,
  coverage          NUMERIC(20,8) NOT NULL,
  contract_sha256   TEXT NOT NULL,
  data_sha256       TEXT NOT NULL,
  picks             JSONB NOT NULL,
  outcome_message_id TEXT REFERENCES omega_link_inbox (message_id),
  outcome_status    TEXT,
  scored_at         TIMESTAMPTZ,
  hits              INT CHECK (hits BETWEEN 0 AND 10),
  ndcg              NUMERIC(20,8),
  top               JSONB
);
CREATE FUNCTION omega_top10_forecast_frozen() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' OR OLD.outcome_message_id IS NOT NULL
     OR (to_jsonb(NEW) - ARRAY['outcome_message_id','outcome_status','scored_at','hits','ndcg','top'])
        IS DISTINCT FROM
        (to_jsonb(OLD) - ARRAY['outcome_message_id','outcome_status','scored_at','hits','ndcg','top']) THEN
    RAISE EXCEPTION 'a received forecast is never changed';
  END IF;
  RETURN NEW;
END;
$$;
CREATE TRIGGER omega_top10_forecast_no_change BEFORE UPDATE OR DELETE ON omega_top10_forecast
  FOR EACH ROW EXECUTE FUNCTION omega_top10_forecast_frozen();
