-- Omega's own review of its news list, once per session after the close (Track B), exactly as received. Research only.
CREATE TABLE omega_self_review (
  message_id  TEXT PRIMARY KEY REFERENCES omega_link_inbox (message_id),
  session     DATE NOT NULL UNIQUE,
  made_at     TIMESTAMPTZ NOT NULL,
  received_at TIMESTAMPTZ NOT NULL,
  body        JSONB NOT NULL
);
CREATE TRIGGER omega_self_review_no_change BEFORE UPDATE OR DELETE ON omega_self_review
  FOR EACH ROW EXECUTE FUNCTION omega_news_no_change();
