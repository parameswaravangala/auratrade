package com.auratrade.intelligence;

import com.auratrade.platform.time.MarketClock;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Explicit research publication from a fresh, fully covered stored intraday run. */
@Service
class IntradayRecommendationPublisher {
  private static final String ELIGIBLE =
      """
      with ranked as (
        select s.id as run_id,s.strategy_id,s.strategy_version,s.session_date,
               e.instrument_id,e.trade_plan,w.window_start,p.observed_at,
               g.id as regime_id,g.state as regime_state,g.session_date as regime_session,
               g.features->>'replayRegimeProvenance' as regime_provenance,
               p.evidence->'candidateNews' as candidate_news,
               row_number() over(order by e.score desc,e.symbol,e.instrument_id) as rank
        from strategy_run s
        join intraday_run_window w on w.run_id=s.id
        join strategy_evaluation e on e.run_id=s.id
        join intraday_evaluation_evidence p
          on p.run_id=e.run_id and p.instrument_id=e.instrument_id
        join regime_snapshot g on s.regime_snapshot_ids @> jsonb_build_array(g.id)
        where g.methodology_id='nifty-trend' and g.methodology_version='1.0.0'
          and g.complete and g.computed_at<=s.started_at and g.session_date<s.session_date
          and (g.state='BULLISH' or
               (g.state='SIDEWAYS' and s.strategy_id='vwap-reclaim'))
          and s.id=:run and s.status='COMPLETED' and s.coverage_pct=100
          and s.universe_count=500 and s.covered_count=500
          and s.completed_at<=:now and w.window_end<=:now
          and w.window_end+interval '2 minutes'>=:now
          and e.evaluation_status='PASSED'
      ), eligible as (
        select * from ranked where rank<=5
          and (trade_plan->>'validUntil')::timestamptz>:now
      )
      """;

  private final JdbcClient jdbc;
  private final MarketClock clock;

