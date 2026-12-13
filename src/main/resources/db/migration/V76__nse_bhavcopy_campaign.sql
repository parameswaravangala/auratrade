-- OM-27 item 2: per-date status for the NSE bhavcopy date-wise campaign (local-file mode).
--
-- One row per trading session in the window. Status moves PENDING -> IMPORTED, or to MISSING (no
-- local file yet; retried), or FAILED (retried until failed_attempts reaches the limit, then needs
-- review). Provenance stays in nse_bhavcopy_archive (V75); this table only tracks progress.

CREATE TABLE nse_bhavcopy_campaign_day (
  trading_date     DATE PRIMARY KEY,
  status           TEXT NOT NULL CHECK (status IN ('PENDING', 'IMPORTED', 'MISSING', 'FAILED')),
  failed_attempts  INT NOT NULL DEFAULT 0 CHECK (failed_attempts >= 0),
  file_sha256      TEXT CHECK (file_sha256 IS NULL OR file_sha256 ~ '^[0-9a-f]{64}$'),
  last_error       TEXT CHECK (last_error IS NULL OR char_length(last_error) <= 300),
  updated_at       TIMESTAMPTZ NOT NULL,
  CONSTRAINT ck_campaign_window CHECK (trading_date BETWEEN DATE '2014-01-01' AND DATE '2019-12-31'),
  CONSTRAINT ck_campaign_imported_hash CHECK (status <> 'IMPORTED' OR file_sha256 IS NOT NULL)
);
