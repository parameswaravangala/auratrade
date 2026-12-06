-- The feed is a current snapshot. Observe it prospectively without backdating membership.
CREATE TABLE nifty500_observation (
  id BIGSERIAL PRIMARY KEY,
  observed_at TIMESTAMPTZ NOT NULL,
  source_url TEXT NOT NULL
);

CREATE INDEX idx_nifty500_observation_time ON nifty500_observation (observed_at DESC, id DESC);

CREATE TABLE nifty500_observation_member (
  observation_id BIGINT NOT NULL REFERENCES nifty500_observation(id),
  isin TEXT NOT NULL,
  trading_symbol TEXT NOT NULL,
  company_name TEXT NOT NULL,
  industry TEXT,
  PRIMARY KEY (observation_id, isin)
);

CREATE TRIGGER trg_nifty500_observation_immutable
  BEFORE UPDATE OR DELETE ON nifty500_observation
  FOR EACH ROW EXECUTE FUNCTION prevent_market_context_mutation();

CREATE TRIGGER trg_nifty500_observation_member_immutable
  BEFORE UPDATE OR DELETE ON nifty500_observation_member
  FOR EACH ROW EXECUTE FUNCTION prevent_market_context_mutation();
