package com.auratrade.intelligence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Raw historical close fallback for display, never for trading or recommendation assessment. */
final class RealtimeHistoricalPrices {
  private final JdbcClient jdbc;

  RealtimeHistoricalPrices(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  record Close(long instrumentId, double price, Instant barStart, String interval, String source) {}

  List<Close> read(Set<Long> instruments, String source, Instant asOf) {
    if (instruments.size() > 500 || source == null || source.isBlank()) {
      throw new IllegalArgumentException("invalid historical price request");
    }
    if (instruments.isEmpty()) {
      return List.of();
    }
    // Daily bars are stamped at midnight IST. Only use previous calendar days, so a
    // current-day daily bar is never mistaken for a completed session close.
    return jdbc.sql(
            """
            select i.id,c.close,c.ts,c.bar_interval,c.source
            from instrument_live i
            join lateral (
              select close,ts,bar_interval,source
              from candle
              where instrument_id=i.id and source=:source
                and bar_interval='DAY'
                and ts < date_trunc('day',cast(:asOf as timestamptz),'Asia/Kolkata')
                and ingested_at <= :asOf and close > 0
              order by ts desc limit 1
            ) c on true
            where i.id in (:ids) and i.identity_scope = 'LIVE_MASTER'
            order by i.id
            """)
        .param("source", source)
        .param("asOf", Timestamp.from(asOf))
        .param("ids", instruments)
        .query((rs, n) ->
            new Close(
                rs.getLong(1),
                rs.getDouble(2),
                rs.getTimestamp(3).toInstant(),
                rs.getString(4),
                rs.getString(5)))
        .list();
  }
}
