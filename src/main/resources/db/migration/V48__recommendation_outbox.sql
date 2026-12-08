-- AT-18: durable events committed with the immutable recommendation revision.
-- No transport or execution eligibility is introduced here.
CREATE TABLE recommendation_outbox (
  id BIGSERIAL PRIMARY KEY,
  recommendation_id BIGINT NOT NULL,
  revision INT NOT NULL,
  event_type TEXT NOT NULL CHECK (event_type = 'recommendation.revised.v1'),
  recorded_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
  UNIQUE (recommendation_id, revision),
  FOREIGN KEY (recommendation_id, revision)
    REFERENCES recommendation_revision(recommendation_id, revision) ON DELETE RESTRICT
);

CREATE FUNCTION record_recommendation_outbox() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO recommendation_outbox (recommendation_id, revision, event_type)
    VALUES (NEW.recommendation_id, NEW.revision, 'recommendation.revised.v1');
  RETURN NEW;
END;
$$;

CREATE TRIGGER recommendation_revision_outbox AFTER INSERT ON recommendation_revision
  FOR EACH ROW EXECUTE FUNCTION record_recommendation_outbox();

INSERT INTO recommendation_outbox (recommendation_id, revision, event_type)
  SELECT recommendation_id, revision, 'recommendation.revised.v1'
  FROM recommendation_revision
  ORDER BY recommendation_id, revision
  ON CONFLICT (recommendation_id, revision) DO NOTHING;

COMMENT ON TABLE recommendation_outbox IS
  'Durable revision events committed with their source. IDs are not commit-order cursors.';
