-- Slice 2: immutable, provider-lineaged regime readings and owner-approved fill previews.
CREATE SEQUENCE regime_read_seq AS BIGINT START WITH 1 INCREMENT BY 1 NO CYCLE;

CREATE TABLE regime_fill_preview (
  id                    UUID PRIMARY KEY,
  window_from           DATE NOT NULL,
  window_to             DATE NOT NULL,
  methodologies         JSONB NOT NULL,
  counts                JSONB NOT NULL,
  preview_hash          TEXT NOT NULL CHECK (preview_hash ~ '^[0-9a-f]{64}$'),
  created_by            TEXT NOT NULL CHECK (length(created_by) BETWEEN 1 AND 100),
  created_at            TIMESTAMPTZ NOT NULL,
  expires_at            TIMESTAMPTZ NOT NULL,
  CHECK (window_to >= window_from),
  CHECK (expires_at > created_at)
);
CREATE INDEX regime_fill_preview_expiry_idx ON regime_fill_preview (expires_at);

CREATE TABLE regime_snapshot (
  id                    BIGSERIAL PRIMARY KEY,
  methodology_id        TEXT NOT NULL CHECK (methodology_id ~ '^[a-z][a-z0-9]*(-[a-z0-9]+)*$'),
  methodology_version   TEXT NOT NULL CHECK (methodology_version ~ '^[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,4}$'),
  granularity           TEXT NOT NULL CHECK (granularity = 'EOD'),
  index_instrument_id   BIGINT NOT NULL REFERENCES instrument(id) ON DELETE RESTRICT,
  candle_source         TEXT NOT NULL,
  adjustment            TEXT NOT NULL CHECK (adjustment = 'ADJUSTED'),
  session_date          DATE NOT NULL,
  state                 TEXT NOT NULL,
  unknown_reason        TEXT,
  complete              BOOLEAN NOT NULL,
  confidence            NUMERIC(6,4) CHECK (confidence IS NULL),
  calibration           TEXT NOT NULL CHECK (calibration = 'UNCALIBRATED'),
  features              JSONB NOT NULL,
  bars_used             INT NOT NULL CHECK (bars_used >= 0),
  data_as_of            DATE,
  missing_sessions      DATE[] NOT NULL DEFAULT '{}',
  read_seq              BIGINT NOT NULL,
  max_bar_ingested_at   TIMESTAMPTZ,
  input_hash            TEXT NOT NULL CHECK (input_hash ~ '^[0-9a-f]{64}$'),
  hash_schema           TEXT NOT NULL CHECK (hash_schema = 'regime-input-v2'),
  supersedes_id         BIGINT REFERENCES regime_snapshot(id) ON DELETE RESTRICT,
  fill_preview_id       UUID REFERENCES regime_fill_preview(id) ON DELETE RESTRICT,
  computed_at           TIMESTAMPTZ NOT NULL,
  CONSTRAINT regime_snapshot_unknown_reason_chk
    CHECK ((state = 'UNKNOWN') = (unknown_reason IS NOT NULL)),
  CONSTRAINT regime_snapshot_data_asof_chk CHECK (data_as_of IS NULL OR data_as_of <= session_date),
  CONSTRAINT regime_snapshot_complete_chk
    CHECK (complete = (cardinality(missing_sessions) = 0 AND data_as_of = session_date)),
  CONSTRAINT regime_snapshot_read_seq_uq UNIQUE
    (methodology_id, methodology_version, index_instrument_id, candle_source, adjustment,
     session_date, read_seq)
);
CREATE INDEX regime_snapshot_lookup_idx
  ON regime_snapshot (methodology_id, methodology_version, index_instrument_id, candle_source,
                      adjustment, session_date, read_seq DESC);

CREATE FUNCTION regime_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION '% is append-only: % is not allowed', TG_TABLE_NAME, TG_OP;
END;
$$;
CREATE TRIGGER regime_snapshot_no_change BEFORE UPDATE OR DELETE ON regime_snapshot
  FOR EACH ROW EXECUTE FUNCTION regime_append_only();
CREATE TRIGGER regime_snapshot_no_truncate BEFORE TRUNCATE ON regime_snapshot
  FOR EACH STATEMENT EXECUTE FUNCTION regime_append_only();
CREATE TRIGGER regime_fill_preview_no_change BEFORE UPDATE OR DELETE ON regime_fill_preview
  FOR EACH ROW EXECUTE FUNCTION regime_append_only();
CREATE TRIGGER regime_fill_preview_no_truncate BEFORE TRUNCATE ON regime_fill_preview
  FOR EACH STATEMENT EXECUTE FUNCTION regime_append_only();

CREATE VIEW regime_snapshot_current AS
SELECT DISTINCT ON
  (methodology_id, methodology_version, index_instrument_id, candle_source, adjustment, session_date)
  s.*
FROM regime_snapshot s
ORDER BY methodology_id, methodology_version, index_instrument_id, candle_source, adjustment,
         session_date, read_seq DESC;

COMMENT ON TABLE regime_snapshot IS
  'Append-only, point-in-time regime readings; current is the highest coherent read_seq, never a fallback.';
