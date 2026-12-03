-- Watchlists (ADR 0075): each paper account has its own list of shares to follow, added by the
-- owner (from the radar or a stock page) or, for autonomous accounts later, by the account itself.
-- Nothing here can place or propose an order. Timestamps are set by the application's Clock.
CREATE TABLE watchlist (
  id          BIGSERIAL PRIMARY KEY,
  account_id  BIGINT NOT NULL UNIQUE REFERENCES paper_account (id),
  created_at  TIMESTAMPTZ NOT NULL
);

CREATE TABLE watchlist_item (
  watchlist_id   BIGINT NOT NULL REFERENCES watchlist (id),
  instrument_id  BIGINT NOT NULL REFERENCES instrument (id),
  symbol         TEXT NOT NULL,
  added_at       TIMESTAMPTZ NOT NULL,
  -- Who added it: the owner, or the account's own automation (never removes OWNER rows).
  added_by       TEXT NOT NULL CHECK (added_by IN ('OWNER', 'AUTO')),
  added_from     TEXT NOT NULL CHECK (added_from IN ('RADAR', 'STOCK_PAGE', 'OTHER')),
  -- The latest stored daily bar when the share was added: "since added" is measured from it.
  added_session  DATE,
  added_close    NUMERIC(18,4),
  -- The radar's view that session, kept as it was (the radar recomputes every night).
  score_at_add   NUMERIC(7,2),
  tags_at_add    TEXT[] NOT NULL,
  note           TEXT CHECK (note IS NULL OR length(note) <= 500),
  PRIMARY KEY (watchlist_id, instrument_id)
);
