package com.auratrade.intelligence;

import org.springframework.jdbc.core.simple.JdbcClient;

/** At-least-once transport, exactly one inbox item per active owner and committed revision. */
final class RecommendationInboxSink implements RecommendationEventDispatcher.Sink {
  private final JdbcClient jdbc;

  RecommendationInboxSink(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void publish(long recommendationId, int revision) {
    long recipients =
        jdbc.sql(
                """
                with event as (
                  select o.id,r.published_at,r.state,r.change_reason,r.warnings,
                         h.style,h.strategy_id,i.trading_symbol
                  from recommendation_outbox o
                  join recommendation_revision r on r.recommendation_id=o.recommendation_id
                    and r.revision=o.revision
                  join recommendation h on h.id=r.recommendation_id
                  join instrument_live i on i.id=h.instrument_id
                  where o.recommendation_id=:id and o.revision=:revision
                ), recipients as (
                  select id from app_user where role='OWNER' and status='ACTIVE'
                ), delivered as (
                  insert into user_notification
                    (user_id,kind,message,link,created_at,recommendation_event_id,recommendation_delivered_at)
                  select u.id,'RECOMMENDATION_REVISED',
                    left(e.trading_symbol || ' · ' || e.style || ' · ' || e.strategy_id
                      || ': ' || replace(e.state,'_',' ') || ' ('
                      || replace(e.change_reason,'_',' ') || ')'
                      || case when jsonb_array_length(e.warnings)>0
                         then ' · Warnings: ' || array_to_string(
                           array(select jsonb_array_elements_text(e.warnings)), ', ')
                         else '' end,1000),
                    '/v2/alerts?recommendation=' || cast(:id as text),
                    e.published_at,e.id,clock_timestamp()
                  from event e cross join recipients u
                  on conflict (user_id,recommendation_event_id) do nothing
                  returning id
                )
                select count(*) from event cross join recipients
                """)
            .param("id", recommendationId)
            .param("revision", revision)
            .query(Long.class)
            .single();
    if (recipients == 0) {
      throw new IllegalStateException("Recommendation event or active owner unavailable");
    }
  }
}
