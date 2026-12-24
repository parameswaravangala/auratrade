-- Omega's list as it stood at each change during a session (Track B). Every version is kept exactly as received; the
-- newest is the current one. The morning list in omega_news_picks stays the only one that is judged. Never an order.
CREATE TABLE omega_live_list (
  message_id  TEXT PRIMARY KEY REFERENCES omega_link_inbox (message_id),
  session     DATE NOT NULL,
  made_at     TIMESTAMPTZ NOT NULL,
  received_at TIMESTAMPTZ NOT NULL,
  items       JSONB NOT NULL,
  dropped     JSONB NOT NULL,
  UNIQUE (session, made_at)
);
CREATE TRIGGER omega_live_list_no_change BEFORE UPDATE OR DELETE ON omega_live_list
  FOR EACH ROW EXECUTE FUNCTION omega_news_no_change();
