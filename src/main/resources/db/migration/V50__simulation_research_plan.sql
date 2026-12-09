-- Simulation research evidence only; never used by production recommendation or execution readers.
CREATE TABLE simulation_research_plan (
  opportunity_id BIGINT PRIMARY KEY REFERENCES intraday_opportunity(id),
  observed_at TIMESTAMPTZ NOT NULL,
  valid_until TIMESTAMPTZ NOT NULL,
  entry NUMERIC(18,4) NOT NULL,
  max_entry NUMERIC(18,4) NOT NULL,
  stop NUMERIC(18,4) NOT NULL,
  target NUMERIC(18,4) NOT NULL,
  invalidation NUMERIC(18,4) NOT NULL,
  rule_score INT NOT NULL CHECK (rule_score BETWEEN 0 AND 100),
  recorded_at TIMESTAMPTZ NOT NULL,
  CHECK (stop > 0 AND entry > stop AND max_entry >= entry AND target > max_entry),
  CHECK (invalidation > 0 AND valid_until > observed_at)
);
