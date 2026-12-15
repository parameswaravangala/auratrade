package com.auratrade.overview;

import com.auratrade.marketdata.Candle;
import com.auratrade.overview.MarketOverview.Breadth;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Reads stored daily candles for the market overview (ADR 0070). Read-only. */
class MarketOverviewRepository {

  /** A one-day move larger than this is a possible corporate action and is not counted. */
  static final BigDecimal MAX_MOVE = new BigDecimal("0.40");

  private final JdbcClient jdbc;

  MarketOverviewRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Daily bars per NSE index trading symbol from {@code from} on, oldest first. */
  Map<String, List<Candle>> indexBars(List<String> symbols, String source, LocalDate from) {
    Map<String, List<Candle>> out = new LinkedHashMap<>();
    if (symbols.isEmpty()) return out;
    jdbc.sql(
            """
            select i.trading_symbol, c.ts, c.open, c.high, c.low, c.close, c.volume
            from candle c
            join instrument_live i on i.id = c.instrument_id
            where i.exchange = 'NSE' and i.segment = 'INDEX' and i.trading_symbol in (:symbols)
              and c.bar_interval = 'DAY' and c.source = :source and c.ts >= :from
            order by i.trading_symbol, c.ts
            """)
        .param("symbols", symbols)
        .param("source", source)
        .param("from", Timestamp.from(from.atStartOfDay(MarketZones.IST).toInstant()))
        .query(rs -> {
          out.computeIfAbsent(rs.getString(1), k -> new ArrayList<>())
              .add(
                  new Candle(
                      rs.getTimestamp(2).toInstant(),
                      rs.getBigDecimal(3),
                      rs.getBigDecimal(4),
                      rs.getBigDecimal(5),
                      rs.getBigDecimal(6),
                      rs.getLong(7)));
        });
    return out;
  }

  /**
   * Advances, declines and shares above their 50-session average on {@code session}, over the
   * current listed shares of the given series (fund units excluded). Raw closes.
   */
  Breadth breadth(LocalDate session, String source, List<String> series) {
    var rows =
        jdbc.sql(
                """
                with listed as (
                  select id from instrument_live
                  where exchange = 'NSE' and isin is not null and isin not like 'INF%'
                    and series in (:series)
                    and last_seen_on = (select max(last_seen_on) from instrument_live
                                        where exchange = 'NSE')
                ), bars as (
                  select c.instrument_id, c.ts, c.close,
                         row_number() over w_desc as rn,
                         avg(c.close) over w50 as sma50,
                         count(*) over w50 as n50
                  from candle c
                  join listed l on l.id = c.instrument_id
                  where c.bar_interval = 'DAY' and c.source = :source
                    and c.ts >= :from and c.ts < :until
                  window w_desc as (partition by c.instrument_id order by c.ts desc),
                         w50 as (partition by c.instrument_id order by c.ts
                                 rows between 49 preceding and current row)
                )
                select b.close, p.close, b.sma50, b.n50
                from bars b
                left join bars p on p.instrument_id = b.instrument_id and p.rn = 2
                where b.rn = 1 and b.ts = :session
                """)
            .param("series", series)
            .param("source", source)
            .param(
                "from",
                Timestamp.from(session.minusDays(120).atStartOfDay(MarketZones.IST).toInstant()))
            .param(
                "until",
                Timestamp.from(session.plusDays(1).atStartOfDay(MarketZones.IST).toInstant()))
            .param("session", Timestamp.from(session.atStartOfDay(MarketZones.IST).toInstant()))
            .query((rs, n) ->
                new Row(
                    rs.getBigDecimal(1), rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getInt(4)))
            .list();
    return count(session, rows);
  }

  /**
   * Instrument ids of the current listed shares (same universe as discovery) with these trading
   * symbols. A symbol listed twice keeps the lowest id.
   */
  Map<String, Long> shareIds(List<String> symbols, List<String> series) {
    Map<String, Long> out = new LinkedHashMap<>();
    if (symbols.isEmpty()) return out;
    jdbc.sql(
            """
            select i.trading_symbol, i.id from instrument_live i
            where i.exchange = 'NSE' and i.isin is not null and i.isin not like 'INF%'
              and i.series in (:series) and i.trading_symbol in (:symbols)
              and i.last_seen_on = (select max(last_seen_on) from instrument_live where exchange = 'NSE')
            order by i.id
            """)
        .param("series", series)
        .param("symbols", symbols)
        .query(rs -> {
          out.putIfAbsent(rs.getString(1), rs.getLong(2));
        });
    return out;
  }

  record Row(BigDecimal close, BigDecimal previous, BigDecimal sma50, int sessions) {}

  /** Pure counting, separate from SQL so it can be unit tested. */
  static Breadth count(LocalDate session, List<Row> rows) {
    int adv = 0, dec = 0, unch = 0, skipped = 0, above = 0, with50 = 0;
    for (Row r : rows) {
      if (r.previous() == null || r.previous().signum() == 0) {
        skipped++;
        continue;
      }
      BigDecimal move =
          r.close().divide(r.previous(), java.math.MathContext.DECIMAL64).subtract(BigDecimal.ONE);
      if (move.abs().compareTo(MAX_MOVE) > 0) {
        skipped++;
        continue;
      }
      switch (r.close().compareTo(r.previous())) {
        case 1 -> adv++;
        case -1 -> dec++;
        default -> unch++;
      }
      if (r.sessions() >= 50 && r.sma50() != null) {
        with50++;
        if (r.close().compareTo(r.sma50()) > 0) above++;
      }
    }
    return new Breadth(
        session,
        adv,
        dec,
        unch,
        skipped,
        above,
        with50,
        percent(adv, adv + dec + unch),
        percent(above, with50));
  }

  private static BigDecimal percent(int part, int whole) {
    return whole == 0
        ? BigDecimal.ZERO.setScale(1)
        : new BigDecimal(part * 100L).divide(new BigDecimal(whole), 1, RoundingMode.HALF_UP);
  }
}
