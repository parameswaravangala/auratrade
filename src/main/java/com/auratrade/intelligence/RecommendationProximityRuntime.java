package com.auratrade.intelligence;

import com.auratrade.marketdata.LiveMarketTick;
import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.marketdata.MarketDataGapRegistry;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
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

/** Indicative price proximity only. No order, fill or lifecycle transition is inferred. */
@Component
@Profile("!simulation")
@ConditionalOnProperty(
    name = {"auratrade.jobs.enabled", "auratrade.intelligence.recommendation-alerts.enabled"},
    havingValue = "true")
final class RecommendationProximityRuntime {
  private static final Logger log = LoggerFactory.getLogger(RecommendationProximityRuntime.class);
  private static final BigDecimal LOWER_BOUND = new BigDecimal("0.995");

  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final LiveQuoteCache quotes;
  private final MarketDataGapRegistry gaps;
  private final TradingCalendar calendar;
  private final Clock clock;

  RecommendationProximityRuntime(
      JdbcClient jdbc,
      TransactionTemplate transactions,
      LiveQuoteCache quotes,
      MarketDataGapRegistry gaps,
      TradingCalendar calendar,
      Clock clock) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.quotes = quotes;
    this.gaps = gaps;
    this.calendar = calendar;
    this.clock = clock;
  }

  private record Active(long id, long instrumentId) {}

  @Scheduled(fixedDelay = 2000)
  void scheduled() {
    try {
      reconcile();
    } catch (RuntimeException failure) {
      log.error("Recommendation proximity monitoring failed", failure);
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
    List<Active> active =
        jdbc.sql(
                """
                select h.id,h.instrument_id from recommendation h
                join instrument_live il on il.id = h.instrument_id
                cross join lateral (
                  select * from recommendation_revision
                  where recommendation_id=h.id order by revision desc limit 1
                ) p
                where p.state='PUBLISHED' and p.valid_until>:now and p.published_at<=:now
                  and exists (
                    select 1 from app_user u where u.role='OWNER' and u.status='ACTIVE'
                      and not exists (
                        select 1 from user_notification n where n.user_id=u.id
                          and n.recommendation_advisory_key=
                            'entry-near:'||h.id::text||':'||p.revision::text))
                order by h.id
                """)
            .param("now", Timestamp.from(now))
            .query((rs, n) -> new Active(rs.getLong(1), rs.getLong(2)))
            .list();
    int delivered = 0;
    var missing = gaps.snapshot();
    for (var item : active) {
      if (missing.contains(item.instrumentId())) continue;
      var tick = quotes.observation(item.instrumentId()).orElse(null);
      if (!fresh(tick, now)) continue;
      Integer count = transactions.execute(tx -> publish(item, tick, session, now));
      if (count != null) delivered += count;
    }
    return delivered;
  }

  static boolean fresh(LiveMarketTick tick, Instant now) {
    return tick != null
        && tick.providerKey().startsWith("NSE_EQ|")
        && !tick.eventTime().isBefore(now.minusSeconds(5))
        && !tick.eventTime().isAfter(tick.receivedAt())
        && !tick.receivedAt().isAfter(now);
  }

  private int publish(Active item, LiveMarketTick tick, LocalDate session, Instant now) {
    jdbc.sql("select id from recommendation where id=:id for update")
        .param("id", item.id())
        .query(Long.class)
        .single();
    if (gaps.snapshot().contains(item.instrumentId())) return 0;
    return jdbc.sql(
            """
            with candidate as (
              select h.id,h.style,h.strategy_id,i.trading_symbol,p.revision,p.published_at,
                case when h.style='INTRADAY' then (e.trade_plan->>'entry')::numeric
                  else (e.trade_plan->'entry'->>'trigger')::numeric end as entry_price
              from recommendation h
              cross join lateral (
                select * from recommendation_revision
                where recommendation_id=h.id order by revision desc limit 1
              ) p
              join strategy_run s on s.id=p.run_id
              join strategy_evaluation e on e.run_id=p.run_id
                and e.instrument_id=p.instrument_id
              join instrument_live i on i.id=h.instrument_id
              left join intraday_run_window w on w.run_id=p.run_id
              where h.id=:id and h.instrument_id=:instrument and p.state='PUBLISHED'
                and p.published_at<=:observed and p.valid_until>:now
                and i.exchange='NSE' and i.segment='EQ'
                and exists (select 1 from instrument_provider_key k
                  where k.instrument_id=h.instrument_id and upper(k.provider)='UPSTOX'
                    and k.provider_key=:key and :session between k.first_seen_on and k.last_seen_on)
                and ((h.style='INTRADAY' and h.signal_session=:session
                      and w.candle_source='UPSTOX_LIVE')
                  or (h.style='SWING' and h.signal_session<:session
                      and lower(s.provider)='upstox'
                      and e.trade_plan->'entry'->>'type'='BUY_STOP'))
            )
            insert into user_notification
              (user_id,kind,message,link,created_at,
               recommendation_advisory_key,recommendation_advisory_evidence)
            select u.id,'RECOMMENDATION_ENTRY_NEAR',
              left(c.trading_symbol || ' · ' || c.style || ' · ' || c.strategy_id
                || ': sampled price ' || cast(:price as text)
                || ' is approaching entry ' || c.entry_price::text
                || '. Indicative only; entry not confirmed.',1000),
              '/v2/alerts?recommendation=' || c.id::text,:now,
              'entry-near:'||c.id::text||':'||c.revision::text,
              jsonb_build_object('recommendationId',c.id,'revision',c.revision,
                'observedAt',cast(:observed as timestamptz),'receivedAt',cast(:received as timestamptz),
                'providerKey',cast(:key as text),'price',cast(:price as numeric),
                'entry',c.entry_price,'lowerBoundRatio',cast(:lower as numeric),
                'sampledObservation',true,'executionConfirmed',false)
            from candidate c cross join app_user u
            where u.role='OWNER' and u.status='ACTIVE'
              and :price<c.entry_price and :price>=c.entry_price*:lower
            on conflict (user_id,recommendation_advisory_key) do nothing
            """)
        .param("id", item.id())
        .param("instrument", item.instrumentId())
        .param("key", tick.providerKey())
        .param("session", session)
        .param("now", Timestamp.from(now))
        .param("observed", Timestamp.from(tick.eventTime()))
        .param("received", Timestamp.from(tick.receivedAt()))
        .param("price", BigDecimal.valueOf(tick.lastPrice()))
        .param("lower", LOWER_BOUND)
        .update();
  }
}
