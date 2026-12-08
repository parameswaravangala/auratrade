package com.auratrade.intelligence;

import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.strategy.TradePlan;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Unwired research-only assessment of observations against a pinned strategy plan. */
final class SwingObservationAssessment {
  private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final TradingCalendar calendar;
  private final ObjectMapper json;
  private final Clock clock;
  private final RecommendationMarketEvidenceWriter writer;

  SwingObservationAssessment(
      JdbcClient jdbc,
      TransactionTemplate transactions,
      TradingCalendar calendar,
      ObjectMapper json,
      Clock clock) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.calendar = calendar;
    this.json = json;
    this.clock = clock;
    this.writer = new RecommendationMarketEvidenceWriter(jdbc, transactions, clock);
  }

  private record Prior(
      int revision,
      long instrument,
      String provider,
      LocalDate session,
      Instant published,
      Instant expiry,
      String plan) {}

  /**
   * The internal caller must prove source identity and chronological coverage. A supplied typed
   * plan must match the immutable stored JSON. No external endpoint or feed is enabled.
   */
  boolean assess(
      long id,
      int expectedRevision,
      TradePlan plan,
      RecommendationObservation event,
      Duration maximumAge) {
    return Boolean.TRUE.equals(
        transactions.execute(tx -> assessLocked(id, expectedRevision, plan, event, maximumAge)));
  }

  private boolean assessLocked(
      long id,
      int expectedRevision,
      TradePlan plan,
      RecommendationObservation event,
      Duration maximumAge) {
    jdbc.sql("select id from recommendation where id=:id and style='SWING' for update")
        .param("id", id)
        .query(Long.class)
        .single();
    var current =
        jdbc.sql(
                """
                select rr.revision, rr.instrument_id, r.provider, rr.session_date,
                       rr.published_at, rr.valid_until, e.trade_plan::text
                from recommendation_revision rr
                join strategy_run r on r.id=rr.run_id
                join strategy_evaluation e on e.run_id=rr.run_id
                  and e.instrument_id=rr.instrument_id
                where rr.recommendation_id=:id and rr.state='PUBLISHED'
                  and rr.revision=(select max(revision) from recommendation_revision
                                   where recommendation_id=:id)
                """)
            .param("id", id)
            .query((rs, n) ->
                new Prior(
                    rs.getInt(1),
                    rs.getLong(2),
                    rs.getString(3),
                    rs.getObject(4, LocalDate.class),
                    rs.getTimestamp(5).toInstant(),
                    rs.getTimestamp(6).toInstant(),
                    rs.getString(7)))
            .optional();
    if (current.isEmpty()) {
      return false;
    }
    Prior prior = current.get();
    Instant now = clock.instant();
    if (prior.revision() != expectedRevision
        || !event.eligibleForAssessment(prior.instrument(), prior.provider(), now)
        || event.observedAt().isBefore(prior.published())
        || !now.isBefore(prior.expiry())) {
      return false;
    }
    if (!json.readTree(prior.plan()).equals(json.readTree(json.writeValueAsString(plan)))) {
      throw new IllegalArgumentException("supplied plan differs from stored evaluation");
    }
    LocalDate first = calendar.nextTradingDay(prior.session());
    var local = event.observedAt().atZone(IST);
    LocalDate day = local.toLocalDate();
    var time = local.toLocalTime();
    if (!calendar.isTradingDay(day)
        || calendar.isSpecialSession(day)
        || calendar.isSpecialSession(first)
        || time.isBefore(TradingCalendar.SESSION_OPEN)
        || time.isAfter(TradingCalendar.SESSION_CLOSE)) {
      return false;
    }
    if (event.kind() == SwingMarketObservationPolicy.Kind.SESSION_OPEN
        && !time.equals(TradingCalendar.SESSION_OPEN)) {
      return false;
    }
    if (event.kind() == SwingMarketObservationPolicy.Kind.DAILY_CLOSE
        && !time.equals(TradingCalendar.SESSION_CLOSE)) {
      return false;
    }
    Instant start = first.atTime(TradingCalendar.SESSION_OPEN).atZone(IST).toInstant();
    var decision =
        SwingMarketObservationPolicy.assess(
            plan, start, prior.expiry(), now, maximumAge, event.observation(), true);
    if (decision != SwingMarketObservationPolicy.Decision.TRIGGERED
        && decision != SwingMarketObservationPolicy.Decision.INVALIDATED
        && decision != SwingMarketObservationPolicy.Decision.STALE) {
      return false;
    }
    long evidence =
        jdbc.sql(
                """
                insert into recommendation_market_evidence
                  (recommendation_id,evaluated_revision,provider,source_event_key,observation_kind,
                   observed_at,received_at,assessed_at,price,source_verified,coverage_complete,
                   decision,reason)
                values (:id,:revision,:provider,:event,:kind,:observed,:received,:now,:price,
                  true,true,:decision,:decision)
                returning id
                """)
            .param("id", id)
            .param("revision", expectedRevision)
            .param("provider", event.provider())
            .param("event", event.sourceEventKey())
            .param("kind", event.kind().name())
            .param("observed", Timestamp.from(event.observedAt()))
            .param("received", Timestamp.from(event.receivedAt()))
            .param("now", Timestamp.from(now))
            .param("price", event.price())
            .param("decision", decision.name())
            .query(Long.class)
            .single();
    if (!writer.append(id, evidence)) {
      throw new IllegalStateException("market evidence transition rejected");
    }
    return true;
  }
}
