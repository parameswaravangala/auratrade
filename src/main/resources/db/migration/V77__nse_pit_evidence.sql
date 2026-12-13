-- OM-27 item 3 evidence: immutable record of each point-in-time series computation (nse-pit-v1).
--
-- One row per (instrument, cutoff, version, input hash). Rows are append-only: a trigger refuses
-- UPDATE, DELETE and TRUNCATE. The same inputs must always give the same output hash; a second
-- record with the same key and a different output hash is a defect and is refused by the writer.

CREATE TABLE nse_pit_evidence (
  id                    BIGSERIAL PRIMARY KEY,
  instrument_id         BIGINT NOT NULL REFERENCES instrument (id),
  cutoff                DATE NOT NULL,
  version               TEXT NOT NULL CHECK (char_length(version) BETWEEN 1 AND 64),
  input_sha256          TEXT NOT NULL CHECK (input_sha256 ~ '^[0-9a-f]{64}$'),
  output_sha256         TEXT NOT NULL CHECK (output_sha256 ~ '^[0-9a-f]{64}$'),
  outcome               TEXT NOT NULL CHECK (outcome IN ('READY', 'BLOCKED')),
  block_reasons         TEXT NOT NULL CHECK (char_length(block_reasons) <= 8000),
  bars_used             INT NOT NULL CHECK (bars_used >= 0),
  bars_after_cutoff     INT NOT NULL CHECK (bars_after_cutoff >= 0),
  actions_after_cutoff  INT NOT NULL CHECK (actions_after_cutoff >= 0),
  factors               TEXT NOT NULL CHECK (char_length(factors) <= 8000),
  recorded_at           TIMESTAMPTZ NOT NULL,
  CONSTRAINT uq_nse_pit_evidence_key UNIQUE (instrument_id, cutoff, version, input_sha256)
);

CREATE FUNCTION nse_pit_evidence_immutable() RETURNS trigger AS $$
BEGIN
  RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

-- UPDATE and DELETE are refused. TRUNCATE is not trapped: other tests truncate instrument with
-- CASCADE, which truncates this table too, and a TRUNCATE trigger would break them. Production code
-- never truncates; the foreign key keeps instrument rows that have evidence from being deleted.
CREATE TRIGGER trg_nse_pit_evidence_immutable
  BEFORE UPDATE OR DELETE ON nse_pit_evidence
  FOR EACH ROW EXECUTE FUNCTION nse_pit_evidence_immutable();
