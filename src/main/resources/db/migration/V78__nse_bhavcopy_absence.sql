-- OM-27 review of #239: record allowlisted ISINs with no EQ observation in an archive.
--
-- An absence is a fact about one archive: the file for that trading date had no EQ row for the
-- ISIN. It is NOT evidence that the share was unlisted, and it is never evidence that the day is
-- complete. Keyed by archive, so one absence is recorded once no matter how many scopes ask for the
-- same ISIN. Append-only: the same trigger function that guards nse_bhavcopy_archive refuses UPDATE
-- and DELETE. Rows are written in the same transaction as the archive's bars.

CREATE TABLE nse_bhavcopy_absence (
  archive_id  BIGINT NOT NULL REFERENCES nse_bhavcopy_archive (id),
  isin        TEXT NOT NULL CHECK (isin ~ '^[A-Z]{2}[A-Z0-9]{9}[0-9]$'),
  reason      TEXT NOT NULL CHECK (reason = 'NO_EQ_OBSERVATION'),
  recorded_at TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (archive_id, isin)
);

CREATE TRIGGER trg_nse_bhavcopy_absence_immutable
  BEFORE UPDATE OR DELETE ON nse_bhavcopy_absence
  FOR EACH ROW EXECUTE FUNCTION nse_bhavcopy_provenance_immutable();
