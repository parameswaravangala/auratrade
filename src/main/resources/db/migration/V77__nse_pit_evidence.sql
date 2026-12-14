-- OM-27 item 3 evidence: immutable record of one point-in-time series computation (nse-pit-v4).
--
-- Identity is the key (instrument, cutoff, version, input hash). A second record with the same key
-- must have the same output hash, otherwise the writer refuses it. First-seen audit fields
-- (recorded_at, bars_after_cutoff, actions_after_cutoff) are NOT part of identity: an identical
-- repeat is a no-op and keeps the values from the first record.
--
-- classification is always STRUCTURAL_UNCERTIFIED. A structural READY never implies scientific
-- release. provenance records whether the inputs are SYNTHETIC, ACTUAL or UNKNOWN; UNKNOWN is never
-- treated as certifiable. expected_start is the interval the caller required; it is NULL when the
-- caller did not state one, and it is never invented.
--
-- Append-only. A row trigger refuses UPDATE and DELETE. A statement trigger refuses TRUNCATE while
-- the table holds rows, unless the transaction sets auratrade.evidence_truncate_allowed to 'on'
-- (isolated test cleanup only; production never sets it). This is not a database role separation:
-- the table owner can still change triggers.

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
  expected_start        DATE,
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

CREATE TRIGGER trg_nse_pit_evidence_immutable
  BEFORE UPDATE OR DELETE ON nse_pit_evidence
  FOR EACH ROW EXECUTE FUNCTION nse_pit_evidence_immutable();

CREATE FUNCTION nse_pit_evidence_no_truncate() RETURNS trigger AS $$
BEGIN
  IF current_setting('auratrade.evidence_truncate_allowed', true) IS DISTINCT FROM 'on'
     AND EXISTS (SELECT 1 FROM nse_pit_evidence) THEN
    RAISE EXCEPTION 'nse_pit_evidence is append-only: TRUNCATE refused while it holds rows';
  END IF;
  RETURN NULL;
END;
$$ LANGUAGE plpgsql;

-- Statement level, so it also fires when another table is truncated with CASCADE.
CREATE TRIGGER trg_nse_pit_evidence_no_truncate
  BEFORE TRUNCATE ON nse_pit_evidence
  FOR EACH STATEMENT EXECUTE FUNCTION nse_pit_evidence_no_truncate();
