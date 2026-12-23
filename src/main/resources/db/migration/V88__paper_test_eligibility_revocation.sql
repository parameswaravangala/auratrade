-- OM-27: owner revocation of the paper-test eligibility marker (V87). Revoking is also the abort:
-- every scoped path checks the marker, so a revocation stops the scoped account at once. A marker
-- is in force when its latest grant is newer than every revocation. Rows are insert-only: a trigger
-- refuses UPDATE, and the application never deletes.
CREATE TABLE paper_test_eligibility_revocation (
    id          BIGSERIAL PRIMARY KEY,
    account_id  BIGINT NOT NULL REFERENCES paper_account (id),
    revoked_by  TEXT NOT NULL CHECK (length(trim(revoked_by)) > 0),
    note        TEXT NOT NULL CHECK (length(trim(note)) > 0),
    revoked_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TRIGGER paper_test_eligibility_revocation_no_change
    BEFORE UPDATE ON paper_test_eligibility_revocation
    FOR EACH STATEMENT EXECUTE FUNCTION paper_test_eligibility_append_only();
