-- ADR 0090: owner-requested backfills that add only missing candles. REPLACE is the behaviour of
-- ADR 0018 (the whole range is refreshed); FILL_MISSING never changes a stored candle.
ALTER TABLE backfill_request
  ADD COLUMN mode         TEXT NOT NULL DEFAULT 'REPLACE' CHECK (mode IN ('REPLACE', 'FILL_MISSING')),
  ADD COLUMN requested_by TEXT,
  ADD COLUMN plan_digest  TEXT;

ALTER TABLE backfill_item
  -- The sessions this item was asked to add, and those the provider had no bar for. A session in
  -- unrecovered is a reported gap: it is never filled with an invented candle.
  ADD COLUMN wanted      DATE[],
  ADD COLUMN unrecovered DATE[];

CREATE INDEX idx_backfill_item_unrecovered ON backfill_item (instrument_id)
  WHERE unrecovered IS NOT NULL;
