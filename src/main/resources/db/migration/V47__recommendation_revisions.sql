-- AT-18 / ADR 0086: research-only recommendation identity and immutable revisions.
-- Intraday lineage remains unavailable until I2 supplies window/candle evidence.
-- Do not write intraday recommendations against EOD evaluations.
CREATE TABLE recommendation (
  id BIGSERIAL PRIMARY KEY,
  strategy_id TEXT NOT NULL,
  strategy_version TEXT NOT NULL,
  instrument_id BIGINT NOT NULL REFERENCES instrument(id) ON DELETE RESTRICT,
  style TEXT NOT NULL CHECK (style IN ('SWING', 'INTRADAY')),
  signal_session DATE NOT NULL,
  signal_type TEXT,
  setup_key TEXT NOT NULL CHECK (length(setup_key) BETWEEN 1 AND 200),
  first_published_at TIMESTAMPTZ NOT NULL,
  FOREIGN KEY (strategy_id, strategy_version)
    REFERENCES strategy_version(strategy_id, version) ON DELETE RESTRICT,
  UNIQUE (strategy_id, strategy_version, instrument_id, setup_key),
  CHECK ((style = 'SWING' AND signal_type IS NULL AND setup_key = signal_session::text)
      OR (style = 'INTRADAY' AND signal_type IS NOT NULL
          AND length(signal_type) > 0 AND setup_key = signal_type || ':' || signal_session::text))
);

CREATE TABLE recommendation_revision (
  recommendation_id BIGINT NOT NULL REFERENCES recommendation(id) ON DELETE RESTRICT,
  revision INT NOT NULL CHECK (revision > 0),
  run_id BIGINT NOT NULL,
  instrument_id BIGINT NOT NULL,
  state TEXT NOT NULL CHECK (state IN
    ('PUBLISHED', 'CANDIDATE', 'CONFIRMED', 'TRIGGERED', 'EXPIRED', 'WITHDRAWN', 'INVALIDATED', 'STALE')),
  session_date DATE NOT NULL,
  candle_time TIMESTAMPTZ,
  observed_at TIMESTAMPTZ NOT NULL,
  published_at TIMESTAMPTZ NOT NULL,
  valid_until TIMESTAMPTZ NOT NULL,
  change_reason TEXT NOT NULL CHECK (change_reason IN
    ('NEW', 'MATERIAL_CHANGE', 'CONFIRMED', 'TRIGGERED', 'INVALIDATED', 'EXPIRED', 'WITHDRAWN', 'STALE')),
  lifecycle_evidence JSONB NOT NULL DEFAULT '{}'::jsonb
    CHECK (jsonb_typeof(lifecycle_evidence) = 'object'),
  event_key TEXT NOT NULL CHECK (event_key ~ '^[0-9a-f]{64}$'),
  schema_version INT NOT NULL DEFAULT 1 CHECK (schema_version = 1),
  research_only BOOLEAN NOT NULL DEFAULT TRUE CHECK (research_only),
  calibration TEXT NOT NULL DEFAULT 'UNCALIBRATED' CHECK (calibration = 'UNCALIBRATED'),
  rank_in_run INT CHECK (rank_in_run > 0),
  warnings JSONB NOT NULL DEFAULT '[]'::jsonb CHECK (jsonb_typeof(warnings) = 'array'),
  PRIMARY KEY (recommendation_id, revision),
  UNIQUE (recommendation_id, event_key),
  FOREIGN KEY (run_id, instrument_id)
    REFERENCES strategy_evaluation(run_id, instrument_id) ON DELETE RESTRICT,
  CHECK (published_at >= observed_at),
  CHECK (candle_time IS NULL OR candle_time <= observed_at),
  CHECK (state NOT IN ('PUBLISHED', 'CANDIDATE', 'CONFIRMED') OR observed_at < valid_until)
);

