-- OM-27: an account may be used by the paper-test scope only when it carries a dedicated marker
-- granted by the owner. Existing accounts get no marker, so the scope refuses them by default.
-- Rows are inserted by the owner; the application never updates or deletes them. A trigger refuses
-- UPDATE only, so a test database can be cleared (TRUNCATE) between runs.
CREATE TABLE paper_test_eligibility (
    id          BIGSERIAL PRIMARY KEY,
    account_id  BIGINT NOT NULL REFERENCES paper_account (id),
    purpose     TEXT NOT NULL CHECK (purpose = 'PAPER_TEST'),
    granted_by  TEXT NOT NULL CHECK (length(trim(granted_by)) > 0),
    note        TEXT NOT NULL CHECK (length(trim(note)) > 0),
    granted_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE OR REPLACE FUNCTION paper_test_eligibility_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'paper_test_eligibility rows cannot be updated';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER paper_test_eligibility_no_change
    BEFORE UPDATE ON paper_test_eligibility
    FOR EACH STATEMENT EXECUTE FUNCTION paper_test_eligibility_append_only();
