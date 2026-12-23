-- Omega's news (Track B). First the news to watch: each version of a session's reading list exactly as received.
-- Research only: it holds no score, never becomes an order and never changes a forecast.
CREATE TABLE omega_news_watch (
  message_id  TEXT PRIMARY KEY REFERENCES omega_link_inbox (message_id),
  session     DATE NOT NULL,
  made_at     TIMESTAMPTZ NOT NULL,
  -- Omega's own claim that this version was fixed before 09:00; received_at is our clock.
  frozen      BOOLEAN NOT NULL,
  received_at TIMESTAMPTZ NOT NULL,
  stories     INT NOT NULL,
  items       JSONB NOT NULL,
  moves       JSONB NOT NULL,
  UNIQUE (session, made_at)
);
CREATE UNIQUE INDEX omega_news_watch_one_frozen ON omega_news_watch (session) WHERE frozen;

-- Headlines several publishers carry, shown as a strip. The newest row is the current one.
CREATE TABLE omega_breaking_news (
  message_id  TEXT PRIMARY KEY REFERENCES omega_link_inbox (message_id),
  made_at     TIMESTAMPTZ NOT NULL UNIQUE,
  received_at TIMESTAMPTZ NOT NULL,
  items       JSONB NOT NULL
);

-- The experimental second list: ten shares chosen with news, beside that session's forecast and never instead of it.
CREATE TABLE omega_news_picks (
  message_id  TEXT PRIMARY KEY REFERENCES omega_link_inbox (message_id),
  session     DATE NOT NULL UNIQUE,
  made_at     TIMESTAMPTZ NOT NULL,
  received_at TIMESTAMPTZ NOT NULL,
  items       JSONB NOT NULL
);

CREATE FUNCTION omega_news_no_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'received news is never changed';
END;
$$;
CREATE TRIGGER omega_news_watch_no_change BEFORE UPDATE OR DELETE ON omega_news_watch
  FOR EACH ROW EXECUTE FUNCTION omega_news_no_change();
CREATE TRIGGER omega_news_picks_no_change BEFORE UPDATE OR DELETE ON omega_news_picks
  FOR EACH ROW EXECUTE FUNCTION omega_news_no_change();
CREATE TRIGGER omega_breaking_news_no_change BEFORE UPDATE OR DELETE ON omega_breaking_news
  FOR EACH ROW EXECUTE FUNCTION omega_news_no_change();
