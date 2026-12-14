-- OM-27 item 3 evidence: immutable record of one point-in-time series computation (nse-pit-v4).
--
-- Identity is (instrument, cutoff, version, input hash, provenance). The input hash commits to the
-- expected start, so a row always carries the interval its computation used. The same inputs with
-- a different provenance (SYNTHETIC, ACTUAL, UNKNOWN) are separate observations, not conflicts.
-- A second record with the same identity must have the same output hash, otherwise the writer
-- refuses it. First-seen audit fields (recorded_at, bars_after_cutoff, actions_after_cutoff) are NOT
-- part of identity: an identical repeat is a no-op and keeps the values from the first record.
--
-- classification is always STRUCTURAL_UNCERTIFIED. A structural READY never implies scientific
-- release. provenance is what the caller declared about the inputs; UNKNOWN is never certifiable.
--
-- Append-only. A row trigger refuses UPDATE and DELETE. A statement trigger refuses TRUNCATE while
-- the table holds rows, for any session, including CASCADE from instrument. This is a guardrail
-- against accidental erasure, not an authorization boundary: the table owner can change triggers,
-- and the runtime role is not restricted from TRUNCATE here (no privilege change in this migration).
-- Tests clear rows only by rolling back their own transaction.

CREATE TABLE nse_pit_evidence (
  id                    BIGSERIAL PRIMARY KEY,
  instrument_id         BIGINT NOT NULL REFERENCES instrument (id),
  cutoff                DATE NOT NULL,
  version               TEXT NOT NULL CHECK (version ~ '^nse-pit-v[0-9]+$'),
  input_sha256          TEXT NOT NULL CHECK (input_sha256 ~ '^[0-9a-f]{64}$'),
  output_sha256         TEXT NOT NULL CHECK (output_sha256 ~ '^[0-9a-f]{64}$'),
  outcome               TEXT NOT NULL CHECK (outcome IN ('READY', 'BLOCKED')),
  classification        TEXT NOT NULL CHECK (classification = 'STRUCTURAL_UNCERTIFIED'),
  provenance            TEXT NOT NULL CHECK (provenance IN ('SYNTHETIC', 'ACTUAL', 'UNKNOWN')),
  expected_start        DATE NOT NULL,
  block_reasons         TEXT NOT NULL CHECK (char_length(block_reasons) <= 8000),
  bars_used             INT NOT NULL CHECK (bars_used >= 0),
  bars_after_cutoff     INT NOT NULL CHECK (bars_after_cutoff >= 0),
  actions_after_cutoff  INT NOT NULL CHECK (actions_after_cutoff >= 0),
  factors               TEXT NOT NULL CHECK (char_length(factors) <= 8000),
  recorded_at           TIMESTAMPTZ NOT NULL,
  CONSTRAINT ck_nse_pit_evidence_interval CHECK (expected_start <= cutoff),
  CONSTRAINT uq_nse_pit_evidence_key
    UNIQUE (instrument_id, cutoff, version, input_sha256, provenance)
);

CREATE FUNCTION nse_pit_evidence_immutable() RETURNS trigger AS $$
BEGIN
  RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_nse_pit_evidence_immutable
  BEFORE UPDATE OR DELETE ON nse_pit_evidence
  FOR EACH ROW EXECUTE FUNCTION nse_pit_evidence_immutable();

CREATE FUNCTION nse_pit_evidence_no_truncate() RETURNS trigger AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM nse_pit_evidence) THEN
    RAISE EXCEPTION 'nse_pit_evidence is append-only: TRUNCATE refused while it holds rows';
  END IF;
  RETURN NULL;
END;
$$ LANGUAGE plpgsql;

-- Statement level, so it also fires when another table is truncated with CASCADE.
CREATE TRIGGER trg_nse_pit_evidence_no_truncate
  BEFORE TRUNCATE ON nse_pit_evidence
  FOR EACH STATEMENT EXECUTE FUNCTION nse_pit_evidence_no_truncate();
