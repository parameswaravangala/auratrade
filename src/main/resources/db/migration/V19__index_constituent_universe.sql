-- Current authoritative membership snapshot for the NIFTY 500 universe.
-- ISIN is the stable join key; symbol is retained for diagnostics only.
CREATE TABLE index_constituent (
  index_code TEXT NOT NULL,
  isin TEXT NOT NULL CHECK (isin ~ '^[A-Z]{2}[A-Z0-9]{9}[0-9]$'),
  trading_symbol TEXT NOT NULL,
  company_name TEXT NOT NULL,
  snapshot_date DATE NOT NULL,
  loaded_at TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (index_code, isin)
);
CREATE INDEX idx_index_constituent_symbol ON index_constituent (index_code, trading_symbol);
