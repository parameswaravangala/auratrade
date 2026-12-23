-- ADR 0090: exchange holiday circulars imported by the owner. The calendar file in the application
-- stays the verified base for past years; a version here adds a year or amends its future days.
-- Rows are never changed: an amendment is a new version of the year.
CREATE TABLE exchange_calendar_version (
  id              BIGSERIAL PRIMARY KEY,
  exchange        TEXT NOT NULL CHECK (exchange = 'NSE'),
  segment         TEXT NOT NULL CHECK (segment = 'CM'),
  timezone        TEXT NOT NULL CHECK (timezone = 'Asia/Kolkata'),
  year            INT NOT NULL CHECK (year BETWEEN 2026 AND 2100),
  version         INT NOT NULL CHECK (version > 0),
  content_sha256  TEXT NOT NULL CHECK (content_sha256 ~ '^[0-9a-f]{64}$'),
  source_url      TEXT NOT NULL CHECK (source_url LIKE 'https://%'),
  circular_id     TEXT NOT NULL,
  circular_date   DATE NOT NULL,
  document_name   TEXT NOT NULL,
  document_sha256 TEXT NOT NULL CHECK (document_sha256 ~ '^[0-9a-f]{64}$'),
  document        BYTEA NOT NULL,
  note            TEXT NOT NULL CHECK (length(btrim(note)) BETWEEN 1 AND 500),
  imported_by     TEXT NOT NULL,
  imported_at     TIMESTAMPTZ NOT NULL,
  UNIQUE (exchange, segment, year, version)
);
CREATE TABLE exchange_calendar_day (
  version_id BIGINT NOT NULL REFERENCES exchange_calendar_version (id),
  day        DATE NOT NULL,
  kind       TEXT NOT NULL CHECK (kind IN ('HOLIDAY', 'SPECIAL')),
  name       TEXT NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 200),
  -- IST. Both empty means the exchange has not published the hours; they are never guessed.
  opens_at   TIME,
  closes_at  TIME,
  PRIMARY KEY (version_id, day),
  CHECK ((opens_at IS NULL) = (closes_at IS NULL)),
  CHECK (opens_at < closes_at),
  CHECK (kind = 'SPECIAL' OR opens_at IS NULL)
);
CREATE FUNCTION exchange_calendar_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION '% is append-only: % is not allowed', tg_table_name, tg_op;
END;
$$;
CREATE TRIGGER exchange_calendar_version_no_change BEFORE UPDATE OR DELETE ON exchange_calendar_version
  FOR EACH ROW EXECUTE FUNCTION exchange_calendar_append_only();
CREATE TRIGGER exchange_calendar_day_no_change BEFORE UPDATE OR DELETE ON exchange_calendar_day
  FOR EACH ROW EXECUTE FUNCTION exchange_calendar_append_only();
