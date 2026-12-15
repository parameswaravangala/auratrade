-- OM-27 historical identity evidence (design PR #240, revision 3; review of PR #242).
--
-- 1. Extraction marker. A row here says: the importer read this archive and extracted every row the
--    file holds for this allowlisted ISIN, in every series, into historical_identity_observation.
--    Absence of an observation is only meaningful for an (archive, ISIN) with a marker.
CREATE TABLE historical_identity_extraction (
  archive_id   BIGINT NOT NULL REFERENCES nse_bhavcopy_archive (id),
  isin         TEXT NOT NULL CHECK (isin ~ '^[A-Z]{2}[A-Z0-9]{9}[0-9]$'),
  extracted_at TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (archive_id, isin)
);

CREATE TRIGGER trg_historical_identity_extraction_immutable
  BEFORE UPDATE OR DELETE ON historical_identity_extraction
  FOR EACH ROW EXECUTE FUNCTION nse_bhavcopy_provenance_immutable();

-- 2. Classification of every NO_EQ_OBSERVATION absence. Derived, never stored in the append-only
--    absence ledger:
--      UNKNOWN              no extraction marker for this archive and ISIN (older archives, or not yet
--                           re-extracted). Never read as "no row".
--      MISMATCH_EQ_EVIDENCE an EQ observation exists alongside the absence. A corruption signal.
--      NON_EQ_OBSERVED      the file has rows for the ISIN, but none in series EQ.
--      NO_ROW               the file has no row at all for the ISIN.
CREATE VIEW nse_absence_classification AS
SELECT a.archive_id,
       a.isin,
       CASE
         WHEN x.archive_id IS NULL THEN 'UNKNOWN'
         WHEN EXISTS (
           SELECT 1 FROM historical_identity_observation o
            WHERE o.archive_id = a.archive_id AND o.isin = a.isin AND o.series = 'EQ')
           THEN 'MISMATCH_EQ_EVIDENCE'
         WHEN EXISTS (
           SELECT 1 FROM historical_identity_observation o
            WHERE o.archive_id = a.archive_id AND o.isin = a.isin AND o.series <> 'EQ')
           THEN 'NON_EQ_OBSERVED'
         ELSE 'NO_ROW'
       END AS classification
  FROM nse_bhavcopy_absence a
  LEFT JOIN historical_identity_extraction x
         ON x.archive_id = a.archive_id AND x.isin = a.isin;
