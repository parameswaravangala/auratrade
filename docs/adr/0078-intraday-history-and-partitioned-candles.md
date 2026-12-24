# ADR 0078: Intraday history from Upstox and a partitioned candle table

- Status: Accepted (owner decision 2026-12-03: all shares, 1-minute, native partitioning)
- Date: 2026-12-03
- Numbering: drafted as 0076, renumbered because 0076 went to the autonomy ADR. The header comment
  of V25 still says "ADR 0076": V25 is applied, and changing it would break its Flyway checksum.
- Related: ADR 0013 (market data storage), 0016 (candles per source), 0018 (backfill), 0056 to
  0058 (live intraday candles), always-on runbook (backups)

## Context

The owner asked for all historical intraday data Upstox provides. Facts, read from the Upstox v3
historical candle and rate-limiting pages on 2026-12-03:

- Minute and hour bars are "Available from January, 2022".
- One request covers at most "1 month" for 1 to 15 minutes, and "1 quarter" for longer intervals.
- Standard APIs allow 50 per second, 500 per minute and 2,000 per 30 minutes.
- Expired instruments are "Not available" on the standard plan, so delisted shares are missing
  (survivorship bias, as with daily data).

A live call on 2026-12-03 returned whole calendar months in one request: 7,560 bars for October
2025, 8,250 for December 2025, and a 32-day span also worked. Trial loads of RELIANCE for three
months passed validation, including the Diwali month.

Scale for about 2,800 active EQ shares from January 2022:

- one call per share-month, so about 165,000 calls;
- at our 1,600 calls per 30 minutes, that is about 52 hours;
- about 375 bars per session, so about 1.3 billion rows;
- at the measured ~200 bytes per stored row, that is about 260 GB. The Docker disk had 926 GB free.

Before this change `candle` was one plain table of 812 MB, and the live feed already wrote
`MINUTE_1` into it.

## Options

1. **Keep one plain table.** No schema change. But one heap and one index of hundreds of GB:
   inserts slow down once the index outgrows memory, VACUUM is heavy, and the nightly `pg_dump`
   grows to hundreds of GB.
2. **Native partitioning (chosen).** Same logical table, so no Java change, and partitions can be
   handled separately in backups and maintenance.
3. **TimescaleDB hypertable.** About 10x compression. But it needs a new image and extension,
   compression is under the Timescale License, and it adds parts to a solo project.

## Decision

1. **`candle` is partitioned (V25).**
   - It is partitioned `LIST (bar_interval)` into `candle_day`, `candle_intraday` (3, 5, 15 and
     30 minutes, 1 hour) and `candle_m1`.
   - `candle_m1` is partitioned `RANGE (ts)` by IST calendar month, from 2022-01 to 2030-12, plus a
     default partition.
   - Columns, primary key, CHECKs and the `candle_quality` foreign key are unchanged.
   - Months after 2030 fall into the default partition until someone adds partitions. To add one,
     detach the default partition, create the new partitions and move the default partition's rows
     into them.
2. **Intraday backfills are one request per calendar month, newest first.**
   - The endpoint is `POST /dev/marketdata/backfills/intraday?interval=&from=&to=&series=`.
   - Each request has one item per share.
   - Each item is one provider call, writes to one month partition (whose index stays small), and
     is validated on its own. One bad bar therefore fails only that share's month, not five years.
   - There is one open intraday request set per interval.
   - The existing backfill job works through the requests (ADR 0018).
3. **DAY requests run before intraday ones.** The EOD correction backfill (ADR 0025) must not wait
   days behind history.
4. **Minutes use whole calendar months per call** (`Period.ofMonths(1)`, verified live). Hours
   keep 88 days.
5. **Backups skip the data of `candle_m1_*` and `candle_quality`.** The schema is still dumped.
   The history can be downloaded again. Live-feed minute bars of restored days are lost; that is
   accepted.

## Consequences

- The first run takes about 52 hours with a batch size of 800, or about 104 hours at the default
  400 (two batches per 30 minutes). Other jobs share the single scheduler thread, so a running
  batch delays them by at most one batch.
- Disk use grows by about 260 GB. A restore leaves 1-minute history empty until it is backfilled
  again.
- Unverified: whether Upstox's minute history is adjusted for splits and bonuses as of the request
  day, like its daily history (ADR 0068). Until that is checked, do not mix minute bars from
  different download dates around an ex-date.
- Dividends are not adjusted, as for daily bars.

## Addendum, 2026-12-24

- **Closing auction.** From 2026-12-07 Upstox returns minute bars from 15:30 to 15:39 for shares in
  NSE's closing auction, and the session check refused the whole month of each such share. Those
  bars are now left out, with a warning in the item's evidence. Any other bar outside the session is
  still refused. The auction hours come from secondary sources and from the bars themselves, not
  from an NSE circular.
- **Pace.** A bulk call that finds its share of the second or minute limit used now waits (at most
  65 seconds) instead of ending the batch. Before, a night loaded 281 shares instead of about 2,800.
  The limits and the 50% bulk share are unchanged.
- **New sessions.** `auratrade.jobs.minute-history.enabled` (default false) queues the sessions
  since the last whole-market minute request, overnight and only when none is open.
