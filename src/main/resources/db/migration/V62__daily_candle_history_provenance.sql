-- A previous-session historical provider response is distinguishable from provisional quotes.
-- Existing data is unknown until the normal provider history ingestion refreshes it.
ALTER TABLE candle ADD COLUMN history_confirmed_at TIMESTAMPTZ;
ALTER TABLE candle ADD CONSTRAINT candle_history_confirmation_shape CHECK (
  history_confirmed_at IS NULL OR
  (bar_interval='DAY' AND history_confirmed_at<=ingested_at));
COMMENT ON COLUMN candle.history_confirmed_at IS
  'Ingestion time of a validated historical DAY response for a prior trading date; null means unconfirmed.';
