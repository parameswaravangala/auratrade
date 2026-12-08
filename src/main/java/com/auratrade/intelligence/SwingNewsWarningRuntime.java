package com.auratrade.intelligence;

import com.auratrade.context.NewsEventContextProvider;
import com.auratrade.marketdata.RecordedMarketReactionReader;
import com.auratrade.news.MarketReactionBenchmark;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Swing news advisories reuse the recorded-event and benchmark research policies. */
@Component
@Profile("!simulation")
@ConditionalOnProperty(
    name = {"auratrade.jobs.enabled", "auratrade.intelligence.recommendation-alerts.enabled"},
    havingValue = "true")
final class SwingNewsWarningRuntime {
  private static final Logger log = LoggerFactory.getLogger(SwingNewsWarningRuntime.class);
  private static final Duration HORIZON = Duration.ofHours(1);
  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final NewsEventContextProvider news;
  private final ObjectMapper json;
  private final Clock clock;

  SwingNewsWarningRuntime(
      JdbcClient jdbc,
      TransactionTemplate transactions,
      NewsEventContextProvider news,
      ObjectMapper json,
      Clock clock) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.news = news;
    this.json = json;
    this.clock = clock;
  }

  private record Active(long id, int revision, String isin, Instant publishedAt) {}

  @Scheduled(fixedDelay = 30000)
  void scheduled() {
    try {
      reconcile();
    } catch (RuntimeException failure) {
      log.error("Swing news advisory reconciliation failed", failure);
    }
  }

  int reconcile() {
    Instant now = clock.instant();
    var active =
        jdbc.sql(
                """
                select h.id,p.revision,i.isin,p.published_at from recommendation h
                cross join lateral (
                  select * from recommendation_revision
                  where recommendation_id=h.id order by revision desc limit 1
                ) p
                join instrument i on i.id=h.instrument_id
                join strategy_run s on s.id=p.run_id
                where h.style='SWING' and p.state='PUBLISHED'
                  and p.published_at<=:now and p.valid_until>:now
                  and i.exchange='NSE' and i.segment='EQ' and i.isin is not null
                  and upper(s.provider)='UPSTOX'
                order by h.id
                """)
            .param("now", Timestamp.from(now))
            .query((rs, n) ->
                new Active(
                    rs.getLong(1),
                    rs.getInt(2),
                    rs.getString(3),
                    rs.getTimestamp(4).toInstant()))
            .list();
    int delivered = 0;
    for (var setup : active) {
      try {
        var context = news.asOf("NSE:" + setup.isin(), now);
        var bounded = IntradayRunRecorder.boundedNews(now, context.evidence());
        var events = IntradayRunRecorder.materialEvents(bounded, json);
        if (events.isEmpty()) continue;
        var samples =
            RecordedMarketReactionReader.read(
                    jdbc, setup.isin(), now.minus(Duration.ofHours(25)), now, "UPSTOX_LIVE")
                .stream()
                .map(s ->
                    new MarketReactionBenchmark.Sample(
                        s.observedAt(), s.securityPrice(), s.benchmarkPrice()))
                .toList();
        for (var event : events) {
          var assessment =
              MarketReactionBenchmark.evaluateAsOf(
                  UUID.fromString(event.recordId()),
                  event.availableAt(),
                  now,
                  HORIZON,
                  BigDecimal.valueOf(100),
                  samples);
          if (!qualifies(assessment.reaction(), setup.publishedAt(), now)) continue;
          Integer count = transactions.execute(tx -> publish(setup, event, assessment, now));
          if (count != null) delivered += count;
        }
      } catch (RuntimeException failure) {
        log.warn("Swing news assessment failed for recommendation {}", setup.id(), failure);
      }
    }
    return delivered;
  }

  static boolean qualifies(MarketReactionBenchmark.Result reaction, Instant published, Instant now) {
    return reaction.outcome() == MarketReactionBenchmark.Outcome.MATERIAL_MOVE
        && reaction.abnormalMoveBps().signum() < 0
        && reaction.marketReactionAt().isAfter(published)
        && !reaction.marketReactionAt().isAfter(now);
  }

  private int publish(
      Active setup,
      IntradayRunRecorder.MaterialEvent event,
      MarketReactionBenchmark.AsOfResult assessment,
      Instant now) {
    jdbc.sql("select id from recommendation where id=:id for update")
        .param("id", setup.id())
        .query(Long.class)
        .single();
    return jdbc.sql(
            """
            insert into user_notification
              (user_id,kind,message,link,created_at,
               recommendation_advisory_key,recommendation_advisory_evidence)
            select u.id,'RECOMMENDATION_NEWS_RISK',
              left(i.trading_symbol || ' · SWING · ' || h.strategy_id
                || ': negative benchmark-adjusted move associated with material news ('
                || round(cast(:move as numeric),2)::text
                || ' bps). Research review only; causation and invalidation not established.',1000),
              '/v2/alerts?recommendation=' || h.id::text,:now,
              'news-risk:'||h.id::text||':'||cast(:trace as text),
              jsonb_build_object('recommendationId',h.id,'revision',p.revision,
                'runId',p.run_id,'decisionAt',cast(:now as timestamptz),
                'materialEvent',cast(:event as jsonb),'assessment',cast(:assessment as jsonb),
                'traceId',cast(:trace as text),'executionConfirmed',false)
            from recommendation h
            cross join lateral (
              select * from recommendation_revision
              where recommendation_id=h.id order by revision desc limit 1
            ) p
            join instrument i on i.id=h.instrument_id
            cross join app_user u
            where h.id=:id and h.style='SWING' and p.state='PUBLISHED'
              and p.revision=:revision and p.valid_until>:now
              and p.published_at<:reactionAt and :reactionAt<=:now
              and u.role='OWNER' and u.status='ACTIVE'
            on conflict (user_id,recommendation_advisory_key) do nothing
            """)
        .param("id", setup.id())
        .param("revision", setup.revision())
        .param("move", assessment.reaction().abnormalMoveBps())
        .param("reactionAt", Timestamp.from(assessment.reaction().marketReactionAt()))
        .param("trace", event.recordId())
        .param("event", json.writeValueAsString(event))
        .param("assessment", json.writeValueAsString(assessment))
        .param("now", Timestamp.from(now))
        .update();
  }
}
