package com.auratrade.marketdata;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Stores split and bonus factors (V22, ADR 0068). A reviewed row is never overwritten. */
public class PriceAdjustmentRepository {

  /** One stored row, for review. */
  public record Row(
      long instrumentId,
      String symbol,
      String candleSource,
      LocalDate exDate,
      BigDecimal factor,
      BigDecimal observedRatio,
      BigDecimal volumeRatio,
      String status,
      String detail,
      Instant detectedAt,
      String reviewedNote) {}

  private final JdbcClient jdbc;

  PriceAdjustmentRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Inserts or refreshes a detection; returns false when a human already reviewed it. */
  boolean upsert(long instrumentId, String source, SplitDetector.Detection d, Instant now) {
    int changed =
        jdbc.sql(
                """
                insert into price_adjustment (instrument_id, candle_source, ex_date, factor,
                  observed_ratio, volume_ratio, source, status, detail, detected_at)
                values (:id, :source, :exDate, :factor, :observed, :volume, 'INFERRED', :status,
                  :detail, :now)
                on conflict (instrument_id, candle_source, ex_date) do update set
                  factor = excluded.factor, observed_ratio = excluded.observed_ratio,
                  volume_ratio = excluded.volume_ratio, status = excluded.status,
                  detail = excluded.detail, detected_at = excluded.detected_at
                where price_adjustment.reviewed_note is null
                """)
            .param("id", instrumentId)
            .param("source", source)
            .param("exDate", d.exDate())
            .param("factor", d.ratio().factor())
            .param("observed", d.observedRatio())
            .param("volume", d.volumeRatio())
            .param("status", d.status().name())
            .param("detail", d.detail())
            .param("now", Timestamp.from(now))
            .update();
    return changed > 0;
  }

  /** ACTIVE factors per instrument with an ex-date on or before {@code asOf}. */
  Map<Long, List<PriceAdjustments.Factor>> activeFactors(
      List<Long> instrumentIds, String source, LocalDate asOf) {
    Map<Long, List<PriceAdjustments.Factor>> out = new HashMap<>();
    if (instrumentIds.isEmpty()) return out;
    jdbc.sql(
            """
            select instrument_id, ex_date, factor from price_adjustment
            where instrument_id in (:ids) and candle_source = :source and status = 'ACTIVE'
              and ex_date <= :asOf
            """)
        .param("ids", instrumentIds)
        .param("source", source)
        .param("asOf", asOf)
        .query((rs, n) -> {
          out.computeIfAbsent(rs.getLong(1), k -> new java.util.ArrayList<>())
              .add(
                  new PriceAdjustments.Factor(
                      rs.getObject(2, LocalDate.class), rs.getBigDecimal(3)));
          return null;
        })
        .list();
    return out;
  }

  public List<Row> list(String status) {
    return jdbc.sql(
            """
            select p.instrument_id, i.trading_symbol, p.candle_source, p.ex_date, p.factor,
              p.observed_ratio, p.volume_ratio, p.status, p.detail, p.detected_at, p.reviewed_note
            from price_adjustment p join instrument i on i.id = p.instrument_id
            where (:status = '' or p.status = :status)
            order by p.ex_date desc, i.trading_symbol
            """)
        .param("status", status == null ? "" : status)
        .query((rs, n) ->
            new Row(
                rs.getLong(1),
                rs.getString(2),
                rs.getString(3),
                rs.getObject(4, LocalDate.class),
                rs.getBigDecimal(5),
                rs.getBigDecimal(6),
                rs.getBigDecimal(7),
                rs.getString(8),
                rs.getString(9),
                rs.getTimestamp(10).toInstant(),
                rs.getString(11)))
        .list();
  }

  /** A human decision: REJECTED (never applied again) or ACTIVE (applied). */
  public boolean review(
      long instrumentId, String source, LocalDate exDate, String status, String note) {
    if (!status.equals("REJECTED") && !status.equals("ACTIVE")) {
      throw new IllegalArgumentException("status must be ACTIVE or REJECTED");
    }
    if (note == null || note.isBlank()) throw new IllegalArgumentException("a note is required");
    return jdbc.sql(
                """
                update price_adjustment set status = :status, reviewed_note = :note
                where instrument_id = :id and candle_source = :source and ex_date = :exDate
                """)
            .param("status", status)
            .param("note", note)
            .param("id", instrumentId)
            .param("source", source)
            .param("exDate", exDate)
            .update()
        > 0;
  }
}
