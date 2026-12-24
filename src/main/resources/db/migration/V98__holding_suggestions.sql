-- Omega's news by company (Track B): one row per story and company, exactly as received. Research only, never an order.
CREATE TABLE omega_share_news (
  message_id  TEXT NOT NULL REFERENCES omega_link_inbox (message_id),
  place       TEXT NOT NULL,
  made_at     TIMESTAMPTZ NOT NULL,
  received_at TIMESTAMPTZ NOT NULL,
  symbol      TEXT NOT NULL,
  at          TIMESTAMPTZ NOT NULL,
  headline    TEXT NOT NULL,
  link        TEXT,
  source      TEXT NOT NULL,
  reason      TEXT NOT NULL,
  effect      TEXT NOT NULL CHECK (effect IN ('good', 'bad', 'unclear')),
  grave       BOOLEAN NOT NULL CHECK (NOT grave OR effect = 'bad'),
  PRIMARY KEY (message_id, place)
);
CREATE INDEX omega_share_news_symbol ON omega_share_news (symbol, at);
CREATE TRIGGER omega_share_news_no_change BEFORE UPDATE OR DELETE ON omega_share_news
  FOR EACH ROW EXECUTE FUNCTION omega_news_no_change();

-- What was suggested for a held paper share, one row each time the suggestion changed, so that it can be judged later.
CREATE TABLE holding_suggestion (
  id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  account_id    BIGINT NOT NULL REFERENCES paper_account (id),
  instrument_id BIGINT NOT NULL REFERENCES instrument (id),
  symbol        TEXT NOT NULL,
  action        TEXT NOT NULL CHECK (action IN ('ADD', 'HOLD', 'REDUCE', 'EXIT', 'REVIEW')),
  quantity      BIGINT NOT NULL CHECK (quantity >= 0),
  held          BIGINT NOT NULL CHECK (held > 0),
  price         NUMERIC(18, 4),
  reason        TEXT NOT NULL,
  headline      TEXT,
  made_at       TIMESTAMPTZ NOT NULL
);
CREATE INDEX holding_suggestion_latest ON holding_suggestion (account_id, instrument_id, id DESC);
CREATE FUNCTION holding_suggestion_no_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'a recorded suggestion is never changed';
END;
$$;
CREATE TRIGGER holding_suggestion_no_change BEFORE UPDATE OR DELETE ON holding_suggestion
  FOR EACH ROW EXECUTE FUNCTION holding_suggestion_no_change();
