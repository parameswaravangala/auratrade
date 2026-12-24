-- The day each share was listed on NSE, from NSE's own list of securities; replaced as a whole on
-- each successful refresh. The strategy checks use it to tell "too new" from "price missing".
CREATE TABLE nse_listing (
  isin       TEXT PRIMARY KEY,
  symbol     TEXT NOT NULL,
  listed_on  DATE NOT NULL,
  loaded_at  TIMESTAMPTZ NOT NULL,
  source_url TEXT NOT NULL
);
