-- OM-27 R1: provenance for NSE raw bhavcopy imports. Both tables are append-only.
--
--   nse_bhavcopy_archive            one row per trading date: which exact file (hash) the bars came from.
--   nse_bhavcopy_import_selection  one row per (archive, instrument): the candle that archive linked.
--
-- A later import may add instruments from the same archive (same hash); it never changes an archive
-- row, and a different file for the same date is refused by the importer. The composite foreign key
-- ties every selection to the exact candle it points at, so a linked bar cannot be missing.

CREATE TABLE nse_bhavcopy_archive (
  id                 BIGSERIAL PRIMARY KEY,
  trading_date       DATE NOT NULL UNIQUE,
  file_name          TEXT NOT NULL,
  file_sha256        TEXT NOT NULL CHECK (file_sha256 ~ '^[0-9a-f]{64}$'),
  file_bytes         BIGINT NOT NULL CHECK (file_bytes > 0),
  data_rows          INT NOT NULL CHECK (data_rows >= 0),
  first_ingested_at  TIMESTAMPTZ NOT NULL
);

CREATE TABLE nse_bhavcopy_import_selection (
  archive_id     BIGINT NOT NULL REFERENCES nse_bhavcopy_archive (id),
  instrument_id  BIGINT NOT NULL REFERENCES instrument (id),
  isin           TEXT NOT NULL,
  bar_interval   TEXT NOT NULL DEFAULT 'DAY' CHECK (bar_interval = 'DAY'),
  source         TEXT NOT NULL DEFAULT 'NSE_BHAVCOPY_RAW' CHECK (source = 'NSE_BHAVCOPY_RAW'),
  ts             TIMESTAMPTZ NOT NULL,
  origin         TEXT NOT NULL CHECK (origin IN ('INSERTED', 'PRESENT')),
  selected_at    TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (archive_id, instrument_id),
  CONSTRAINT fk_nse_selection_candle
    FOREIGN KEY (instrument_id, bar_interval, source, ts)
    REFERENCES candle (instrument_id, bar_interval, source, ts)
);

CREATE FUNCTION nse_bhavcopy_provenance_immutable() RETURNS trigger AS $$
BEGIN
  RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_nse_bhavcopy_archive_immutable
  BEFORE UPDATE OR DELETE ON nse_bhavcopy_archive
  FOR EACH ROW EXECUTE FUNCTION nse_bhavcopy_provenance_immutable();

CREATE TRIGGER trg_nse_bhavcopy_selection_immutable
  BEFORE UPDATE OR DELETE ON nse_bhavcopy_import_selection
  FOR EACH ROW EXECUTE FUNCTION nse_bhavcopy_provenance_immutable();