-- A pinned observation is evidence, not an execution or an independently verified feed.
-- The future feed adapter must establish its provenance and coverage before insertion.
CREATE TABLE recommendation_market_evidence (
  id BIGSERIAL PRIMARY KEY,
  recommendation_id BIGINT NOT NULL,
  evaluated_revision INT NOT NULL,
  provider TEXT NOT NULL CHECK (length(btrim(provider)) > 0),
  source_event_key TEXT NOT NULL CHECK (length(btrim(source_event_key)) > 0),
  observation_kind TEXT NOT NULL CHECK (observation_kind IN
    ('TRADE', 'SESSION_OPEN', 'DAILY_CLOSE', 'FEED_GAP')),
  observed_at TIMESTAMPTZ NOT NULL,
  received_at TIMESTAMPTZ NOT NULL,
  assessed_at TIMESTAMPTZ NOT NULL,
  price NUMERIC CHECK (price > 0),
  source_verified BOOLEAN NOT NULL,
  coverage_complete BOOLEAN NOT NULL,
  decision TEXT NOT NULL CHECK (decision IN
    ('TRIGGERED', 'INVALIDATED', 'STALE', 'NO_CHANGE', 'ABOVE_ENTRY_CAP', 'UNASSESSABLE')),
  reason TEXT NOT NULL CHECK (length(btrim(reason)) > 0),
  FOREIGN KEY (recommendation_id, evaluated_revision)
    REFERENCES recommendation_revision(recommendation_id, revision) ON DELETE RESTRICT,
  UNIQUE (recommendation_id, evaluated_revision, provider, source_event_key),
  UNIQUE (recommendation_id, id),
  CHECK (observed_at <= received_at AND received_at <= assessed_at),
  CHECK ((observation_kind = 'FEED_GAP') = (price IS NULL)),
  CHECK (decision NOT IN ('TRIGGERED', 'INVALIDATED')
    OR (source_verified AND coverage_complete AND price IS NOT NULL)),
  CHECK (decision <> 'TRIGGERED' OR observation_kind IN ('TRADE', 'SESSION_OPEN')),
  CHECK (decision <> 'INVALIDATED' OR observation_kind = 'DAILY_CLOSE')
);
ALTER TABLE recommendation_revision ADD COLUMN market_evidence_id BIGINT;
ALTER TABLE recommendation_revision ADD CONSTRAINT recommendation_revision_market_evidence_fk
  FOREIGN KEY (recommendation_id, market_evidence_id)
  REFERENCES recommendation_market_evidence(recommendation_id, id) ON DELETE RESTRICT;
CREATE UNIQUE INDEX recommendation_revision_market_evidence_once
  ON recommendation_revision(market_evidence_id) WHERE market_evidence_id IS NOT NULL;

CREATE TRIGGER recommendation_market_evidence_no_change BEFORE UPDATE OR DELETE
  ON recommendation_market_evidence FOR EACH ROW EXECUTE FUNCTION strategy_run_append_only();
CREATE TRIGGER recommendation_market_evidence_no_truncate BEFORE TRUNCATE
  ON recommendation_market_evidence FOR EACH STATEMENT EXECUTE FUNCTION strategy_run_append_only();

-- Serialise revision writers on the stable identity. The header never changes;
-- current state is derived from the latest immutable revision.
CREATE FUNCTION recommendation_revision_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  rec recommendation%ROWTYPE;
  prev recommendation_revision%ROWTYPE;
  source_run strategy_run%ROWTYPE;
  evaluation strategy_evaluation%ROWTYPE;
  evidence recommendation_market_evidence%ROWTYPE;
