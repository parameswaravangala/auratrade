package com.auratrade.intelligence;

import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Assess confirmed opening and closing prices, never a provisional EOD snapshot or fill. */
@Component
@Profile("!simulation")
@ConditionalOnProperty(
    name = {"auratrade.jobs.enabled", "auratrade.intelligence.swing.enabled"},
    havingValue = "true")
final class SwingDailyCloseLifecycle {
  private static final Logger log = LoggerFactory.getLogger(SwingDailyCloseLifecycle.class);
  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final TradingCalendar calendar;
  private final Clock clock;
  private final RecommendationMarketEvidenceWriter writer;

  SwingDailyCloseLifecycle(
      JdbcClient jdbc, TransactionTemplate transactions, TradingCalendar calendar, Clock clock) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.calendar = calendar;
    this.clock = clock;
    this.writer = new RecommendationMarketEvidenceWriter(jdbc, transactions, clock);
  }

  @Scheduled(fixedDelay = 60000)
  void scheduled() {
    try {
      reconcile();
    } catch (RuntimeException failure) {
      log.error("Swing confirmed daily-close reconciliation failed", failure);
    }
  }

  int reconcile() {
    Instant now = clock.instant();
    LocalDate today = now.atZone(MarketZones.IST).toLocalDate();
    if (!calendar.covers(today.getYear())) return 0;
    LocalDate session = calendar.previousTradingDay(today);
    if (calendar.isSpecialSession(session)) return 0;
    Instant close =
        session.atTime(TradingCalendar.SESSION_CLOSE).atZone(MarketZones.IST).toInstant();
    var active =
        jdbc.sql(
                """
                select h.id from recommendation h
                cross join lateral (
                  select * from recommendation_revision
                  where recommendation_id=h.id order by revision desc limit 1
                ) p
                where h.style='SWING' and h.signal_session<:session
                  and p.state='PUBLISHED' and p.published_at<=:close and p.valid_until>:now
                order by h.id
                """)
            .param("session", session)
            .param("close", Timestamp.from(close))
            .param("now", Timestamp.from(now))
            .query(Long.class)
            .list();
    int revised = 0;
    for (long id : active) {
      if (Boolean.TRUE.equals(transactions.execute(tx -> confirmOpening(id, session, now)))) {
        revised++;
        continue;
      }
      if (Boolean.TRUE.equals(transactions.execute(tx -> invalidate(id, session, close, now)))) {
        revised++;
      }
    }
    return revised;
  }

  /** Only the first eligible session's confirmed open can establish this delayed observation. */
  private boolean confirmOpening(long id, LocalDate session, Instant now) {
    LocalDate signal =
        jdbc.sql(
                "select signal_session from recommendation where id=:id and style='SWING' for update")
            .param("id", id)
            .query(LocalDate.class)
            .single();
    if (!calendar.nextTradingDay(signal).equals(session)) return false;
    Instant open = session.atTime(TradingCalendar.SESSION_OPEN).atZone(MarketZones.IST).toInstant();
    Instant close =
        session.atTime(TradingCalendar.SESSION_CLOSE).atZone(MarketZones.IST).toInstant();
    var evidence =
        jdbc.sql(
                """
                insert into recommendation_market_evidence
                  (recommendation_id,evaluated_revision,provider,source_event_key,
                   observation_kind,observed_at,received_at,assessed_at,price,
                   source_verified,coverage_complete,decision,reason)
                select h.id,p.revision,s.provider,
                  'confirmed-session-open:'||b.ts::text||':'||b.ingested_at::text,
                  'SESSION_OPEN',:open,b.history_confirmed_at,:now,b.open,true,true,
                  'TRIGGERED','Delayed historical confirmation of first-session opening price; not a fill'
                from recommendation h
                cross join lateral (
                  select * from recommendation_revision
                  where recommendation_id=h.id order by revision desc limit 1
                ) p
                join strategy_run s on s.id=p.run_id
                join strategy_evaluation e on e.run_id=p.run_id
                  and e.instrument_id=p.instrument_id
                join instrument_live i on i.id=h.instrument_id
                join candle b on b.instrument_id=h.instrument_id and b.bar_interval='DAY'
                  and b.source=upper(s.provider) and b.ts=:dayStart
                where h.id=:id and h.style='SWING' and p.state='PUBLISHED'
                  and p.published_at<=:open and p.valid_until>:now
                  and i.exchange='NSE' and i.segment='EQ'
                  and b.history_confirmed_at=b.ingested_at
                  and b.history_confirmed_at>=:close and b.history_confirmed_at<=:now
                  and b.open>0 and b.volume>0
                  and b.open>(e.trade_plan->>'stop')::numeric
                  and b.open<=(e.trade_plan->'entry'->>'maxPrice')::numeric
                  and (e.trade_plan->'entry'->>'type'='NEXT_OPEN'
                    or (e.trade_plan->'entry'->>'type'='BUY_STOP'
                      and b.open>=(e.trade_plan->'entry'->>'trigger')::numeric))
                  and exists (
                    select 1 from job_run j where j.job_name='price-adjustments'
                      and j.status='SUCCEEDED' and j.window_to>=:session
                      and j.finished_at<=:now)
                  and not exists (
                    select 1 from price_adjustment a where a.instrument_id=h.instrument_id
                      and a.candle_source=b.source and a.ex_date>h.signal_session
                      and a.ex_date<=:session and a.status<>'REJECTED')
                returning id
                """)
            .param("id", id)
            .param("session", session)
            .param("dayStart", Timestamp.from(session.atStartOfDay(MarketZones.IST).toInstant()))
            .param("open", Timestamp.from(open))
            .param("close", Timestamp.from(close))
            .param("now", Timestamp.from(now))
            .query(Long.class)
            .optional();
    if (evidence.isEmpty()) return false;
    if (!writer.append(id, evidence.get())) {
      throw new IllegalStateException("Swing opening observation transition rejected");
    }
    return true;
  }

  private boolean invalidate(long id, LocalDate session, Instant close, Instant now) {
    jdbc.sql("select id from recommendation where id=:id and style='SWING' for update")
        .param("id", id)
        .query(Long.class)
        .single();
    var evidence =
        jdbc.sql(
                """
                insert into recommendation_market_evidence
                  (recommendation_id,evaluated_revision,provider,source_event_key,
                   observation_kind,observed_at,received_at,assessed_at,price,
                   source_verified,coverage_complete,decision,reason)
                select h.id,p.revision,s.provider,
                  'confirmed-daily-close:'||b.ts::text||':'||b.ingested_at::text,
                  'DAILY_CLOSE',:close,b.history_confirmed_at,:now,b.close,
                  true,true,'INVALIDATED','Confirmed historical daily close below pinned invalidation level'
                from recommendation h
                cross join lateral (
                  select * from recommendation_revision
                  where recommendation_id=h.id order by revision desc limit 1
                ) p
                join strategy_run s on s.id=p.run_id
                join strategy_evaluation e on e.run_id=p.run_id
                  and e.instrument_id=p.instrument_id
                join instrument_live i on i.id=h.instrument_id
                join candle b on b.instrument_id=h.instrument_id and b.bar_interval='DAY'
                  and b.source=upper(s.provider) and b.ts=:dayStart
                where h.id=:id and h.style='SWING' and p.state='PUBLISHED'
                  and h.signal_session<:session and p.session_date<:session
                  and p.published_at<=:close and p.valid_until>:now
                  and i.exchange='NSE' and i.segment='EQ'
                  and b.history_confirmed_at=b.ingested_at
                  and b.history_confirmed_at>=:close and b.history_confirmed_at<=:now
                  and b.close>0 and b.volume>0
                  and e.trade_plan->'invalidation'->>'reason' is not null
                  and b.close<(e.trade_plan->'invalidation'->>'level')::numeric
                  and exists (
                    select 1 from job_run j where j.job_name='price-adjustments'
                      and j.status='SUCCEEDED' and j.window_to>=:session
                      and j.finished_at<=:now)
                  and not exists (
                    select 1 from price_adjustment a where a.instrument_id=h.instrument_id
                      and a.candle_source=b.source and a.ex_date>h.signal_session
                      and a.ex_date<=:session and a.status<>'REJECTED')
                returning id
                """)
            .param("id", id)
            .param("session", session)
            .param("dayStart", Timestamp.from(session.atStartOfDay(MarketZones.IST).toInstant()))
            .param("close", Timestamp.from(close))
            .param("now", Timestamp.from(now))
            .query(Long.class)
            .optional();
    if (evidence.isEmpty()) return false;
    if (!writer.append(id, evidence.get())) {
      throw new IllegalStateException("Swing daily-close transition rejected");
    }
    return true;
  }
}
