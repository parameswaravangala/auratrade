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

/** Compare recorded EOD regimes, not tick-derived guesses or automatic invalidations. */
@Component
@Profile("!simulation")
@ConditionalOnProperty(
    name = {"auratrade.jobs.enabled", "auratrade.intelligence.recommendation-alerts.enabled"},
    havingValue = "true")
final class RecommendationRegimeWarningRuntime {
  private static final Logger log =
      LoggerFactory.getLogger(RecommendationRegimeWarningRuntime.class);
  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final TradingCalendar calendar;
  private final Clock clock;

  RecommendationRegimeWarningRuntime(
      JdbcClient jdbc, TransactionTemplate transactions, TradingCalendar calendar, Clock clock) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.calendar = calendar;
    this.clock = clock;
  }

  @Scheduled(fixedDelay = 30000)
  void scheduled() {
    try {
      reconcile();
    } catch (RuntimeException failure) {
      log.error("Recommendation regime advisory reconciliation failed", failure);
    }
  }

  int reconcile() {
    Instant now = clock.instant();
    var local = now.atZone(MarketZones.IST);
    LocalDate today = local.toLocalDate();
    if (!calendar.covers(today.getYear()) || calendar.isSpecialSession(today)) return 0;
    LocalDate expected =
        calendar.isTradingDay(today) && !local.toLocalTime().isBefore(TradingCalendar.SESSION_CLOSE)
            ? today
            : calendar.previousTradingDay(today);
    if (calendar.isSpecialSession(expected)) return 0;
    var active =
        jdbc.sql(
                """
                select h.id from recommendation h
                cross join lateral (
                  select * from recommendation_revision
                  where recommendation_id=h.id order by revision desc limit 1
                ) p
                join strategy_run s on s.id=p.run_id
                where p.state='PUBLISHED' and p.published_at<=:now and p.valid_until>:now
                  and jsonb_array_length(s.regime_snapshot_ids)>0
                order by h.id
                """)
            .param("now", Timestamp.from(now))
            .query(Long.class)
            .list();
    int delivered = 0;
    for (long id : active) {
      Integer count = transactions.execute(tx -> publish(id, expected, now));
      if (count != null) delivered += count;
    }
    return delivered;
  }

  private int publish(long id, LocalDate expected, Instant now) {
    jdbc.sql("select id from recommendation where id=:id for update")
        .param("id", id)
        .query(Long.class)
        .single();
    return jdbc.sql(
            """
            with candidate as (
              select h.id,h.strategy_id,h.style,i.trading_symbol,p.revision,
                b.id as baseline_id,b.state as baseline_state,b.session_date as baseline_session,
                c.id as current_id,c.state as current_state,c.session_date as current_session,
                c.computed_at,c.methodology_id,c.methodology_version
              from recommendation h
              cross join lateral (
                select * from recommendation_revision
                where recommendation_id=h.id order by revision desc limit 1
              ) p
              join strategy_run s on s.id=p.run_id
              join instrument_live i on i.id=h.instrument_id
              join regime_snapshot b on s.regime_snapshot_ids @> jsonb_build_array(b.id)
              join instrument_live idx on idx.id=b.index_instrument_id
              cross join lateral (
                select x.* from regime_snapshot x
                where x.methodology_id=b.methodology_id
                  and x.methodology_version=b.methodology_version
                  and x.index_instrument_id=b.index_instrument_id
                  and x.candle_source=b.candle_source and x.adjustment=b.adjustment
                  and x.granularity=b.granularity and x.session_date=:expected
                  and x.computed_at<=:now
                order by x.read_seq desc limit 1
              ) c
              left join intraday_run_window w on w.run_id=p.run_id
              where h.id=:id and p.state='PUBLISHED' and p.valid_until>:now
                and p.published_at<=:now and s.completed_at<=p.published_at
                and (h.style='SWING' or w.candle_source='UPSTOX_LIVE')
                and idx.exchange='NSE' and idx.segment='INDEX' and idx.trading_symbol='NIFTY'
                and b.methodology_id='nifty-trend' and b.methodology_version='1.0.0'
                and b.granularity='EOD' and b.complete and c.complete
                and b.data_as_of=b.session_date and c.data_as_of=c.session_date
                and b.computed_at<=s.started_at and c.computed_at>p.published_at
                and c.session_date>=b.session_date and c.read_seq>b.read_seq
                and b.state in ('BULLISH','BEARISH','SIDEWAYS')
                and c.state in ('BULLISH','BEARISH','SIDEWAYS') and c.state<>b.state
                and b.features->>'replayRegimeProvenance' is distinct from 'RECONSTRUCTED_KNOWN_INPUTS'
                and c.features->>'replayRegimeProvenance' is distinct from 'RECONSTRUCTED_KNOWN_INPUTS'
            )
            insert into user_notification
              (user_id,kind,message,link,created_at,
               recommendation_advisory_key,recommendation_advisory_evidence)
            select u.id,'RECOMMENDATION_REGIME_CHANGED',
              left(c.trading_symbol || ' · ' || c.style || ' · ' || c.strategy_id
                || ': recorded NIFTY EOD regime changed from ' || c.baseline_state
                || ' to ' || c.current_state
                || '. Review the setup; no automatic invalidation.',1000),
              '/v2/alerts?recommendation=' || c.id::text,:now,
              'regime-change:'||c.id::text||':'||c.baseline_id::text||':'||c.current_id::text,
              jsonb_build_object('recommendationId',c.id,'revision',c.revision,
                'baselineSnapshotId',c.baseline_id,'baselineState',c.baseline_state,
                'baselineSession',c.baseline_session,'currentSnapshotId',c.current_id,
                'currentState',c.current_state,'currentSession',c.current_session,
                'computedAt',c.computed_at,'methodology',c.methodology_id,
                'methodologyVersion',c.methodology_version,'executionConfirmed',false)
            from candidate c cross join app_user u
            where u.role='OWNER' and u.status='ACTIVE'
            on conflict (user_id,recommendation_advisory_key) do nothing
            """)
        .param("id", id)
        .param("expected", expected)
        .param("now", Timestamp.from(now))
        .update();
  }
}
