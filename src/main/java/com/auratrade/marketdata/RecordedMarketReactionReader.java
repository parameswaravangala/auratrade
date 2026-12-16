package com.auratrade.marketdata;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Paired recorded closes only; never accesses a provider or a live quote cache. */
public final class RecordedMarketReactionReader {
  public record PairedClose(
      Instant observedAt, BigDecimal securityPrice, BigDecimal benchmarkPrice) {}

  private RecordedMarketReactionReader() {}

  public static List<PairedClose> read(
      JdbcClient jdbc, String isin, Instant from, Instant decisionAt, String source) {
    return jdbc.sql(
            """
            select s.ts + interval '1 minute',s.close,b.close
            from candle s
            join instrument_live i on i.id=s.instrument_id
            join candle b on b.ts=s.ts and b.source=s.source and b.bar_interval=s.bar_interval
            join instrument_live n on n.id=b.instrument_id
            where i.exchange='NSE' and i.segment='EQ' and i.series='EQ' and i.isin=:isin
              and i.identity_scope='LIVE_MASTER' and n.identity_scope='LIVE_MASTER'
              and n.exchange='NSE' and n.segment='INDEX' and n.trading_symbol='NIFTY'
              and s.source=:source and s.bar_interval='MINUTE_1'
              and s.ts >= :from and s.ts + interval '1 minute' <= :decisionAt
              and s.ingested_at <= :decisionAt and b.ingested_at <= :decisionAt
              and s.close > 0 and b.close > 0
            order by s.ts
            """)
        .param("isin", isin)
        .param("from", Timestamp.from(from.minusSeconds(60)))
        .param("decisionAt", Timestamp.from(decisionAt))
        .param("source", source)
        .query((rs, row) ->
            new PairedClose(
                rs.getTimestamp(1).toInstant(), rs.getBigDecimal(2), rs.getBigDecimal(3)))
        .list();
  }
}
