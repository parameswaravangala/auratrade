-- Advisory observations are not recommendation revisions or execution signals.
ALTER TABLE user_notification ADD COLUMN recommendation_advisory_key TEXT;
ALTER TABLE user_notification ADD COLUMN recommendation_advisory_evidence JSONB;
ALTER TABLE user_notification ADD CONSTRAINT user_notification_advisory_once
  UNIQUE (user_id, recommendation_advisory_key);
ALTER TABLE user_notification ADD CONSTRAINT user_notification_advisory_shape CHECK (
  (recommendation_advisory_key IS NULL AND recommendation_advisory_evidence IS NULL)
  OR (recommendation_advisory_key IS NOT NULL AND recommendation_advisory_evidence IS NOT NULL
      AND jsonb_typeof(recommendation_advisory_evidence) = 'object'
      AND recommendation_event_id IS NULL));
