-- OM-27 historical identity evidence (design PR #240, revision 3; review of PR #242 and #243).
-- Unmerged when written, so this file is the first and only definition of these objects.

-- 1. Observations bind to an NSE identity by (id, exchange, isin). V80 bound by (id, isin) only, which
--    would let an observation point at another exchange's instrument with the same ISIN.
ALTER TABLE instrument ADD CONSTRAINT uq_instrument_id_exchange_isin UNIQUE (id, exchange, isin);

ALTER TABLE historical_identity_observation
  ADD COLUMN exchange TEXT NOT NULL DEFAULT 'NSE' CHECK (exchange = 'NSE');

ALTER TABLE historical_identity_observation
  DROP CONSTRAINT fk_historical_observation_instrument_isin;

ALTER TABLE historical_identity_observation
  ADD CONSTRAINT fk_historical_observation_instrument_exchange_isin
  FOREIGN KEY (instrument_id, exchange, isin) REFERENCES instrument (id, exchange, isin);

-- 2. Extraction marker. A row says: the importer read this archive and recorded every row the file
--    holds for this allowlisted ISIN, in every series, as observations. Append-only.
CREATE TABLE historical_identity_extraction (
  archive_id   BIGINT NOT NULL REFERENCES nse_bhavcopy_archive (id),
  isin         TEXT NOT NULL CHECK (isin ~ '^[A-Z]{2}[A-Z0-9]{9}[0-9]$'),
  extracted_at TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (archive_id, isin)
);

CREATE TRIGGER trg_historical_identity_extraction_immutable
  BEFORE UPDATE OR DELETE ON historical_identity_extraction
  FOR EACH ROW EXECUTE FUNCTION nse_bhavcopy_provenance_immutable();

-- 3. Classification of each NO_EQ_OBSERVATION absence. Derived, never stored in the absence ledger.
--    Order matters:
--      MISMATCH_EQ_EVIDENCE  an EQ observation exists for an ISIN the same archive recorded as absent.
--                            Checked first, with or without an extraction marker: a contradiction is
--                            never hidden by a missing marker.
--      UNKNOWN               no extraction marker: the archive was not extracted for this ISIN.
--      NON_EQ_OBSERVED       the file has rows for the ISIN, none in series EQ.
--      NO_ROW                the extraction found no row at all for the ISIN.
CREATE VIEW nse_absence_classification AS
SELECT a.archive_id,
       a.isin,
       CASE
         WHEN EXISTS (
           SELECT 1 FROM historical_identity_observation o
            WHERE o.archive_id = a.archive_id AND o.isin = a.isin AND o.series = 'EQ')
           THEN 'MISMATCH_EQ_EVIDENCE'
         WHEN x.archive_id IS NULL THEN 'UNKNOWN'
         WHEN EXISTS (
           SELECT 1 FROM historical_identity_observation o
            WHERE o.archive_id = a.archive_id AND o.isin = a.isin AND o.series <> 'EQ')
           THEN 'NON_EQ_OBSERVED'
         ELSE 'NO_ROW'
       END AS classification
  FROM nse_bhavcopy_absence a
  LEFT JOIN historical_identity_extraction x
         ON x.archive_id = a.archive_id AND x.isin = a.isin;
