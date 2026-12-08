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
    Instant now = clock.instant();
    List<Long> ids =
        jdbc.sql(
                """
                select h.id from recommendation h
                cross join lateral (
                  select state,valid_until from recommendation_revision
                  where recommendation_id=h.id order by revision desc limit 1
                ) p
                where h.style='INTRADAY' and p.state='PUBLISHED' and p.valid_until>:now
                order by h.id limit 100
                """)
            .param("now", Timestamp.from(now))
            .query(Long.class)
            .list();
    int revised = 0;
    for (long id : ids) {
      if (Boolean.TRUE.equals(transactions.execute(tx -> invalidate(id, now)))) revised++;
    }
    return revised;
  }

  private boolean invalidate(long id, Instant now) {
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
                  select p.*,w.candle_source,c.ts+interval '1 minute' as close_time,
                         c.close as close_price,q.recorded_at
                  from prior p
                  join intraday_run_window w on w.run_id=p.run_id
                  join strategy_evaluation e on e.run_id=p.run_id
                    and e.instrument_id=p.instrument_id
                  join candle c on c.instrument_id=p.instrument_id
                    and c.bar_interval='MINUTE_1' and c.source=w.candle_source
                  join candle_quality q on q.instrument_id=c.instrument_id
                    and q.bar_interval=c.bar_interval and q.source=c.source and q.ts=c.ts
                  where p.state='PUBLISHED' and p.valid_until>:now
                    and c.ts>=p.published_at
                    and c.ts+interval '1 minute'<p.valid_until
                    and c.ts+interval '1 minute'<=q.recorded_at and q.recorded_at<=:now
                    and q.volume_complete and c.close>0
                    and c.close<(e.trade_plan->>'invalidation')::numeric
                  order by c.ts limit 1
                ), evidence as (
                  insert into recommendation_market_evidence
                    (recommendation_id,evaluated_revision,provider,source_event_key,
                     observation_kind,observed_at,received_at,assessed_at,price,
                     source_verified,coverage_complete,decision,reason)
                  select recommendation_id,revision,candle_source,close_time::text,
                         'MINUTE_CLOSE',close_time,recorded_at,:now,close_price,
                         true,true,'INVALIDATED','Completed live minute below setup invalidation level'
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
                         'previousRevision',o.revision,'entryTriggerAssessed',false),e.id
                from observation o join evidence e on e.recommendation_id=o.recommendation_id
                """)
            .param("id", id)
            .param("now", Timestamp.from(now))
            .update()
        == 1;
  }
}
