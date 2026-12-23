-- ADR 0090: transaction reset as an owner operation over one or all eligible paper accounts.
-- While an operation runs, its accounts are HELD: every writer is refused, first in code
-- (PaperRepository.lockStatus) and here by triggers, so no path can be missed. The hold ends only
-- when an owner resumes (after a verified reconciliation) or releases the accounts.

ALTER TABLE paper_account
  -- Counts resets. A decision or message from an earlier epoch never creates a transaction.
  ADD COLUMN reset_epoch   BIGINT NOT NULL DEFAULT 0 CHECK (reset_epoch >= 0),
  ADD COLUMN last_reset_at TIMESTAMPTZ,
  ADD COLUMN reset_hold    BIGINT;

CREATE TABLE paper_reset_operation (
  id              BIGSERIAL PRIMARY KEY,
  -- From the client, so a repeated request returns the same operation.
  request_id      UUID NOT NULL UNIQUE,
  scope           TEXT NOT NULL CHECK (scope IN ('ALL', 'SELECTED')),
  account_ids     BIGINT[] NOT NULL CHECK (cardinality(account_ids) > 0),
  preview_digest  TEXT NOT NULL CHECK (preview_digest ~ '^[0-9a-f]{64}$'),
  preview         JSONB NOT NULL,
  reason          TEXT NOT NULL CHECK (length(btrim(reason)) BETWEEN 1 AND 500),
  requested_by    TEXT NOT NULL,
  status          TEXT NOT NULL CHECK (status IN
      ('RUNNING', 'AWAITING_RESUME', 'FAILED', 'RESTORED', 'RESUMED', 'RELEASED')),
  phase           TEXT NOT NULL CHECK (phase IN ('DRAIN', 'BACKUP', 'RESET', 'RECONCILE', 'DONE')),
  detail          TEXT,
  runner          TEXT,
  runner_until    TIMESTAMPTZ,
  backup_file     TEXT,
  backup_sha256   TEXT,
  reset_at        TIMESTAMPTZ,
  reconciliation  JSONB,
  created_at      TIMESTAMPTZ NOT NULL,
  updated_at      TIMESTAMPTZ NOT NULL,
  finished_at     TIMESTAMPTZ,
  finished_by     TEXT
);
-- One open operation at a time.
CREATE UNIQUE INDEX paper_reset_operation_open ON paper_reset_operation ((true))
  WHERE status NOT IN ('RESUMED', 'RELEASED');

-- The backup each reset needs before it may change anything. The same text is written to a file.
CREATE TABLE paper_reset_backup (
  operation_id BIGINT PRIMARY KEY REFERENCES paper_reset_operation (id),
  sha256       TEXT NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
  payload      TEXT NOT NULL,
  created_at   TIMESTAMPTZ NOT NULL
);
CREATE FUNCTION paper_reset_backup_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'paper_reset_backup is append-only: % is not allowed', tg_op;
END;
$$;
CREATE TRIGGER paper_reset_backup_no_change BEFORE UPDATE OR DELETE ON paper_reset_backup
  FOR EACH ROW EXECUTE FUNCTION paper_reset_backup_append_only();

-- Writes to a held account are refused, except by its own operation, which names itself in the
-- transaction-local setting auratrade.reset_operation. FOR SHARE waits for a hold being placed.
CREATE FUNCTION refuse_write_to_held_account() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  held BIGINT;
BEGIN
  SELECT reset_hold INTO held FROM paper_account WHERE id = NEW.account_id FOR SHARE;
  IF held IS NOT NULL
     AND held::text IS DISTINCT FROM current_setting('auratrade.reset_operation', true) THEN
    RAISE EXCEPTION 'paper account % is held by reset operation %', NEW.account_id, held
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END;
$$;
CREATE TRIGGER trg_paper_order_hold BEFORE INSERT OR UPDATE ON paper_order
  FOR EACH ROW EXECUTE FUNCTION refuse_write_to_held_account();
CREATE TRIGGER trg_paper_position_hold BEFORE INSERT OR UPDATE ON paper_position
  FOR EACH ROW EXECUTE FUNCTION refuse_write_to_held_account();
CREATE TRIGGER trg_paper_trade_hold BEFORE INSERT OR UPDATE ON paper_trade
  FOR EACH ROW EXECUTE FUNCTION refuse_write_to_held_account();
CREATE TRIGGER trg_paper_equity_hold BEFORE INSERT OR UPDATE ON paper_equity
  FOR EACH ROW EXECUTE FUNCTION refuse_write_to_held_account();
CREATE TRIGGER trg_paper_review_hold BEFORE INSERT OR UPDATE ON paper_review
  FOR EACH ROW EXECUTE FUNCTION refuse_write_to_held_account();
CREATE TRIGGER trg_paper_signal_snapshot_hold BEFORE INSERT OR UPDATE ON paper_signal_snapshot
  FOR EACH ROW EXECUTE FUNCTION refuse_write_to_held_account();
CREATE TRIGGER trg_paper_activity_state_hold BEFORE INSERT OR UPDATE ON paper_activity_runtime_state
  FOR EACH ROW EXECUTE FUNCTION refuse_write_to_held_account();

CREATE FUNCTION refuse_change_of_held_account() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.reset_hold IS NOT NULL
     AND OLD.reset_hold::text IS DISTINCT FROM current_setting('auratrade.reset_operation', true) THEN
    RAISE EXCEPTION 'paper account % is held by reset operation %', OLD.id, OLD.reset_hold
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END;
$$;
CREATE TRIGGER trg_paper_account_hold
  BEFORE UPDATE OF cash, started_on, status, initial_capital, reset_hold, reset_epoch ON paper_account
  FOR EACH ROW EXECUTE FUNCTION refuse_change_of_held_account();

COMMENT ON TABLE paper_reset_operation IS
  'Owner reset operations over paper accounts (ADR 0090). Never a live brokerage account: this platform has none.';
