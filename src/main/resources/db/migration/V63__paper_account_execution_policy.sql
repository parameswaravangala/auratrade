-- Opt-in execution policy. Existing accounts keep their legacy swing behavior.
CREATE TABLE paper_account_execution_policy (
  account_id BIGINT PRIMARY KEY REFERENCES paper_account(id) ON DELETE CASCADE,
  trading_style TEXT NOT NULL CHECK (trading_style IN ('SWING','INTRADAY')),
  entry_source TEXT NOT NULL CHECK (entry_source IN ('LEGACY_SCREEN','RECOMMENDATION_PREVIEW')),
  revision INT NOT NULL CHECK (revision > 0),
  changed_at TIMESTAMPTZ NOT NULL,
  changed_by TEXT NOT NULL,
  CHECK (entry_source <> 'LEGACY_SCREEN' OR trading_style = 'SWING')
);
COMMENT ON TABLE paper_account_execution_policy IS
  'Absent means legacy swing. Preview does not create or approve entry orders.';
