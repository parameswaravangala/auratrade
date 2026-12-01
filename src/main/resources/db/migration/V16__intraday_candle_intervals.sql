-- Intraday aggregation supports 1m, 3m, 5m, 15m and 30m intervals.
-- Daily candles remain independently ingested and reconciled by the existing EOD job.
ALTER TABLE candle DROP CONSTRAINT IF EXISTS candle_bar_interval_check;
ALTER TABLE candle
  ADD CONSTRAINT ck_candle_bar_interval
  CHECK (bar_interval IN ('DAY', 'MINUTE_1', 'MINUTE_3', 'MINUTE_5', 'MINUTE_15', 'MINUTE_30', 'HOUR_1'));
