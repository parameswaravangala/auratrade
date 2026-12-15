package com.auratrade.intelligence;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Observed negative event-associated reactions are advisories, not approved trade decisions. */
@Component
@Profile("!simulation")
@ConditionalOnProperty(
    name = {"auratrade.jobs.enabled", "auratrade.intelligence.recommendation-alerts.enabled"},
    havingValue = "true")
final class RecommendationNewsWarningRuntime {
  private static final Logger log = LoggerFactory.getLogger(RecommendationNewsWarningRuntime.class);
  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final Clock clock;

  RecommendationNewsWarningRuntime(JdbcClient jdbc, TransactionTemplate transactions, Clock clock) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.clock = clock;
  }

  @Scheduled(fixedDelay = 5000)
  void scheduled() {
    try {
      reconcile();
    } catch (RuntimeException failure) {
      log.error("Recommendation news advisory reconciliation failed", failure);
    }
  }

  int reconcile() {
    Instant now = clock.instant();
    var active =
        jdbc.sql(
                """
                select h.id from recommendation h
                cross join lateral (
                  select * from recommendation_revision
                  where recommendation_id=h.id order by revision desc limit 1
                ) p
                join intraday_run_window w on w.run_id=p.run_id
                where h.style='INTRADAY' and p.state='PUBLISHED'
                  and p.published_at<=:now and p.valid_until>:now
                  and w.candle_source='UPSTOX_LIVE'
                order by h.id
                """)
            .param("now", Timestamp.from(now))
            .query(Long.class)
            .list();
    int delivered = 0;
    for (long id : active) {
      Integer count = transactions.execute(tx -> publish(id, now));
      if (count != null) delivered += count;
    }
    return delivered;
  }

  private int publish(long id, Instant now) {
    jdbc.sql("select id from recommendation where id=:id for update")
        .param("id", id)
        .query(Long.class)
        .single();
    return jdbc.sql(
            """
            with candidate as (
              select distinct on (review->>'traceId')
                h.id,h.strategy_id,i.trading_symbol,p.revision,
                s.id as run_id,w.window_end,review->>'traceId' as trace_id,
                reaction->'reaction' as reaction
              from recommendation h
              cross join lateral (
                select * from recommendation_revision
                where recommendation_id=h.id order by revision desc limit 1
              ) p
              join intraday_run_window origin on origin.run_id=p.run_id
              join instrument_live i on i.id=h.instrument_id
              join intraday_run_window w on w.membership_date=h.signal_session
                and w.candle_source='UPSTOX_LIVE'
                and w.window_end>p.published_at and w.window_end<p.valid_until
                and w.window_end<=:now
              join strategy_run s on s.id=w.run_id and s.strategy_id=h.strategy_id
                and s.strategy_version=h.strategy_version and s.status='COMPLETED'
                and s.completed_at<=:now
              join intraday_evaluation_evidence e on e.run_id=s.id
                and e.instrument_id=h.instrument_id and e.volume_complete
              cross join lateral jsonb_array_elements(
                coalesce(e.evidence->'impactReviews','[]'::jsonb)) review
              cross join lateral jsonb_array_elements(
                coalesce(e.evidence->'candidateNews'->'reactions','[]'::jsonb)) reaction
              where h.id=:id and h.style='INTRADAY' and p.state='PUBLISHED'
                and p.valid_until>:now and origin.candle_source='UPSTOX_LIVE'
                and review->>'recommendationId'=h.id::text
                and review->>'revision'=p.revision::text
                and review->>'direction'='NEGATIVE'
                and review->>'traceId'=reaction->'reaction'->>'traceId'
                and reaction->'reaction'->>'outcome'='MATERIAL_MOVE'
                and (reaction->'reaction'->>'abnormalMoveBps')::numeric<0
                and (reaction->'reaction'->>'marketReactionAt')::timestamptz>p.published_at
                and (reaction->'reaction'->>'marketReactionAt')::timestamptz<=w.window_end
              order by review->>'traceId',w.window_end,s.id
            )
            insert into user_notification
              (user_id,kind,message,link,created_at,
               recommendation_advisory_key,recommendation_advisory_evidence)
            select u.id,'RECOMMENDATION_NEWS_RISK',
              left(c.trading_symbol || ' · ' || c.strategy_id
                || ': negative benchmark-adjusted move associated with material news ('
                || round((c.reaction->>'abnormalMoveBps')::numeric,2)::text
                || ' bps). Research review only; causation and invalidation not established.',1000),
              '/v2/alerts?recommendation=' || c.id::text,:now,
              'news-risk:'||c.id::text||':'||c.trace_id,
              jsonb_build_object('recommendationId',c.id,'revision',c.revision,
                'runId',c.run_id,'decisionAt',c.window_end,'reaction',c.reaction,
                'traceId',c.trace_id,'executionConfirmed',false)
            from candidate c cross join app_user u
            where u.role='OWNER' and u.status='ACTIVE'
            on conflict (user_id,recommendation_advisory_key) do nothing
            """)
        .param("id", id)
        .param("now", Timestamp.from(now))
        .update();
  }
}