  IntradayRecommendationPublisher(JdbcClient jdbc, MarketClock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  record Published(long recommendationId, long instrumentId, int rank) {}

  @Transactional
  public List<Published> publish(long runId) {
    Instant now = clock.instant();
    var published =
        jdbc.sql(
                ELIGIBLE
                    + """
                    , headers as (
                      insert into recommendation
                        (strategy_id,strategy_version,instrument_id,style,signal_session,
                         signal_type,setup_key,first_published_at)
                      select strategy_id,strategy_version,instrument_id,'INTRADAY',session_date,
                             trade_plan->>'signalType',
                             (trade_plan->>'signalType')||':'||session_date::text,:now
                      from eligible
                      on conflict (strategy_id,strategy_version,instrument_id,setup_key) do nothing
                      returning id,instrument_id
                    )
                    insert into recommendation_revision
                      (recommendation_id,revision,run_id,instrument_id,state,session_date,
                       candle_time,observed_at,published_at,valid_until,change_reason,event_key,
                       rank_in_run,warnings,lifecycle_evidence)
                    select h.id,1,e.run_id,e.instrument_id,'PUBLISHED',e.session_date,
                           e.window_start,e.observed_at,:now,
                           (e.trade_plan->>'validUntil')::timestamptz,'NEW',
                           encode(sha256(convert_to(e.run_id::text||':'||e.instrument_id::text,'UTF8')),'hex'),
                           e.rank::int,'["UNCALIBRATED","PRIOR_EOD_REGIME"]'::jsonb ||
                             case when e.regime_provenance='RECONSTRUCTED_KNOWN_INPUTS'
                               then '["RECONSTRUCTED_REGIME"]'::jsonb else '[]'::jsonb end ||
                             case coalesce(e.candidate_news->>'availability','UNAVAILABLE')
                               when 'AVAILABLE' then '[]'::jsonb
                               when 'PARTIAL' then '["NEWS_CONTEXT_PARTIAL"]'::jsonb
                               when 'STALE' then '["NEWS_CONTEXT_STALE"]'::jsonb
                               else '["NEWS_CONTEXT_UNAVAILABLE"]'::jsonb end,
                           jsonb_build_object('source','INTRADAY_WINDOW','researchOnly',true,
                             'regimeSnapshotId',e.regime_id,'regimeState',e.regime_state,
                             'regimeSession',e.regime_session,'regimePolicy','PRIOR_EOD_LONG_GATE_V1',
                             'regimeProvenance',coalesce(e.regime_provenance,'RECORDED'),
                             'newsContextAvailability',coalesce(e.candidate_news->>'availability','UNAVAILABLE'),
                             'newsDecisionAt',e.candidate_news->>'decisionAt')
                    from headers h join eligible e on e.instrument_id=h.instrument_id
                    returning recommendation_id,instrument_id,rank_in_run
                    """)
            .param("run", runId)
            .param("now", Timestamp.from(now))
            .query((rs, n) -> new Published(rs.getLong(1), rs.getLong(2), rs.getInt(3)))
            .list();
    var result = new java.util.ArrayList<>(published);
    result.addAll(revise(runId, now));
    return List.copyOf(result);
  }

  private List<Published> revise(long runId, Instant now) {
    // Serialize writers in identity order; the next statement observes the locked latest revision.
    jdbc.sql(
            ELIGIBLE
                + """
                select h.id from eligible e
                join recommendation h on h.strategy_id=e.strategy_id
                  and h.strategy_version=e.strategy_version and h.instrument_id=e.instrument_id
                  and h.style='INTRADAY' and h.signal_session=e.session_date
                  and h.signal_type=e.trade_plan->>'signalType'
                join intraday_run_window w on w.run_id=e.run_id
                where w.candle_source='UPSTOX_LIVE'
                order by h.id for update of h
                """)
        .param("run", runId)
        .param("now", Timestamp.from(now))
        .query(Long.class)
        .list();
    return jdbc.sql(
            ELIGIBLE
                + """
                , changes as (
                  select h.id as recommendation_id,p.revision,p.valid_until,
                         e.*,p.warnings as prior_warnings
                  from eligible e
                  join intraday_run_window w on w.run_id=e.run_id
                  join recommendation h on h.strategy_id=e.strategy_id
                    and h.strategy_version=e.strategy_version and h.instrument_id=e.instrument_id
                    and h.style='INTRADAY' and h.signal_session=e.session_date
                    and h.signal_type=e.trade_plan->>'signalType'
                  cross join lateral (
                    select * from recommendation_revision where recommendation_id=h.id
                    order by revision desc limit 1
                  ) p
                  join intraday_run_window prior_window on prior_window.run_id=p.run_id
                  join strategy_evaluation prior_eval on prior_eval.run_id=p.run_id
                    and prior_eval.instrument_id=p.instrument_id
                  where w.candle_source='UPSTOX_LIVE'
                    and prior_window.candle_source=w.candle_source
                    and p.state='PUBLISHED' and p.run_id<e.run_id
                    and e.window_start>p.candle_time
                    and p.valid_until>:now and p.valid_until<=(e.trade_plan->>'validUntil')::timestamptz
                    and :now>=p.published_at+interval '5 minutes'
                    and e.observed_at>=p.observed_at+interval '5 minutes'
                    and e.regime_provenance is distinct from 'RECONSTRUCTED_KNOWN_INPUTS'
                    and intraday_material_plan_change(prior_eval.trade_plan,e.trade_plan)
                )
                insert into recommendation_revision
                  (recommendation_id,revision,run_id,instrument_id,state,session_date,
                   candle_time,observed_at,published_at,valid_until,change_reason,event_key,
                   rank_in_run,warnings,lifecycle_evidence)
                select c.recommendation_id,c.revision+1,c.run_id,c.instrument_id,'PUBLISHED',
                       c.session_date,c.window_start,c.observed_at,:now,c.valid_until,'MATERIAL_CHANGE',
                       encode(sha256(convert_to(c.run_id::text||':'||c.instrument_id::text,'UTF8')),'hex'),
                       c.rank::int,
                       (select jsonb_agg(distinct warning) from jsonb_array_elements_text(
                         (c.prior_warnings - array['NEWS_CONTEXT_PARTIAL','NEWS_CONTEXT_STALE',
                           'NEWS_CONTEXT_UNAVAILABLE']) || '["UNCALIBRATED","PRIOR_EOD_REGIME"]'::jsonb ||
                         case coalesce(c.candidate_news->>'availability','UNAVAILABLE')
                           when 'AVAILABLE' then '[]'::jsonb
                           when 'PARTIAL' then '["NEWS_CONTEXT_PARTIAL"]'::jsonb
                           when 'STALE' then '["NEWS_CONTEXT_STALE"]'::jsonb
                           else '["NEWS_CONTEXT_UNAVAILABLE"]'::jsonb end) warning),
                       jsonb_build_object('source','INTRADAY_WINDOW','researchOnly',true,
                         'previousRevision',c.revision,'regimeSnapshotId',c.regime_id,
                         'regimeState',c.regime_state,'regimeSession',c.regime_session,
                         'regimePolicy','PRIOR_EOD_LONG_GATE_V1',
                         'regimeProvenance',coalesce(c.regime_provenance,'RECORDED'),
                         'newsContextAvailability',coalesce(c.candidate_news->>'availability','UNAVAILABLE'),
                         'newsDecisionAt',c.candidate_news->>'decisionAt',
                         'revisionPolicy','LIVE_MATERIAL_5MIN_NON_WIDENING_V1')
                from changes c
                returning recommendation_id,instrument_id,rank_in_run
                """)
        .param("run", runId)
        .param("now", Timestamp.from(now))
        .query((rs, n) -> new Published(rs.getLong(1), rs.getLong(2), rs.getInt(3)))
        .list();
  }
}
