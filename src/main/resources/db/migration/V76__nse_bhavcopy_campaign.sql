-- OM-27 item 2: status for the NSE bhavcopy date-wise campaign (local-file mode).
--
-- nse_bhavcopy_campaign_session  the seeded trading sessions (calendar window).
-- nse_bhavcopy_campaign_scope    one row per ISIN allowlist ("scope"), canonical and immutable.
-- nse_bhavcopy_campaign_day      one row per (session, scope): PENDING, IMPORTED, MISSING or FAILED.
--
-- Each scope has its own retries, capped at the limit, so a failed expansion never touches the
-- scope already imported. Verification is not stored here: it is derived from the archive
-- (V75) and nse_bhavcopy_expected_hash, so it cannot go stale. touch_seq orders due work least
-- recently touched first, so a long run of missing files cannot starve later dates.

CREATE SEQUENCE nse_bhavcopy_campaign_touch_seq;

CREATE TABLE nse_bhavcopy_campaign_session (
  trading_date  DATE PRIMARY KEY,
  CONSTRAINT ck_campaign_session_window CHECK (trading_date BETWEEN DATE '2014-01-01' AND DATE '2019-12-31')
);

CREATE TABLE nse_bhavcopy_campaign_scope (
  scope_sha256  TEXT PRIMARY KEY CHECK (scope_sha256 ~ '^[0-9a-f]{64}$'),
  isin_list     TEXT NOT NULL CHECK (char_length(isin_list) > 0),
  created_at    TIMESTAMPTZ NOT NULL
);

CREATE TABLE nse_bhavcopy_campaign_day (
  trading_date     DATE NOT NULL REFERENCES nse_bhavcopy_campaign_session (trading_date),
  scope_sha256     TEXT NOT NULL REFERENCES nse_bhavcopy_campaign_scope (scope_sha256),
  status           TEXT NOT NULL CHECK (status IN ('PENDING', 'IMPORTED', 'MISSING', 'FAILED')),
  failed_attempts  INT NOT NULL DEFAULT 0 CHECK (failed_attempts >= 0),
  file_sha256      TEXT CHECK (file_sha256 IS NULL OR file_sha256 ~ '^[0-9a-f]{64}$'),
  last_error       TEXT CHECK (last_error IS NULL OR char_length(last_error) <= 300),
  touch_seq        BIGINT NOT NULL DEFAULT 0,
  updated_at       TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (trading_date, scope_sha256),
  CONSTRAINT ck_campaign_imported_hash CHECK (status <> 'IMPORTED' OR file_sha256 IS NOT NULL)
);

-- Expected SHA-256 of a session's file, registered from an independent source. Append-only: a
-- registered value cannot be changed or removed.
CREATE TABLE nse_bhavcopy_expected_hash (
  trading_date   DATE PRIMARY KEY,
  file_sha256    TEXT NOT NULL CHECK (file_sha256 ~ '^[0-9a-f]{64}$'),
  source_ref     TEXT NOT NULL CHECK (char_length(source_ref) BETWEEN 1 AND 300),
  registered_at  TIMESTAMPTZ NOT NULL,
  CONSTRAINT ck_expected_hash_window CHECK (trading_date BETWEEN DATE '2014-01-01' AND DATE '2019-12-31')
);

CREATE FUNCTION nse_bhavcopy_expected_hash_immutable() RETURNS trigger AS $$
BEGIN
  RAISE EXCEPTION 'nse_bhavcopy_expected_hash is append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_nse_bhavcopy_expected_hash_immutable
  BEFORE UPDATE OR DELETE ON nse_bhavcopy_expected_hash
  FOR EACH ROW EXECUTE FUNCTION nse_bhavcopy_expected_hash_immutable();
