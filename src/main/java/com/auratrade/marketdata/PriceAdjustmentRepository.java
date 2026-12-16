package com.auratrade.marketdata;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Stores deep gaps and split or bonus factors (V22, ADR 0068). Reviewed rows are kept. */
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
      LocalDate providerCheckedOn,
      String reviewedNote) {}

  private final JdbcClient jdbc;

  PriceAdjustmentRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Replaces this share's unreviewed rows with the current detections. Reviewed rows stay as the
   * human left them. {@code checkedOn} gives, per ex-date, when the provider's history was found to
   * show the same gap. Returns how many detections were kept back because a reviewed row exists.
   */
  int replaceUnreviewed(
      long instrumentId,
      String source,
      List<SplitDetector.Detection> detections,
      Map<LocalDate, LocalDate> checkedOn,
      Instant now) {
    jdbc.sql(
            """
            delete from price_adjustment
            where instrument_id = :id and candle_source = :source and reviewed_note is null
            """)
        .param("id", instrumentId)
        .param("source", source)
        .update();
    int kept = 0;
    for (SplitDetector.Detection d : detections) {
      int inserted =
          jdbc.sql(
                  """
                  insert into price_adjustment (instrument_id, candle_source, ex_date, factor,
                    observed_ratio, volume_ratio, source, status, detail, detected_at,
                    provider_checked_on)
                  values (:id, :source, :exDate, :factor, :observed, :volume, 'INFERRED',
                    :status, :detail, :now, :checkedOn)
                  on conflict (instrument_id, candle_source, ex_date) do nothing
                  """)
              .param("id", instrumentId)
              .param("source", source)
              .param("exDate", d.exDate())
              .param("factor", d.ratio() == null ? null : d.ratio().factor())
              .param("observed", d.observedRatio())
              .param("volume", d.volumeRatio())
              .param("status", d.status().name())
              .param("detail", d.detail())
              .param("now", Timestamp.from(now))
              .param("checkedOn", checkedOn.get(d.exDate()))
              .update();
      if (inserted == 0) kept++;
    }
    return kept;
  }

  /** Instruments that have any row from this candle source. */
  List<Long> instrumentsWithRows(String source) {
    return jdbc.sql(
            "select distinct instrument_id from price_adjustment where candle_source = :source")
        .param("source", source)
        .query(Long.class)
        .list();
  }

  /** Per instrument, the ex-dates whose gap the provider's history was already found to show. */
  Map<Long, Map<LocalDate, LocalDate>> providerChecked(String source) {
    Map<Long, Map<LocalDate, LocalDate>> out = new HashMap<>();
    jdbc.sql(
            """
            select instrument_id, ex_date, provider_checked_on from price_adjustment
            where candle_source = :source and provider_checked_on is not null
            """)
        .param("source", source)
        .query((rs, n) -> {
          out.computeIfAbsent(rs.getLong(1), k -> new HashMap<>())
              .put(rs.getObject(2, LocalDate.class), rs.getObject(3, LocalDate.class));
          return null;
        })
        .list();
    return out;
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
              p.observed_ratio, p.volume_ratio, p.status, p.detail, p.detected_at,
              p.provider_checked_on, p.reviewed_note
            from price_adjustment p join instrument_live i on i.id = p.instrument_id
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
                rs.getObject(11, LocalDate.class),
                rs.getString(12)))
        .list();
  }

  /**
   * A human decision: REJECTED (never applied again) or ACTIVE (applied). Only a row with a
   * standard ratio can be made ACTIVE.
   */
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
                  and (:status = 'REJECTED' or factor is not null)
                  and exists (select 1 from instrument_live il where il.id = :id)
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
