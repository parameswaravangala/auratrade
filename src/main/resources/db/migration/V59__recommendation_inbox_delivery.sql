-- Tie the existing private inbox to committed research events, once per recipient.
ALTER TABLE user_notification
  ADD COLUMN recommendation_event_id BIGINT REFERENCES recommendation_outbox(id) ON DELETE RESTRICT;
ALTER TABLE user_notification
  ADD CONSTRAINT user_notification_recommendation_event_once UNIQUE(user_id, recommendation_event_id);
COMMENT ON COLUMN user_notification.recommendation_event_id IS
  'Durable recommendation revision event; NULL for unrelated account/platform notifications.';
