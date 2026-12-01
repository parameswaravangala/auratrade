-- Bind a paper deployment to one explicit account and the exact validated strategy evidence.
ALTER TABLE strategy_lifecycle
  ADD COLUMN version_hash CHAR(64),
  ADD COLUMN paper_account_id BIGINT REFERENCES paper_account(id);

CREATE UNIQUE INDEX uq_strategy_lifecycle_paper_account
  ON strategy_lifecycle(paper_account_id)
  WHERE paper_account_id IS NOT NULL;

COMMENT ON COLUMN strategy_lifecycle.version_hash IS
  'SHA-256 of strategy_ref plus the immutable validation result JSON captured at approval.';
COMMENT ON COLUMN strategy_lifecycle.paper_account_id IS
  'Explicit paper account selected at registration; never auto-created or inferred.';
