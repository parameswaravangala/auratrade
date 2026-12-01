-- ADR 0053: immutable point-in-time evidence for paper-trading entries.
-- One snapshot per BUY proposal; linked to the closed round-trip when that trade exits.
CREATE TABLE paper_signal_snapshot (
  paper_order_id BIGINT PRIMARY KEY REFERENCES paper_order(id),
  account_id BIGINT NOT NULL REFERENCES paper_account(id),
  instrument_id BIGINT NOT NULL REFERENCES instrument(id),
  signal_date DATE NOT NULL,
  fill_date DATE NOT NULL,
  captured_at TIMESTAMPTZ NOT NULL,
  schema_version TEXT NOT NULL,
  payload JSONB NOT NULL,
  paper_trade_id BIGINT REFERENCES paper_trade(id),
  linked_at TIMESTAMPTZ
);

CREATE INDEX idx_paper_signal_snapshot_trade
  ON paper_signal_snapshot (account_id, instrument_id, signal_date);
