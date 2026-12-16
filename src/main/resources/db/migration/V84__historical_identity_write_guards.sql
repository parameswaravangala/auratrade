-- OM-27 Jira execution order (comment 10955, step 2): forward-only write guards for HISTORICAL_ONLY
-- identities at the live-only boundaries.
--
-- A historical identity may hold raw candles and dated evidence (historical_identity_observation,
-- nse_bhavcopy_*). It may not gain a live provider key, a new entry (BUY) order, a paper position,
-- or a watchlist row. Exits stay allowed: SELL orders, updates and deletes are never refused, so
-- authorised cleanup and protective or manual exits still work on any existing row.
--
-- Promotion stays the only way in: a HISTORICAL_ONLY row becomes LIVE_MASTER first (V79 trigger,
-- explicit flag), and only then may provider keys or entries reference it. The guards read the scope
-- at write time, so promotion-then-write in one transaction passes and a write before promotion fails.
--
-- No existing row changes and no existing trigger is replaced.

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

-- Paper orders: a new entry (BUY) or a rebind to a historical identity is refused. SELL orders
-- (exits, protective and manual) are not refused, and status changes on existing rows are not
-- touched by this trigger.
CREATE FUNCTION refuse_historical_identity_order() RETURNS trigger AS $$
BEGIN
  IF (TG_OP = 'INSERT' AND NEW.side = 'BUY')
     OR (TG_OP = 'UPDATE' AND NEW.instrument_id IS DISTINCT FROM OLD.instrument_id) THEN
    IF EXISTS (
      SELECT 1 FROM instrument i
       WHERE i.id = NEW.instrument_id AND i.identity_scope = 'HISTORICAL_ONLY'
    ) THEN
      RAISE EXCEPTION 'paper_order: instrument % is HISTORICAL_ONLY; no new entry or rebind',
        NEW.instrument_id USING ERRCODE = 'check_violation';
    END IF;
  END IF;
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_paper_order_historical_guard
  BEFORE INSERT OR UPDATE OF instrument_id ON paper_order
  FOR EACH ROW EXECUTE FUNCTION refuse_historical_identity_order();
