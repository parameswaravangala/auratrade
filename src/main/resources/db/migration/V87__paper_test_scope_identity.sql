-- OM-27: a marker grant is bound to the scope it was granted for (account and exact instant
-- window). Existing grants (V85) carry no identity, so they are never in force again; a new grant
-- under the current scope is needed. Rows are still insert-only (V85 trigger refuses UPDATE).
ALTER TABLE paper_test_eligibility ADD COLUMN scope_identity TEXT;

CREATE INDEX paper_test_eligibility_scope_idx ON paper_test_eligibility (account_id, scope_identity);
