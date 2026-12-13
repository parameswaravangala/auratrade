package com.auratrade.intelligence;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.LiveCandleUpdate;
import com.auratrade.platform.time.MarketZones;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Reads a bounded, membership-first live candle window with explicit quality evidence. */
@Component
final class IntradayWindowReader {
  private final JdbcClient jdbc;

  IntradayWindowReader(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  record Member(String isin, String symbol, Long instrumentId, List<LiveCandleUpdate> history) {}

  record Window(
      LocalDate session, Instant start, String source, List<Member> members, ReplayRoster roster) {
    Window(LocalDate session, Instant start, String source, List<Member> members) {
      this(session, start, source, members, null);
    }
  }

  Window read(Instant start, String source) {
    LocalDate session = start.atZone(MarketZones.IST).toLocalDate();
    Instant open = session.atTime(9, 15).atZone(MarketZones.IST).toInstant();
    if (start.isBefore(open)
        || !start.isBefore(open.plusSeconds(375 * 60L))
        || !start.equals(start.truncatedTo(java.time.temporal.ChronoUnit.MINUTES))
        || source == null
        || source.isBlank()) {
      throw new IllegalArgumentException("Invalid intraday evaluation window");
    }
    Map<String, Member> members = new LinkedHashMap<>();
    jdbc.sql(
            """
            select c.isin,c.trading_symbol,i.id,b.ts,b.open,b.high,b.low,b.close,b.volume,
                   coalesce(q.volume_complete,false)
            from index_constituent c
            left join lateral (
              select id from instrument
              where isin=c.isin and exchange='NSE' and segment='EQ' and series='EQ'
                and last_seen_on=(select max(last_seen_on) from instrument where exchange='NSE')
              order by id limit 1
            ) i on true
            left join candle b on b.instrument_id=i.id and b.bar_interval='MINUTE_1'
              and b.source=:source and b.ts>=:open and b.ts<=:start
            left join candle_quality q on q.instrument_id=b.instrument_id
              and q.bar_interval=b.bar_interval and q.source=b.source and q.ts=b.ts
            where c.index_code='NIFTY500' and c.snapshot_date=:session
            order by c.isin,b.ts
            """)
        .param("source", source)
        .param("open", Timestamp.from(open))
        .param("start", Timestamp.from(start))
        .param("session", session)
        .query((rs, n) -> {
          String isin = rs.getString(1);
          String symbol = rs.getString(2);
          Long instrumentId = rs.getObject(3, Long.class);
          Member member =
              members.computeIfAbsent(
                  isin, key -> new Member(key, symbol, instrumentId, new ArrayList<>()));
          if (instrumentId != null && rs.getTimestamp(4) != null) {
            member
                .history()
                .add(
                    new LiveCandleUpdate(
                        instrumentId,
                        Interval.MINUTE_1,
                        new Candle(
                            rs.getTimestamp(4).toInstant(),
                            rs.getBigDecimal(5),
                            rs.getBigDecimal(6),
                            rs.getBigDecimal(7),
                            rs.getBigDecimal(8),
                            rs.getLong(9)),
                        true,
                        rs.getBoolean(10)));
          }
          return isin;
        })
        .list();
    return new Window(
        session,
        start,
        source,
        members.values().stream()
            .map(m -> new Member(m.isin(), m.symbol(), m.instrumentId(), List.copyOf(m.history())))
            .toList());
  }
}
