package com.auratrade.marketdata;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

/** Quality/provenance metadata for live candles; absent rows mean quality is unknown. */
public final class CandleQualityRepository {
  private final NamedParameterJdbcTemplate batch;

  CandleQualityRepository(NamedParameterJdbcTemplate batch) {
    this.batch = batch;
  }

  public void upsert(
      long instrumentId,
      Interval interval,
      String source,
      List<LiveCandleUpdate> updates,
      Instant recordedAt) {
    SqlParameterSource[] params =
        updates.stream()
            .map(
                update ->
                    new MapSqlParameterSource()
                        .addValue("id", instrumentId)
                        .addValue("interval", interval.name())
                        .addValue("source", source)
                        .addValue("ts", Timestamp.from(update.candle().ts()))
                        .addValue("volumeComplete", update.volumeComplete())
                        .addValue("recorded", Timestamp.from(recordedAt)))
            .toArray(SqlParameterSource[]::new);
    batch.batchUpdate(
        """
        insert into candle_quality
          (instrument_id, bar_interval, source, ts, volume_complete, recorded_at)
        values (:id, :interval, :source, :ts, :volumeComplete, :recorded)
        on conflict (instrument_id, bar_interval, source, ts) do update set
          volume_complete = excluded.volume_complete,
          recorded_at = excluded.recorded_at
        """,
        params);
  }
}
