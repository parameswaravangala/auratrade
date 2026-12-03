-- ADR 0076: candle becomes a partitioned table so years of 1-minute history (about 1.3 billion
-- rows for all shares from 2022) do not live in one heap with one giant index.
--
--   candle                     PARTITION BY LIST (bar_interval)
--     candle_day               DAY
--     candle_intraday          MINUTE_3, MINUTE_5, MINUTE_15, MINUTE_30, HOUR_1
--     candle_m1                MINUTE_1, PARTITION BY RANGE (ts)
--       candle_m1_YYYYMM       one per IST calendar month, 2022-01 to 2030-12
--       candle_m1_default      anything else (tests, older or later bars)
--
-- Month bounds are IST midnights, so a whole trading month lands in one partition and each
-- backfill month (one request per month) writes to one small index that stays in memory.
-- Columns, keys and CHECKs are unchanged; Java code sees the same table.

ALTER TABLE candle_quality DROP CONSTRAINT fk_candle_quality_candle;
ALTER TABLE candle RENAME TO candle_unpartitioned;
ALTER TABLE candle_unpartitioned RENAME CONSTRAINT candle_pkey TO candle_unpartitioned_pkey;

CREATE TABLE candle (
  instrument_id  BIGINT NOT NULL REFERENCES instrument (id),
  bar_interval   TEXT NOT NULL,
  ts             TIMESTAMPTZ NOT NULL,
  open           NUMERIC(18,4) NOT NULL,
  high           NUMERIC(18,4) NOT NULL,
  low            NUMERIC(18,4) NOT NULL,
  close          NUMERIC(18,4) NOT NULL,
  volume         BIGINT NOT NULL CHECK (volume >= 0),
  source         TEXT NOT NULL,
  ingested_at    TIMESTAMPTZ NOT NULL,
  CONSTRAINT candle_pkey PRIMARY KEY (instrument_id, bar_interval, source, ts),
  CONSTRAINT ck_candle_bar_interval
    CHECK (bar_interval IN ('DAY', 'MINUTE_1', 'MINUTE_3', 'MINUTE_5', 'MINUTE_15', 'MINUTE_30',
                            'HOUR_1')),
  CONSTRAINT ck_candle_positive_prices CHECK (open > 0 AND high > 0 AND low > 0 AND close > 0),
  CONSTRAINT ck_candle_ohlc CHECK (high >= GREATEST(open, close) AND low <= LEAST(open, close)),
  CONSTRAINT ck_candle_day_at_ist_midnight
    CHECK (bar_interval <> 'DAY' OR (ts AT TIME ZONE 'Asia/Kolkata')::time = TIME '00:00'),
  CONSTRAINT ck_candle_source CHECK (source ~ '^[A-Z][A-Z0-9_]{1,31}$')
) PARTITION BY LIST (bar_interval);

CREATE TABLE candle_day PARTITION OF candle FOR VALUES IN ('DAY');
CREATE TABLE candle_intraday PARTITION OF candle
  FOR VALUES IN ('MINUTE_3', 'MINUTE_5', 'MINUTE_15', 'MINUTE_30', 'HOUR_1');
CREATE TABLE candle_m1 PARTITION OF candle FOR VALUES IN ('MINUTE_1') PARTITION BY RANGE (ts);
CREATE TABLE candle_m1_default PARTITION OF candle_m1 DEFAULT;

DO $$
DECLARE
  m DATE := DATE '2022-01-01';
BEGIN
  WHILE m < DATE '2031-01-01' LOOP
    EXECUTE format(
      'CREATE TABLE %I PARTITION OF candle_m1 FOR VALUES FROM (%L) TO (%L)',
      'candle_m1_' || to_char(m, 'YYYYMM'),
      (m::timestamp AT TIME ZONE 'Asia/Kolkata'),
      ((m + INTERVAL '1 month')::date::timestamp AT TIME ZONE 'Asia/Kolkata'));
    m := (m + INTERVAL '1 month')::date;
  END LOOP;
END
$$;

INSERT INTO candle SELECT instrument_id, bar_interval, ts, open, high, low, close, volume, source,
                          ingested_at
                   FROM candle_unpartitioned;
DROP TABLE candle_unpartitioned;

ALTER TABLE candle_quality
  ADD CONSTRAINT fk_candle_quality_candle
  FOREIGN KEY (instrument_id, bar_interval, source, ts)
  REFERENCES candle (instrument_id, bar_interval, source, ts)
  ON DELETE CASCADE;
