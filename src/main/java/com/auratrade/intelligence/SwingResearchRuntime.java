package com.auratrade.intelligence;

import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import com.auratrade.strategy.Cadence;
import com.auratrade.strategy.StrategyRegistry;
import com.auratrade.strategy.TradingStyle;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Publishes research from committed EOD runs and reconciles swing validity independently. */
@Component
@Profile("!simulation")
@ConditionalOnProperty(
    name = {"auratrade.jobs.enabled", "auratrade.intelligence.swing.enabled"},
    havingValue = "true")
final class SwingResearchRuntime {
  private static final Logger log = LoggerFactory.getLogger(SwingResearchRuntime.class);

  private final JdbcClient jdbc;
  private final StrategyRegistry registry;
  private final TradingCalendar calendar;
  private final Clock clock;
  private final SwingRecommendationPublisher publisher;
  private final SwingRecommendationLifecycle lifecycle;
  private final EodIntelligenceReport eventReport;

  SwingResearchRuntime(
      JdbcClient jdbc,
      StrategyRegistry registry,
      TradingCalendar calendar,
      Clock clock,
      TransactionTemplate transactions,
      ObjectMapper json,
      EodIntelligenceReport eventReport) {
    this.jdbc = jdbc;
    this.registry = registry;
    this.calendar = calendar;
    this.clock = clock;
    this.eventReport = eventReport;
    this.publisher = new SwingRecommendationPublisher(jdbc, transactions, calendar, json, clock);
    this.lifecycle = new SwingRecommendationLifecycle(jdbc, transactions, clock);
  }

  private record Candidate(long runId, long instrumentId) {}

  @Scheduled(fixedDelay = 60000)
  void reconcile() {
    try {
      lifecycle.reconcile(100);
      var now = clock.instant().atZone(MarketZones.IST);
      LocalDate today = now.toLocalDate();
      if (!calendar.covers(today.getYear())) return;
      if (calendar.isSpecialSession(today)) return;
      LocalDate session =
          calendar.isTradingDay(today) && !now.toLocalTime().isBefore(TradingCalendar.SESSION_CLOSE)
              ? today
              : calendar.previousTradingDay(today);
      if (calendar.isSpecialSession(session)) return;
      for (var strategy : registry.all()) {
        if (strategy.descriptor().style() == TradingStyle.SWING
            && strategy.descriptor().cadence() == Cadence.EOD) {
          publishLatest(strategy.id(), strategy.version(), session);
        }
      }
      eventReport.record(session, clock.instant());
    } catch (RuntimeException failure) {
      log.error("Swing research reconciliation failed", failure);
    }
  }

  /** Only the latest complete run per registered strategy may publish its top five. */
  int publishLatest(String strategy, String version, LocalDate session) {
    List<Candidate> candidates =
        jdbc.sql(
                """
                with latest as (
                  select r.* from strategy_run r
                  join strategy_version v on v.strategy_id=r.strategy_id
                    and v.version=r.strategy_version
                  where r.strategy_id=:strategy and r.strategy_version=:version
                    and r.session_date=:session and r.completed_at<=:now
                    and v.descriptor->>'style'='SWING'
                  order by r.id desc limit 1
                )
                select r.id,e.instrument_id from latest r
                join strategy_evaluation e on e.run_id=r.id
                where r.status='COMPLETED' and r.data_as_of=r.session_date
                  and e.evaluation_status='PASSED' and e.trade_plan is not null
                order by e.score desc,e.instrument_id limit 5
                """)
            .param("strategy", strategy)
            .param("version", version)
            .param("session", session)
            .param("now", Timestamp.from(clock.instant()))
            .query((rs, n) -> new Candidate(rs.getLong(1), rs.getLong(2)))
            .list();
    int changed = 0;
    for (var candidate : candidates) {
      try {
        if (publisher.publish(candidate.runId(), candidate.instrumentId()).changed()) changed++;
      } catch (RuntimeException failure) {
        log.warn(
            "Swing publication failed for run {} instrument {}",
            candidate.runId(),
            candidate.instrumentId(),
            failure);
      }
    }
    return changed;
  }
}
