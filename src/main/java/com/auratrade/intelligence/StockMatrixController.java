package com.auratrade.intelligence;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Membership-first matrix: missing mappings and missing scores remain visible. */
@RestController
final class StockMatrixController {
  private final JdbcClient jdbc;

  StockMatrixController(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  record Row(
      String isin,
      String symbol,
      String name,
      Long instrumentId,
      LocalDate membershipDate,
      LocalDate asOf,
      String source,
      BigDecimal discoveryScore,
      BigDecimal return20d,
      BigDecimal return60d,
      BigDecimal relativeStrength60d,
      BigDecimal volumeRatio20d,
      BigDecimal rsi14,
      String patternsJson) {}

  @GetMapping("/api/v1/market/stock-matrix")
  List<Row> matrix() {
    return jdbc.sql(
            """
            with latest_run as (
              select as_of,candle_source from discovery_run
              order by as_of desc,computed_at desc,candle_source limit 1
            )
            select c.isin,c.trading_symbol,c.company_name,i.id,c.snapshot_date,
                   r.as_of,r.candle_source,r.score,r.return_20d,r.return_60d,
                   r.relative_strength_60d,r.volume_ratio_20d,r.rsi_14,
                   coalesce(r.patterns,'[]'::jsonb)::text
            from index_constituent c
            left join lateral (
              select id from instrument_live
              where isin=c.isin and exchange='NSE' and segment='EQ' and series='EQ'
                and last_seen_on=(select max(last_seen_on) from instrument_live where exchange='NSE')
              order by id limit 1
            ) i on true
            left join latest_run s on true
            left join discovery_ranking r on r.instrument_id=i.id
              and r.as_of=s.as_of and r.candle_source=s.candle_source
            where c.index_code='NIFTY500'
            order by c.trading_symbol,c.isin
            """)
        .query((rs, n) ->
            new Row(
                rs.getString(1),
                rs.getString(2),
                rs.getString(3),
                rs.getObject(4, Long.class),
                rs.getObject(5, LocalDate.class),
                rs.getObject(6, LocalDate.class),
                rs.getString(7),
                rs.getBigDecimal(8),
                rs.getBigDecimal(9),
                rs.getBigDecimal(10),
                rs.getBigDecimal(11),
                rs.getBigDecimal(12),
                rs.getBigDecimal(13),
                rs.getString(14)))
        .list();
  }
}
