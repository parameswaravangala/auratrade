-- OM-27 Option A (design PR #240, revision 3): historical-only identities in the instrument table.
--
-- identity_scope separates the live master from identities that exist only in archive history.
--   LIVE_MASTER      every row loaded by the live instrument loader (all existing rows; default).
--   HISTORICAL_ONLY  an NSE ISIN seen in archives but not in the live master. Its master fields
--                    are unknown and stay NULL; its dated evidence lives in
--                    historical_identity_observation, not in first_seen_on / last_seen_on.
--
-- Forward-only. No existing row changes: every current row is LIVE_MASTER and keeps all the fields
-- its CHECK now requires. The historical rows themselves are inserted by a later, separately
-- reviewed change (design PR #240; no insert in this migration).

-- 1. Scope. Existing rows default to LIVE_MASTER.
ALTER TABLE instrument
  ADD COLUMN identity_scope TEXT NOT NULL DEFAULT 'LIVE_MASTER'
    CHECK (identity_scope IN ('LIVE_MASTER', 'HISTORICAL_ONLY'));

-- 2. Master fields that a historical-only identity cannot know become nullable. The conditional CHECK
--    below keeps every one of them required for LIVE_MASTER rows.
ALTER TABLE instrument
  ALTER COLUMN trading_symbol DROP NOT NULL,
  ALTER COLUMN series DROP NOT NULL,
  ALTER COLUMN segment DROP NOT NULL,
  ALTER COLUMN instrument_type DROP NOT NULL,
  ALTER COLUMN tick_size DROP NOT NULL,
  ALTER COLUMN lot_size DROP NOT NULL,
  ALTER COLUMN first_seen_on DROP NOT NULL,
  ALTER COLUMN last_seen_on DROP NOT NULL;

ALTER TABLE instrument ADD CONSTRAINT ck_instrument_scope_fields CHECK (
  (identity_scope = 'LIVE_MASTER'
     AND trading_symbol IS NOT NULL AND series IS NOT NULL AND segment IS NOT NULL
     AND instrument_type IS NOT NULL AND tick_size IS NOT NULL AND lot_size IS NOT NULL
     AND first_seen_on IS NOT NULL AND last_seen_on IS NOT NULL)
  OR
  (identity_scope = 'HISTORICAL_ONLY'
     AND exchange = 'NSE' AND isin IS NOT NULL
     AND first_seen_on IS NULL AND last_seen_on IS NULL)
);

-- 3. Fail closed. A HISTORICAL_ONLY row can change only inside an explicit promotion, which sets the
--    transaction-local flag auratrade.promote_instrument = 'on'. The live loader's upsert
--    (ON CONFLICT ... DO UPDATE) therefore fails loudly when its ISIN already exists as historical,
--    instead of silently adding master data to it. A row cannot be demoted back to historical.
CREATE FUNCTION instrument_historical_guard() RETURNS trigger AS $$
BEGIN
  IF OLD.identity_scope = 'HISTORICAL_ONLY'
     AND current_setting('auratrade.promote_instrument', true) IS DISTINCT FROM 'on' THEN
    RAISE EXCEPTION 'instrument % is HISTORICAL_ONLY and changes only through explicit promotion', OLD.id;
  END IF;
  IF OLD.identity_scope = 'LIVE_MASTER' AND NEW.identity_scope = 'HISTORICAL_ONLY' THEN
    RAISE EXCEPTION 'instrument % cannot be demoted to HISTORICAL_ONLY', OLD.id;
  END IF;
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_instrument_historical_guard
  BEFORE UPDATE ON instrument
  FOR EACH ROW EXECUTE FUNCTION instrument_historical_guard();

-- 4. Dated archive observations for an identity. Keyed by archive, ISIN, series and symbol, so every
--    observed series is kept: a day with an EQ row and a BE row yields two observations. Append-only,
--    using the same guard as the other provenance tables. row_count > 1 means duplicate-key rows in
--    the archive; they are kept as evidence and reported, never merged or deleted.
CREATE TABLE historical_identity_observation (
  archive_id     BIGINT NOT NULL REFERENCES nse_bhavcopy_archive (id),
  instrument_id  BIGINT NOT NULL REFERENCES instrument (id),
  isin           TEXT NOT NULL CHECK (isin ~ '^[A-Z]{2}[A-Z0-9]{9}[0-9]$'),
  series         TEXT NOT NULL,
  symbol         TEXT NOT NULL,
  row_count      INT NOT NULL CHECK (row_count >= 1),
  PRIMARY KEY (archive_id, isin, series, symbol)
);

CREATE TRIGGER trg_historical_identity_observation_immutable
  BEFORE UPDATE OR DELETE ON historical_identity_observation
  FOR EACH ROW EXECUTE FUNCTION nse_bhavcopy_provenance_immutable();

-- 5. The live view. Readers that mean "the current master" should use this view. It filters scope
--    first and takes the latest master date per exchange over LIVE_MASTER rows only, so a historical
--    row can never move that date. Existing readers still query instrument directly; their audit is
--    a separate, required step before any HISTORICAL_ONLY row is inserted.
CREATE VIEW instrument_live AS
SELECT i.*
FROM instrument i
WHERE i.identity_scope = 'LIVE_MASTER'
  AND i.last_seen_on = (
    SELECT max(j.last_seen_on)
    FROM instrument j
    WHERE j.identity_scope = 'LIVE_MASTER' AND j.exchange = i.exchange
  );
