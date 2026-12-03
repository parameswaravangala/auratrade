-- ADR 0074: shadow paper accounts. Research-only forward tests of one frozen strategy setting,
-- replayed each night by the gate's own simulator from the account's start date. No orders, no
-- approvals and no capital: nothing here can move money or reach paper_account. Rows are booked
-- once and never rewritten; a later replay that disagrees is recorded in shadow_drift.

CREATE TABLE shadow_account (
  id                 BIGSERIAL PRIMARY KEY,
  name               TEXT NOT NULL UNIQUE,
  strategy_id        TEXT NOT NULL,
  strategy_version   TEXT NOT NULL,
  -- Strategy parameters exactly as validated against the strategy's schema at creation.
  params             JSONB NOT NULL,
  max_hold_sessions  INT NOT NULL CHECK (max_hold_sessions > 0),
  -- First session the replay covers: always after the day the account was created, so every
  -- signal comes from data that did not exist when the hypothesis was written.
  started_on         DATE NOT NULL,
  -- The gate's portfolio, recorded for the reader; the replay uses the gate's values.
  initial_capital    NUMERIC(18,2) NOT NULL CHECK (initial_capital > 0),
  max_positions      INT NOT NULL CHECK (max_positions > 0),
  risk_per_trade     NUMERIC(8,6) NOT NULL CHECK (risk_per_trade > 0),
  max_position       NUMERIC(8,6) NOT NULL CHECK (max_position > 0),
  slippage_bps       INT NOT NULL CHECK (slippage_bps >= 0),
  -- What this forward test is meant to show, written before it starts.
  hypothesis         TEXT NOT NULL CHECK (length(trim(hypothesis)) > 0),
  active             BOOLEAN NOT NULL,
  created_at         TIMESTAMPTZ NOT NULL,
  CHECK (started_on > (created_at AT TIME ZONE 'Asia/Kolkata')::date)
);

CREATE TABLE shadow_trade (
  account_id     BIGINT NOT NULL REFERENCES shadow_account (id),
  symbol         TEXT NOT NULL,
  signal_date    DATE NOT NULL,
  entry_date     DATE NOT NULL,
  entry_price    NUMERIC(18,4) NOT NULL,
  quantity       BIGINT NOT NULL CHECK (quantity > 0),
  exit_date      DATE NOT NULL,
  exit_reason    TEXT NOT NULL,
  sessions_held  INT NOT NULL,
  net_pnl        NUMERIC(18,2) NOT NULL,
  booked_on      DATE NOT NULL,       -- session of the replay that first saw this trade
  booked_at      TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (account_id, symbol, entry_date)
);

CREATE TABLE shadow_equity (
  account_id     BIGINT NOT NULL REFERENCES shadow_account (id),
  session_date   DATE NOT NULL,
  equity         NUMERIC(18,2) NOT NULL,
  positions      INT NOT NULL,
  booked_at      TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (account_id, session_date)
);

CREATE TABLE shadow_drift (
  id             BIGSERIAL PRIMARY KEY,
  account_id     BIGINT NOT NULL REFERENCES shadow_account (id),
  found_on       DATE NOT NULL,
  kind           TEXT NOT NULL CHECK (kind IN ('TRADE_CHANGED', 'TRADE_VANISHED', 'EQUITY_CHANGED')),
  detail         TEXT NOT NULL,
  created_at     TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_shadow_drift_account ON shadow_drift (account_id, found_on);

CREATE TABLE shadow_run (
  id               BIGSERIAL PRIMARY KEY,
  account_id       BIGINT NOT NULL REFERENCES shadow_account (id),
  as_of            DATE NOT NULL,
  trades_closed    INT NOT NULL,
  trades_booked    INT NOT NULL,
  days_booked      INT NOT NULL,
  drift_found      INT NOT NULL,
  open_positions   INT NOT NULL,
  final_equity     NUMERIC(18,2) NOT NULL,
  share_failures   INT NOT NULL,
  elapsed_ms       BIGINT NOT NULL,
  created_at       TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_shadow_run_account ON shadow_run (account_id, as_of);
