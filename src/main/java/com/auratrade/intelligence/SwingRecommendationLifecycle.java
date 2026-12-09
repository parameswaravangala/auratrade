package com.auratrade.intelligence;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Bounded research lifecycle reconciliation. Not registered as a scheduled job. */
final class SwingRecommendationLifecycle {
  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final Clock clock;

  SwingRecommendationLifecycle(JdbcClient jdbc, TransactionTemplate transactions, Clock clock) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.clock = clock;
  }

  record BatchResult(int examined, int revised) {}

  /** Expiry is a validity decision, not an assertion that an entry never traded. */
  BatchResult reconcile(int limit) {
    if (limit < 1 || limit > 500) {
      throw new IllegalArgumentException("batch limit must be 1..500");
    }
    Instant now = clock.instant();
    List<Long> ids =
        jdbc.sql(
                """
                select h.id from recommendation h
                cross join lateral (
                  select * from recommendation_revision
                  where recommendation_id=h.id order by revision desc limit 1
                ) p
                where h.style='SWING' and p.state='PUBLISHED' and (
                  p.valid_until <= :now or exists (
                    select 1 from strategy_run r
                    join strategy_evaluation e on e.run_id=r.id and e.instrument_id=h.instrument_id
                    where r.strategy_id=h.strategy_id and r.strategy_version=h.strategy_version
                      and r.session_date >= p.session_date and r.id > p.run_id
                      and r.completed_at <= :now and r.status='COMPLETED'
                      and e.evaluation_status='FAILED'
                      and not exists (
                        select 1 from strategy_run newer
                        where newer.strategy_id=r.strategy_id
                          and newer.strategy_version=r.strategy_version
                          and (newer.session_date > r.session_date or
                            (newer.session_date=r.session_date and newer.id > r.id))
                          and newer.completed_at <= :now
                      )
                  )
                )
                order by p.valid_until,h.id limit :limit
                """)
            .param("now", Timestamp.from(now))
            .param("limit", limit)
            .query(Long.class)
            .list();
    int revised = 0;
    for (long id : ids) {
      if (Boolean.TRUE.equals(transactions.execute(tx -> reconcileOne(id, now)))) {
        revised++;
      }
    }
    return new BatchResult(ids.size(), revised);
  }

  private boolean reconcileOne(long id, Instant now) {
    jdbc.sql("select id from recommendation where id=:id for update")
        .param("id", id)
        .query(Long.class)
        .single();
    // Re-read the current revision under the identity lock. Expiry takes precedence;
    // a failed or incomplete evaluation is not evidence of price-based invalidation.
    return jdbc.sql(
                """
                with prior as (
                  select * from recommendation_revision
                  where recommendation_id=:id order by revision desc limit 1
                ), newest as (
                  select r.id,r.session_date,r.completed_at,r.status,e.evaluation_status
                  from recommendation h join strategy_run r
                    on r.strategy_id=h.strategy_id and r.strategy_version=h.strategy_version
                  left join strategy_evaluation e
                    on e.run_id=r.id and e.instrument_id=h.instrument_id
                  where h.id=:id and h.style='SWING' and r.completed_at <= :now
                  order by r.session_date desc,r.id desc limit 1
                ), decision as (
                  select p.*,
                    case when p.valid_until <= :now then 'EXPIRED'
                         when n.status='COMPLETED' and n.evaluation_status='FAILED'
                           and n.id > p.run_id and n.session_date >= p.session_date
                           and n.completed_at >= p.observed_at then 'WITHDRAWN' end as next_state,
                    n.id as next_run,n.session_date as next_session
                  from prior p left join newest n on true
                  where p.state='PUBLISHED' and p.published_at <= :now
                )
                insert into recommendation_revision
                  (recommendation_id,revision,run_id,instrument_id,state,session_date,
                   observed_at,published_at,valid_until,change_reason,event_key,rank_in_run,
                   warnings,lifecycle_evidence)
                select recommendation_id,revision+1,
                       case when next_state='WITHDRAWN' then next_run else run_id end,
                       instrument_id,next_state,
                       case when next_state='WITHDRAWN' then next_session else session_date end,
                       :now,:now,valid_until,next_state,
                       encode(sha256(convert_to(recommendation_id::text || ':' ||
                         revision::text || ':' || next_state,'UTF8')),'hex'),
                       rank_in_run,warnings,
                       jsonb_build_object('reason',case when next_state='EXPIRED'
                         then 'ENTRY_VALIDITY_ELAPSED_TRIGGER_NOT_ASSESSED'
                         else 'NEWER_COMPLETED_EVALUATION_FAILED' end,
                         'previousRevision',revision,'previousRunId',run_id)
                from decision where next_state is not null
                """)
            .param("id", id)
            .param("now", Timestamp.from(now))
            .update()
        == 1;
  }
}
