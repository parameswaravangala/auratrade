-- OM-27 review of PR #242 (findings 2 and 3). Forward-only; no existing row changes.

-- 1. Observation evidence is bound to its identity. A composite foreign key ties each observation to
--    the instrument with the same ISIN, so an ID for one ISIN can never carry another ISIN's evidence.
ALTER TABLE instrument ADD CONSTRAINT uq_instrument_id_isin UNIQUE (id, isin);

ALTER TABLE historical_identity_observation
  ADD CONSTRAINT fk_historical_observation_instrument_isin
  FOREIGN KEY (instrument_id, isin) REFERENCES instrument (id, isin);

-- 2. The identity key (exchange, isin) of an instrument never changes, not even in a promotion. A
--    promotion changes master metadata and scope only. The guard now runs before the promotion flag
--    is checked, so no flag can rebind an identity.
CREATE OR REPLACE FUNCTION instrument_historical_guard() RETURNS trigger AS $$
BEGIN
  IF NEW.exchange IS DISTINCT FROM OLD.exchange OR NEW.isin IS DISTINCT FROM OLD.isin THEN
    RAISE EXCEPTION 'instrument % identity key (exchange, isin) cannot change', OLD.id;
  END IF;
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

-- 3. Fields that readers rely on being NULL for historical rows (series, segment, instrument type,
--    tick and lot size, master dates) are enforced NULL, not merely allowed to be NULL. trading_symbol
--    stays optional: it is display-only for a historical identity.
ALTER TABLE instrument DROP CONSTRAINT ck_instrument_scope_fields;

ALTER TABLE instrument ADD CONSTRAINT ck_instrument_scope_fields CHECK (
  (identity_scope = 'LIVE_MASTER'
     AND trading_symbol IS NOT NULL AND series IS NOT NULL AND segment IS NOT NULL
     AND instrument_type IS NOT NULL AND tick_size IS NOT NULL AND lot_size IS NOT NULL
     AND first_seen_on IS NOT NULL AND last_seen_on IS NOT NULL)
  OR
  (identity_scope = 'HISTORICAL_ONLY'
     AND exchange = 'NSE' AND isin IS NOT NULL
     AND series IS NULL AND segment IS NULL AND instrument_type IS NULL
     AND tick_size IS NULL AND lot_size IS NULL
     AND first_seen_on IS NULL AND last_seen_on IS NULL)
);
