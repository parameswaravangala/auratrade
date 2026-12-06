-- Slice 3: append-only, reproducible EOD strategy runs and per-instrument outcomes.
CREATE TABLE strategy_version (
  strategy_id       TEXT NOT NULL CHECK (strategy_id ~ '^[a-z][a-z0-9]*(-[a-z0-9]+)*$'),
  version           TEXT NOT NULL CHECK (version ~ '^[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,4}$'),
  name              TEXT NOT NULL,
  description       TEXT NOT NULL,
  descriptor        JSONB NOT NULL,
  parameters        JSONB NOT NULL,
  registered_at     TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (strategy_id, version)
);

CREATE TABLE strategy_run (
  id                    BIGSERIAL PRIMARY KEY,
  strategy_id           TEXT NOT NULL,
  strategy_version      TEXT NOT NULL,
  session_date          DATE NOT NULL,
  status                TEXT NOT NULL CHECK (status IN ('COMPLETED', 'PARTIAL', 'FAILED_CLOSED')),
  provider              TEXT NOT NULL,
  universe_scope        TEXT NOT NULL CHECK (universe_scope IN ('ALL_EQ', 'NIFTY500')),
  universe_count        INT NOT NULL CHECK (universe_count >= 0),
  universe_hash         TEXT NOT NULL CHECK (universe_hash ~ '^[0-9a-f]{64}$'),
  data_as_of            DATE,
  regime_read_seq       BIGINT NOT NULL CHECK (regime_read_seq >= 0),
  regime_snapshot_ids   JSONB NOT NULL DEFAULT '[]'::jsonb,
  canonical_inputs      JSONB NOT NULL,
  input_hash            TEXT NOT NULL CHECK (input_hash ~ '^[0-9a-f]{64}$'),
  idempotency_key       TEXT NOT NULL UNIQUE CHECK (idempotency_key ~ '^[0-9a-f]{64}$'),
  evaluation_count      INT NOT NULL CHECK (evaluation_count >= 0),
  covered_count         INT NOT NULL CHECK (covered_count >= 0 AND covered_count <= evaluation_count),
  passed_count          INT NOT NULL CHECK (passed_count >= 0),
  partial_count         INT NOT NULL CHECK (partial_count >= 0),
  failed_count          INT NOT NULL CHECK (failed_count >= 0),
  not_evaluated_count   INT NOT NULL CHECK (not_evaluated_count >= 0),
  skipped_count         INT NOT NULL CHECK (skipped_count >= 0),
  error_count           INT NOT NULL CHECK (error_count >= 0),
  coverage_pct          NUMERIC(5,2) NOT NULL CHECK (coverage_pct >= 0 AND coverage_pct <= 100),
  failure_code          TEXT,
  failure_detail        TEXT,
  supersedes_run_id     BIGINT REFERENCES strategy_run(id) ON DELETE RESTRICT,
  app_version           TEXT NOT NULL,
  started_at            TIMESTAMPTZ NOT NULL,
  completed_at          TIMESTAMPTZ NOT NULL,
  FOREIGN KEY (strategy_id, strategy_version)
    REFERENCES strategy_version(strategy_id, version) ON DELETE RESTRICT,
  CHECK (data_as_of IS NULL OR data_as_of <= session_date),
  CHECK (completed_at >= started_at),
  CHECK ((status = 'FAILED_CLOSED') = (failure_code IS NOT NULL))
);
CREATE INDEX strategy_run_session_idx ON strategy_run (session_date DESC, strategy_id, strategy_version);
CREATE INDEX strategy_run_status_idx ON strategy_run (status, session_date DESC);
CREATE INDEX strategy_run_supersedes_idx ON strategy_run (supersedes_run_id) WHERE supersedes_run_id IS NOT NULL;

CREATE TABLE strategy_evaluation (
  run_id              BIGINT NOT NULL REFERENCES strategy_run(id) ON DELETE RESTRICT,
  instrument_id       BIGINT NOT NULL REFERENCES instrument(id) ON DELETE RESTRICT,
  symbol              TEXT NOT NULL,
  evaluation_status   TEXT NOT NULL CHECK (evaluation_status IN
                        ('PASSED', 'PARTIAL', 'FAILED', 'NOT_EVALUATED', 'SKIPPED', 'ERROR')),
  score               NUMERIC(6,2) NOT NULL CHECK (score >= 0 AND score <= 100),
  explanation         TEXT NOT NULL,
  condition_results   JSONB NOT NULL DEFAULT '[]'::jsonb,
  trade_plan          JSONB,
  error_detail        TEXT,
  PRIMARY KEY (run_id, instrument_id),
  CHECK ((evaluation_status = 'PASSED') = (trade_plan IS NOT NULL)),
  CHECK ((evaluation_status = 'ERROR') = (error_detail IS NOT NULL)),
  CHECK (evaluation_status = 'PASSED' OR score = 0)
);
CREATE INDEX strategy_evaluation_instrument_idx ON strategy_evaluation (instrument_id, run_id DESC);
CREATE INDEX strategy_evaluation_status_idx ON strategy_evaluation (run_id, evaluation_status);

CREATE FUNCTION strategy_run_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION '% is append-only: % is not allowed', TG_TABLE_NAME, TG_OP;
END;
$$;
CREATE TRIGGER strategy_version_no_change BEFORE UPDATE OR DELETE ON strategy_version
  FOR EACH ROW EXECUTE FUNCTION strategy_run_append_only();
CREATE TRIGGER strategy_version_no_truncate BEFORE TRUNCATE ON strategy_version
  FOR EACH STATEMENT EXECUTE FUNCTION strategy_run_append_only();
CREATE TRIGGER strategy_run_no_change BEFORE UPDATE OR DELETE ON strategy_run
  FOR EACH ROW EXECUTE FUNCTION strategy_run_append_only();
CREATE TRIGGER strategy_run_no_truncate BEFORE TRUNCATE ON strategy_run
  FOR EACH STATEMENT EXECUTE FUNCTION strategy_run_append_only();
CREATE TRIGGER strategy_evaluation_no_change BEFORE UPDATE OR DELETE ON strategy_evaluation
  FOR EACH ROW EXECUTE FUNCTION strategy_run_append_only();
CREATE TRIGGER strategy_evaluation_no_truncate BEFORE TRUNCATE ON strategy_evaluation
  FOR EACH STATEMENT EXECUTE FUNCTION strategy_run_append_only();

COMMENT ON TABLE strategy_version IS
  'Immutable stored copy of the exact strategy descriptor and validated parameters used by EOD runs.';
COMMENT ON TABLE strategy_run IS
  'Append-only per-strategy EOD run with deterministic inputs, status, coverage and supersession lineage.';
COMMENT ON TABLE strategy_evaluation IS
  'Exactly one append-only outcome per instrument in the run frozen universe, including skipped and failed outcomes.';
