-- OM-27 Jira execution order (comment 10955, step 2): write guards for HISTORICAL_ONLY identities
-- at the live-only boundaries. Review on PR #249 (corrections 1 and 5).
--
-- A historical identity may hold raw candles and dated evidence (historical_identity_observation,
-- historical_identity_extraction, nse_bhavcopy_*). It may not gain a live provider key, a watchlist
-- row, a paper position, or any paper order of any side. No historical position can therefore exist,
-- so there is nothing to exit. A remediation path for an existing historical exposure is not part of
-- this migration: if one is ever needed it is a new, reviewed migration, and until then the database
-- refuses it.
--
-- Promotion stays the only way in: a HISTORICAL_ONLY row becomes LIVE_MASTER first (V79 trigger,
-- explicit flag), and only then may provider keys or orders reference it. The guards read the scope
-- at write time, so promotion-then-write in one transaction passes and a write before promotion fails.
--
-- Covered write paths: INSERT, INSERT ... ON CONFLICT DO UPDATE (the BEFORE INSERT trigger fires on
-- the proposed row), UPDATE that changes the instrument, UPDATE that changes the side. Status updates
-- on existing live rows are not touched. No existing row changes and no existing trigger is replaced.

CREATE FUNCTION refuse_historical_identity_key() RETURNS trigger AS $$
BEGIN
  IF EXISTS (
    SELECT 1 FROM instrument i
     WHERE i.id = NEW.instrument_id AND i.identity_scope = 'HISTORICAL_ONLY'
  ) THEN
    RAISE EXCEPTION '%: instrument % is HISTORICAL_ONLY; live-only writes need a promotion first',
      TG_TABLE_NAME, NEW.instrument_id USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- Live provider keys: a historical identity never acquires one.
CREATE TRIGGER trg_provider_key_historical_guard
  BEFORE INSERT OR UPDATE OF instrument_id ON instrument_provider_key
  FOR EACH ROW EXECUTE FUNCTION refuse_historical_identity_key();

-- Watchlist rows: a historical identity is never watched.
CREATE TRIGGER trg_watchlist_item_historical_guard
  BEFORE INSERT OR UPDATE OF instrument_id ON watchlist_item
  FOR EACH ROW EXECUTE FUNCTION refuse_historical_identity_key();

-- Paper positions: a position is only created by an entry, so a historical identity cannot hold one.
CREATE TRIGGER trg_paper_position_historical_guard
  BEFORE INSERT OR UPDATE OF instrument_id ON paper_position
  FOR EACH ROW EXECUTE FUNCTION refuse_historical_identity_key();

-- Paper orders: no order of any side for a historical identity. An UPDATE that changes the instrument
-- or the side is refused too, so a row cannot be moved onto a historical identity or turned from one
-- side into another after it exists.
CREATE FUNCTION refuse_historical_identity_order() RETURNS trigger AS $$
BEGIN
  IF TG_OP = 'INSERT'
     OR NEW.instrument_id IS DISTINCT FROM OLD.instrument_id
     OR NEW.side IS DISTINCT FROM OLD.side THEN
    IF EXISTS (
      SELECT 1 FROM instrument i
       WHERE i.id = NEW.instrument_id AND i.identity_scope = 'HISTORICAL_ONLY'
    ) THEN
      RAISE EXCEPTION 'paper_order: instrument % is HISTORICAL_ONLY; no order of any side',
        NEW.instrument_id USING ERRCODE = 'check_violation';
    END IF;
  END IF;
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_paper_order_historical_guard
  BEFORE INSERT OR UPDATE OF instrument_id, side ON paper_order
  FOR EACH ROW EXECUTE FUNCTION refuse_historical_identity_order();
