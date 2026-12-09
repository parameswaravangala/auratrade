package com.auratrade.intelligence;

import com.auratrade.platform.time.MarketClock;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Research invalidation from a persisted, complete post-publication minute close. */
@Service
class IntradayInvalidationService {
  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final MarketClock clock;

  IntradayInvalidationService(
      JdbcClient jdbc, TransactionTemplate transactions, MarketClock clock) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.clock = clock;
  }

  int reconcile() {
    return reconcile("UPSTOX_LIVE");
  }

  int reconcileReplay() {
    return reconcile("UPSTOX");
  }

  private int reconcile(String source) {
    Instant now = clock.instant();
    List<Long> ids =
        jdbc.sql(
                """
                select h.id from recommendation h
                cross join lateral (
                  select state,valid_until,run_id from recommendation_revision
                  where recommendation_id=h.id order by revision desc limit 1
                ) p
                join intraday_run_window w on w.run_id=p.run_id
                where h.style='INTRADAY' and p.state='PUBLISHED' and p.valid_until>:now
                  and w.candle_source=:source
                order by h.id
                """)
            .param("now", Timestamp.from(now))
            .param("source", source)
            .query(Long.class)
            .list();
    int revised = 0;
    for (long id : ids) {
      if (Boolean.TRUE.equals(transactions.execute(tx -> invalidate(id, now, source)))) revised++;
    }
    return revised;
  }

  private boolean invalidate(long id, Instant now, String source) {
    jdbc.sql("select id from recommendation where id=:id and style='INTRADAY' for update")
        .param("id", id)
        .query(Long.class)
        .single();
    return jdbc.sql(
                """
                with prior as (
                  select * from recommendation_revision
                  where recommendation_id=:id order by revision desc limit 1
                ), observation as (
                  select p.*,w.candle_source,b.ts+interval '1 minute' as close_time,
                         b.close as close_price,b.recorded_at
                  from prior p
                  join intraday_run_window w on w.run_id=p.run_id
                  join strategy_evaluation e on e.run_id=p.run_id
                    and e.instrument_id=p.instrument_id
                  cross join lateral (
                    select c.ts,c.close,q.recorded_at
                    from candle c join candle_quality q on q.instrument_id=c.instrument_id
                      and q.bar_interval=c.bar_interval and q.source=c.source and q.ts=c.ts
                    where :source='UPSTOX_LIVE' and c.instrument_id=p.instrument_id
                      and c.bar_interval='MINUTE_1' and c.source=:source and q.volume_complete
                      and c.ts>=p.published_at and c.ts<:now
                    union all
                    select pin.candle_time,pin.close,pin.observed_at
                    from intraday_evaluation_evidence pin
                    join intraday_run_window replay on replay.run_id=pin.run_id
                    join strategy_run s on s.id=pin.run_id
                    where :source='UPSTOX' and replay.candle_source=:source
                      and replay.membership_date=p.session_date and s.status='COMPLETED'
                      and pin.instrument_id=p.instrument_id and pin.volume_complete
                      and pin.candle_time>=p.published_at and pin.candle_time<:now
                      and s.completed_at<=:now
                  ) b
                  where p.state='PUBLISHED' and p.valid_until>:now and w.candle_source=:source
                    and b.ts>=p.published_at
                    and b.ts+interval '1 minute'<p.valid_until
                    and b.ts+interval '1 minute'<=b.recorded_at and b.recorded_at<=:now
                    and b.close>0 and b.close<(e.trade_plan->>'invalidation')::numeric
                  order by b.ts,b.recorded_at limit 1
                ), evidence as (
                  insert into recommendation_market_evidence
                    (recommendation_id,evaluated_revision,provider,source_event_key,
                     observation_kind,observed_at,received_at,assessed_at,price,
                     source_verified,coverage_complete,decision,reason)
                  select recommendation_id,revision,candle_source,close_time::text,
                         'MINUTE_CLOSE',close_time,recorded_at,:now,close_price,
                         true,true,'INVALIDATED','Completed minute below setup invalidation level'
                  from observation
                  returning id,recommendation_id
                )
                insert into recommendation_revision
                  (recommendation_id,revision,run_id,instrument_id,state,session_date,
                   candle_time,observed_at,published_at,valid_until,change_reason,event_key,
                   rank_in_run,warnings,lifecycle_evidence,market_evidence_id)
                select o.recommendation_id,o.revision+1,o.run_id,o.instrument_id,'INVALIDATED',
                       o.session_date,o.candle_time,o.close_time,:now,o.valid_until,'INVALIDATED',
                       encode(sha256(convert_to('market:'||e.id::text,'UTF8')),'hex'),
                       o.rank_in_run,o.warnings,
                       jsonb_build_object('reason','MINUTE_CLOSE_BELOW_INVALIDATION',
                         'previousRevision',o.revision,'entryTriggerAssessed',false,
                         'historicalReplay',:source='UPSTOX'),e.id
                from observation o join evidence e on e.recommendation_id=o.recommendation_id
                """)
            .param("id", id)
            .param("now", Timestamp.from(now))
            .param("source", source)
            .update()
        == 1;
  }
}
