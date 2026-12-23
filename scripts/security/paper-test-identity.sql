-- OM-27 disposable identity marker. Creates the schema, the one-row table and its immutability.
-- Run once, as the disposable database's superuser, by scripts/security/paper-test-identity-bootstrap.sh,
-- which then inserts the row. It is never a Flyway migration and never runs against the master.
-- Applies to the disposable database only: there is no master object in this file.

CREATE SCHEMA paper_test_identity;

CREATE TABLE paper_test_identity.marker (
  id smallint PRIMARY KEY CHECK (id = 1),
  marker uuid NOT NULL,
  purpose text NOT NULL DEFAULT 'PAPER_TEST_DISPOSABLE' CHECK (purpose = 'PAPER_TEST_DISPOSABLE'),
  profile text NOT NULL DEFAULT 'paper-test' CHECK (profile = 'paper-test'),
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE FUNCTION paper_test_identity.refuse_change() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'paper_test_identity.marker is immutable';
END;
$$;

CREATE TRIGGER marker_immutable
  BEFORE UPDATE OR DELETE ON paper_test_identity.marker
  FOR EACH ROW EXECUTE FUNCTION paper_test_identity.refuse_change();

CREATE TRIGGER marker_no_truncate
  BEFORE TRUNCATE ON paper_test_identity.marker
  FOR EACH STATEMENT EXECUTE FUNCTION paper_test_identity.refuse_change();

REVOKE ALL ON SCHEMA paper_test_identity FROM PUBLIC;
REVOKE ALL ON paper_test_identity.marker FROM PUBLIC;
GRANT USAGE ON SCHEMA paper_test_identity TO paper_test;
GRANT SELECT ON paper_test_identity.marker TO paper_test;
