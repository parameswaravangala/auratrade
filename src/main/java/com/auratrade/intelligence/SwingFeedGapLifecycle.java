package com.auratrade.intelligence;

import com.auratrade.marketdata.MarketDataGapRegistry;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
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

/** Fails closed on an explicit unresolved feed gap, never on a fabricated price observation. */
@Component
@Profile("!simulation")
@ConditionalOnProperty(
    name = {"auratrade.jobs.enabled", "auratrade.intelligence.swing.enabled"},
    havingValue = "true")
final class SwingFeedGapLifecycle {
  private static final Logger log = LoggerFactory.getLogger(SwingFeedGapLifecycle.class);
  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final MarketDataGapRegistry gaps;
  private final TradingCalendar calendar;
  private final Clock clock;
  private final RecommendationMarketEvidenceWriter writer;

  SwingFeedGapLifecycle(
      JdbcClient jdbc,
      TransactionTemplate transactions,
      MarketDataGapRegistry gaps,
      TradingCalendar calendar,
      Clock clock) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.gaps = gaps;
    this.calendar = calendar;
    this.clock = clock;
    writer = new RecommendationMarketEvidenceWriter(jdbc, transactions, clock);
  }

  @Scheduled(fixedDelay = 5000)
  void scheduled() {
    try {
      reconcile();
    } catch (RuntimeException failure) {
      log.error("Swing feed-gap reconciliation failed", failure);
    }
  }

  int reconcile() {
    Instant now = clock.instant();
    LocalDate session = now.atZone(MarketZones.IST).toLocalDate();
    if (!calendar.covers(session.getYear())
        || !calendar.isTradingDay(session)
        || calendar.isSpecialSession(session)
        || !calendar.isWithinSession(now)) {
      return 0;
    }
    var missing = gaps.snapshot();
    if (missing.isEmpty()) return 0;
    List<Long> active =
        jdbc.sql(
                """
                select h.id from recommendation h
                cross join lateral (
                  select * from recommendation_revision
                  where recommendation_id=h.id order by revision desc limit 1
                ) p
                join strategy_run s on s.id=p.run_id
                where h.style='SWING' and h.signal_session<:session
                  and p.state='PUBLISHED' and p.published_at<=:now and p.valid_until>:now
                  and lower(s.provider)='upstox' and h.instrument_id in (:missing)
                order by h.id limit 100
                """)
            .param("session", session)
            .param("now", Timestamp.from(now))
            .param("missing", missing)
            .query(Long.class)
            .list();
    int revised = 0;
    for (long id : active) {
      if (Boolean.TRUE.equals(transactions.execute(tx -> markStale(id, session, now)))) {
        revised++;
      }
    }
    return revised;
  }

  private boolean markStale(long id, LocalDate session, Instant now) {
    long instrument =
        jdbc.sql(
                "select instrument_id from recommendation where id=:id and style='SWING' for update")
            .param("id", id)
            .query(Long.class)
            .single();
    if (!gaps.snapshot().contains(instrument)) return false;
    var evidence =
        jdbc.sql(
                """
                insert into recommendation_market_evidence
                  (recommendation_id,evaluated_revision,provider,source_event_key,
                   observation_kind,observed_at,received_at,assessed_at,price,
                   source_verified,coverage_complete,decision,reason)
                select h.id,p.revision,s.provider,'feed-gap:' || cast(:session as text),
                       'FEED_GAP',:now,:now,:now,null,false,false,'STALE',
                       'Unresolved live feed gap during swing entry monitoring'
                from recommendation h
                cross join lateral (
                  select * from recommendation_revision
                  where recommendation_id=h.id order by revision desc limit 1
                ) p
                join strategy_run s on s.id=p.run_id
                where h.id=:id and h.style='SWING' and h.signal_session<:session
                  and p.state='PUBLISHED' and p.published_at<=:now and p.valid_until>:now
                  and lower(s.provider)='upstox'
                returning id
                """)
            .param("id", id)
            .param("session", session)
            .param("now", Timestamp.from(now))
            .query(Long.class)
            .optional();
    if (evidence.isEmpty()) return false;
    if (!writer.append(id, evidence.get())) {
      throw new IllegalStateException("Swing feed-gap transition rejected");
    }
    return true;
  }
}
