-- When a story first appeared in the live news on someone's screen, by our clock. With its published and received times it
-- shows how long news takes to reach a reader. One row per story, never changed.
CREATE TABLE news_shown (
  story_id     TEXT PRIMARY KEY,
  headline     TEXT NOT NULL,
  published_at TIMESTAMPTZ NOT NULL,
  received_at  TIMESTAMPTZ,
  shown_at     TIMESTAMPTZ NOT NULL
);
CREATE INDEX news_shown_at ON news_shown (shown_at);
CREATE FUNCTION news_shown_no_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'when a story was first shown is never changed';
END;
$$;
CREATE TRIGGER news_shown_no_change BEFORE UPDATE OR DELETE ON news_shown
  FOR EACH ROW EXECUTE FUNCTION news_shown_no_change();
