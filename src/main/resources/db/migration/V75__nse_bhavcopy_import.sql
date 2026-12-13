-- OM-27 R1: one append-only provenance row per imported NSE raw bhavcopy file. The candles
-- themselves live in candle under source NSE_BHAVCOPY_RAW; this row ties them to the archive file
-- that produced them (hash, trade date, selected ISINs, counts). Rows are never updated or deleted.

CREATE TABLE nse_bhavcopy_import (
  id               BIGSERIAL PRIMARY KEY,
  trading_date     DATE NOT NULL UNIQUE,
  file_name        TEXT NOT NULL,
  file_sha256      TEXT NOT NULL CHECK (file_sha256 ~ '^[0-9a-f]{64}$'),
  file_bytes       BIGINT NOT NULL CHECK (file_bytes > 0),
  source           TEXT NOT NULL CHECK (source = 'NSE_BHAVCOPY_RAW'),
  data_rows        INT NOT NULL CHECK (data_rows >= 0),
  selected_isins   TEXT NOT NULL,
  inserted         INT NOT NULL CHECK (inserted >= 0),
  already_present  INT NOT NULL CHECK (already_present >= 0),
  ingested_at      TIMESTAMPTZ NOT NULL,
  CONSTRAINT ck_nse_bhavcopy_import_counts
    CHECK (inserted + already_present = cardinality(string_to_array(selected_isins, ',')))
);

CREATE FUNCTION nse_bhavcopy_import_immutable() RETURNS trigger AS $$
BEGIN
  RAISE EXCEPTION 'nse_bhavcopy_import is append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_nse_bhavcopy_import_immutable
  BEFORE UPDATE OR DELETE ON nse_bhavcopy_import
  FOR EACH ROW EXECUTE FUNCTION nse_bhavcopy_import_immutable();
