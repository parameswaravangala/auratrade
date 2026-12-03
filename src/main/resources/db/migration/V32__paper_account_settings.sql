-- ADR 0079 slice 5: an account's trading settings, versioned. A new version applies from its
-- effective session; the paper job uses the latest version effective on the session it processes.
-- paper_account keeps the latest version's values (what the screens show as "current").
CREATE TABLE paper_account_settings (
  account_id        BIGINT NOT NULL REFERENCES paper_account (id),
  version           INT NOT NULL CHECK (version > 0),
  screen            TEXT NOT NULL,
  max_positions     INT NOT NULL CHECK (max_positions > 0),
  risk_per_trade    NUMERIC(8,6) NOT NULL CHECK (risk_per_trade > 0),
  max_position      NUMERIC(8,6) NOT NULL CHECK (max_position > 0),
  atr_multiple      NUMERIC(8,4) NOT NULL CHECK (atr_multiple > 0),
  max_hold_sessions INT NOT NULL CHECK (max_hold_sessions > 0),
  regime_filter     BOOLEAN NOT NULL,
  slippage_bps      INT NOT NULL CHECK (slippage_bps >= 0),
  effective_from    DATE NOT NULL,
  reason            TEXT NOT NULL,
  created_by        TEXT NOT NULL,
  created_at        TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (account_id, version)
);

-- Version 1 of every existing account: its settings as opened, from its first session.
INSERT INTO paper_account_settings (account_id, version, screen, max_positions, risk_per_trade,
    max_position, atr_multiple, max_hold_sessions, regime_filter, slippage_bps, effective_from,
    reason, created_by, created_at)
SELECT id, 1, screen, max_positions, risk_per_trade, max_position, atr_multiple,
       max_hold_sessions, regime_filter, slippage_bps, started_on, 'settings at opening',
       'migration', created_at
FROM paper_account;

-- Every new account gets its version 1 the same way, whichever code path inserts it.
CREATE FUNCTION paper_account_settings_v1() RETURNS trigger AS $$
BEGIN
  INSERT INTO paper_account_settings (account_id, version, screen, max_positions,
      risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter, slippage_bps,
      effective_from, reason, created_by, created_at)
  VALUES (NEW.id, 1, NEW.screen, NEW.max_positions, NEW.risk_per_trade, NEW.max_position,
      NEW.atr_multiple, NEW.max_hold_sessions, NEW.regime_filter, NEW.slippage_bps,
      NEW.started_on, 'settings at opening', 'account opened', NEW.created_at);
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER paper_account_settings_v1
  AFTER INSERT ON paper_account
  FOR EACH ROW EXECUTE FUNCTION paper_account_settings_v1();

ALTER TABLE paper_account ADD COLUMN settings_version INT NOT NULL DEFAULT 1;

-- The holding limit a position was bought under; NULL for positions bought before this column.
ALTER TABLE paper_position ADD COLUMN max_hold_sessions INT CHECK (max_hold_sessions > 0);
