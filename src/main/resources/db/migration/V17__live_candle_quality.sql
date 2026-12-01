-- Keep live-feed quality alongside OHLCV. Missing rows mean quality is unknown, not complete.
CREATE TABLE candle_quality (
  instrument_id   BIGINT NOT NULL,
  bar_interval    TEXT NOT NULL,
  source          TEXT NOT NULL,
  ts              TIMESTAMPTZ NOT NULL,
  volume_complete BOOLEAN NOT NULL,
  recorded_at     TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (instrument_id, bar_interval, source, ts),
  CONSTRAINT fk_candle_quality_candle
    FOREIGN KEY (instrument_id, bar_interval, source, ts)
    REFERENCES candle (instrument_id, bar_interval, source, ts)
    ON DELETE CASCADE
);

CREATE INDEX idx_candle_quality_incomplete
  ON candle_quality (instrument_id, ts)
  WHERE volume_complete = FALSE;
