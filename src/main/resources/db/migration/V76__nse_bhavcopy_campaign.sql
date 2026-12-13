-- OM-27 item 2: per-date status for the NSE bhavcopy date-wise campaign (local-file mode).
--
-- One row per trading session in the window. Status moves PENDING -> IMPORTED, or to MISSING (no
-- local file yet; retried), or FAILED (retried until failed_attempts reaches the limit, then needs
-- review). Provenance stays in nse_bhavcopy_archive (V75); this table only tracks progress.
--
-- isin_scope_sha256 binds an IMPORTED date to the ISIN allowlist it was imported for, so a larger
-- allowlist later makes the date due again (same file, additive selections; V75 allows that).
-- hash_verification says whether the file matched an expected hash registered beforehand
-- (nse_bhavcopy_expected_hash) or only its own fingerprint (UNVERIFIED).
-- touch_seq orders due work least-recently-touched first, so a long run of missing files cannot
-- starve the dates after it.

CREATE SEQUENCE nse_bhavcopy_campaign_touch_seq;

CREATE TABLE nse_bhavcopy_campaign_day (
  trading_date       DATE PRIMARY KEY,
  status             TEXT NOT NULL CHECK (status IN ('PENDING', 'IMPORTED', 'MISSING', 'FAILED')),
  failed_attempts    INT NOT NULL DEFAULT 0 CHECK (failed_attempts >= 0),
  file_sha256        TEXT CHECK (file_sha256 IS NULL OR file_sha256 ~ '^[0-9a-f]{64}$'),
  hash_verification  TEXT CHECK (hash_verification IN ('VERIFIED', 'UNVERIFIED')),
  isin_scope_sha256  TEXT CHECK (isin_scope_sha256 IS NULL OR isin_scope_sha256 ~ '^[0-9a-f]{64}$'),
  last_error         TEXT CHECK (last_error IS NULL OR char_length(last_error) <= 300),
  touch_seq          BIGINT NOT NULL DEFAULT 0,
  updated_at         TIMESTAMPTZ NOT NULL,
  CONSTRAINT ck_campaign_window CHECK (trading_date BETWEEN DATE '2014-01-01' AND DATE '2019-12-31'),
  CONSTRAINT ck_campaign_imported CHECK (
    status <> 'IMPORTED'
    OR (file_sha256 IS NOT NULL AND hash_verification IS NOT NULL AND isin_scope_sha256 IS NOT NULL))
);

-- Expected SHA-256 of a session's file, registered by the owner from an independent source before
-- import. Append-only: a registered value cannot be changed or removed.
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