BEGIN
  SELECT * INTO STRICT rec FROM recommendation WHERE id = NEW.recommendation_id FOR UPDATE;
  SELECT * INTO STRICT source_run FROM strategy_run WHERE id = NEW.run_id;
  SELECT * INTO STRICT evaluation FROM strategy_evaluation
    WHERE run_id = NEW.run_id AND instrument_id = NEW.instrument_id;
  IF rec.style <> 'SWING' OR NEW.candle_time IS NOT NULL THEN
    RAISE EXCEPTION 'intraday publication requires I2 lineage';
  END IF;
  IF rec.instrument_id <> NEW.instrument_id OR rec.strategy_id <> source_run.strategy_id
     OR rec.strategy_version <> source_run.strategy_version
     OR NEW.session_date <> source_run.session_date
     OR NEW.session_date < rec.signal_session
     OR NEW.published_at < rec.first_published_at
     OR NEW.published_at < source_run.completed_at THEN
    RAISE EXCEPTION 'recommendation lineage mismatch';
  END IF;
  IF NEW.state = 'PUBLISHED' AND (source_run.status = 'FAILED_CLOSED'
     OR evaluation.evaluation_status <> 'PASSED') THEN
    RAISE EXCEPTION 'publication requires passing evaluation';
  END IF;
  IF NEW.state = 'PUBLISHED' AND source_run.status = 'PARTIAL'
     AND NOT NEW.warnings @> '["PARTIAL_RUN"]'::jsonb THEN
    RAISE EXCEPTION 'partial publication requires warning';
  END IF;
  SELECT * INTO prev FROM recommendation_revision
    WHERE recommendation_id = rec.id ORDER BY revision DESC LIMIT 1;
  IF NOT FOUND THEN
    IF NEW.revision <> 1 OR NEW.state <> 'PUBLISHED' OR NEW.change_reason <> 'NEW'
       OR NEW.session_date <> rec.signal_session OR NEW.published_at <> rec.first_published_at THEN
      RAISE EXCEPTION 'invalid first recommendation revision';
    END IF;
  ELSE
    IF NEW.revision <> prev.revision + 1 OR prev.state <> 'PUBLISHED'
       OR NEW.observed_at < prev.observed_at OR NEW.published_at < prev.published_at
       OR NEW.session_date < prev.session_date
       OR NEW.state NOT IN ('PUBLISHED', 'TRIGGERED', 'EXPIRED', 'WITHDRAWN', 'INVALIDATED', 'STALE')
       OR NEW.change_reason <> (CASE WHEN NEW.state = 'PUBLISHED' THEN 'MATERIAL_CHANGE' ELSE NEW.state END) THEN
      RAISE EXCEPTION 'invalid recommendation revision sequence or transition';
    END IF;
  END IF;
  IF NEW.state = 'EXPIRED' AND (NEW.observed_at < NEW.valid_until
      OR NEW.valid_until <> prev.valid_until OR NEW.run_id <> prev.run_id) THEN
    RAISE EXCEPTION 'expiry must preserve prior evidence and respect deadline';
  END IF;
  IF NEW.state = 'WITHDRAWN' AND (source_run.status <> 'COMPLETED'
      OR evaluation.evaluation_status <> 'FAILED' OR NEW.run_id <= prev.run_id) THEN
    RAISE EXCEPTION 'withdrawal requires newer completed rejecting evaluation';
  END IF;
  IF NEW.state IN ('TRIGGERED', 'INVALIDATED', 'STALE') THEN
    SELECT * INTO STRICT evidence FROM recommendation_market_evidence
      WHERE recommendation_id = rec.id AND id = NEW.market_evidence_id;
    IF evidence.evaluated_revision <> prev.revision OR evidence.decision <> NEW.state
       OR evidence.assessed_at > NEW.published_at OR evidence.observed_at > NEW.observed_at
       OR evidence.observed_at < prev.published_at
       OR NEW.run_id <> prev.run_id OR NEW.valid_until <> prev.valid_until
       OR (NEW.state IN ('TRIGGERED', 'INVALIDATED')
           AND evidence.observed_at >= prev.valid_until) THEN
      RAISE EXCEPTION 'market lifecycle evidence mismatch';
    END IF;
  ELSIF NEW.market_evidence_id IS NOT NULL THEN
    RAISE EXCEPTION 'unexpected market lifecycle evidence';
  END IF;
  RETURN NEW;
END;
$$;
CREATE TRIGGER recommendation_revision_guard_insert BEFORE INSERT ON recommendation_revision
  FOR EACH ROW EXECUTE FUNCTION recommendation_revision_guard();
CREATE TRIGGER recommendation_no_change BEFORE UPDATE OR DELETE ON recommendation
  FOR EACH ROW EXECUTE FUNCTION strategy_run_append_only();
CREATE TRIGGER recommendation_no_truncate BEFORE TRUNCATE ON recommendation
  FOR EACH STATEMENT EXECUTE FUNCTION strategy_run_append_only();
CREATE TRIGGER recommendation_revision_no_change BEFORE UPDATE OR DELETE ON recommendation_revision
  FOR EACH ROW EXECUTE FUNCTION strategy_run_append_only();
CREATE TRIGGER recommendation_revision_no_truncate BEFORE TRUNCATE ON recommendation_revision
  FOR EACH STATEMENT EXECUTE FUNCTION strategy_run_append_only();

COMMENT ON TABLE recommendation IS 'Research setup identity; insert header and first revision in one transaction.';
COMMENT ON TABLE recommendation_revision IS 'Immutable research history; no order eligibility. Intraday writes blocked pending I2.';
