package com.auratrade.marketdata;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Durable store for intraday signal candidates and their reviewed lifecycle. */
@Repository
public class IntradayOpportunityRepository {
  public record Opportunity(
      long id,
      long instrumentId,
      String symbol,
      String name,
      IntradaySignal.Type signalType,
      Instant candleTime,
      LocalDate sessionDate,
      BigDecimal close,
      BigDecimal observedVwap,
      BigDecimal referencePrice,
      BigDecimal relativeVolume,
      int score,
      String rationale,
      String state,
      long version,
      Instant createdAt,
      Instant updatedAt) {}

  public record TransitionAudit(
      long id,
      String fromState,
      String toState,
      String actor,
      String note,
      Instant transitionedAt) {}

  private static final String COLUMNS =
      "o.id, o.instrument_id, i.trading_symbol, i.name, o.signal_type, o.candle_time, "
          + "o.session_date, o.close_price, o.observed_vwap, o.reference_price, "
          + "o.relative_volume, o.score, o.rationale, o.state, o.version, "
          + "o.created_at, o.updated_at";

  private final JdbcClient jdbc;

  public IntradayOpportunityRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  Optional<String> newsSubject(long instrumentId) {
    return jdbc.sql(
            "select exchange || ':' || isin from instrument_live where id = :id and isin is not null")
        .param("id", instrumentId)
        .query(String.class)
        .optional();
  }

  /** Idempotent on instrument, signal type and candle timestamp. */
  public boolean save(IntradaySignal signal, LocalDate sessionDate, Instant capturedAt) {
    return jdbc.sql(
                """
                insert into intraday_opportunity
                  (instrument_id, signal_type, candle_time, session_date, close_price,
                   observed_vwap, reference_price, relative_volume, score, rationale,
                   state, version, created_at, updated_at)
                values (:instrument, :type, :time, :session, :close, :vwap, :reference,
                        :volume, :score, :rationale, 'DISCOVERED', 0, :captured, :captured)
                on conflict (instrument_id, signal_type, candle_time) do nothing
                """)
            .param("instrument", signal.instrumentId())
            .param("type", signal.type().name())
            .param("time", Timestamp.from(signal.candleTime()))
            .param("session", sessionDate)
            .param("close", BigDecimal.valueOf(signal.close()))
            .param("vwap", BigDecimal.valueOf(signal.observedVwap()))
            .param("reference", BigDecimal.valueOf(signal.referencePrice()))
            .param("volume", BigDecimal.valueOf(signal.relativeVolume()))
            .param("score", signal.score())
            .param("rationale", signal.rationale())
            .param("captured", Timestamp.from(capturedAt))
            .update()
        == 1;
  }

  public List<Opportunity> findAll(String state, int limit, LocalDate session) {
    return jdbc.sql(
            "select "
                + COLUMNS
                + " from intraday_opportunity o "
                + "join instrument_live i on i.id = o.instrument_id "
                + "where (cast(:state as text) is null or o.state = cast(:state as text)) "
                + "and (cast(:session as date) is null or o.session_date = cast(:session as date)) "
                + "order by o.candle_time desc, o.id desc limit :limit")
        .param("state", state)
        .param("session", session)
        .param("limit", limit)
        .query(IntradayOpportunityRepository::map)
        .list();
  }

  public Optional<Opportunity> findById(long id) {
    return jdbc.sql(
            "select "
                + COLUMNS
                + " from intraday_opportunity o "
                + "join instrument_live i on i.id = o.instrument_id where o.id = :id")
        .param("id", id)
        .query(IntradayOpportunityRepository::map)
        .optional();
  }

  /** Compare-and-set state update plus audit insert; caller supplies the transaction boundary. */
  public boolean transition(
      long id, String expected, String target, String actor, String note, Instant at) {
    int updated =
        jdbc.sql(
                """
                update intraday_opportunity
                   set state = :target, version = version + 1, updated_at = :at
                 where id = :id and state = :expected
                """)
            .param("target", target)
            .param("at", Timestamp.from(at))
            .param("id", id)
            .param("expected", expected)
            .update();
    if (updated != 1) return false;

    jdbc.sql(
            """
            insert into intraday_opportunity_transition
              (opportunity_id, from_state, to_state, actor, note, transitioned_at)
            values (:id, :from, :to, :actor, :note, :at)
            """)
        .param("id", id)
        .param("from", expected)
        .param("to", target)
        .param("actor", actor)
        .param("note", note)
        .param("at", Timestamp.from(at))
        .update();
    return true;
  }

  public List<TransitionAudit> transitions(long opportunityId) {
    return jdbc.sql(
            """
            select id, from_state, to_state, actor, note, transitioned_at
              from intraday_opportunity_transition
             where opportunity_id = :id
             order by id
            """)
        .param("id", opportunityId)
        .query((rs, row) ->
            new TransitionAudit(
                rs.getLong(1),
                rs.getString(2),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                rs.getTimestamp(6).toInstant()))
        .list();
  }

  private static Opportunity map(ResultSet rs, int row) throws SQLException {
    return new Opportunity(
        rs.getLong(1),
        rs.getLong(2),
        rs.getString(3),
        rs.getString(4),
        IntradaySignal.Type.valueOf(rs.getString(5)),
        rs.getTimestamp(6).toInstant(),
        rs.getObject(7, LocalDate.class),
        rs.getBigDecimal(8),
        rs.getBigDecimal(9),
        rs.getBigDecimal(10),
        rs.getBigDecimal(11),
        rs.getInt(12),
        rs.getString(13),
        rs.getString(14),
        rs.getLong(15),
        rs.getTimestamp(16).toInstant(),
        rs.getTimestamp(17).toInstant());
  }
}
