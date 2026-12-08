package com.auratrade.intelligence;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Internal research-only writer for pinned market evidence. Not exposed to feeds or HTTP. */
final class RecommendationMarketEvidenceWriter {
  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final Clock clock;

  RecommendationMarketEvidenceWriter(
      JdbcClient jdbc, TransactionTemplate transactions, Clock clock) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * Append a transition from an already assessed, persisted observation. The observation producer
   * remains responsible for source verification and plan evaluation. No order is created.
   */
  boolean append(long recommendationId, long evidenceId) {
    Instant now = clock.instant();
    return Boolean.TRUE.equals(
        transactions.execute(tx -> appendLocked(recommendationId, evidenceId, now)));
  }

  private boolean appendLocked(long recommendationId, long evidenceId, Instant now) {
    jdbc.sql("select id from recommendation where id=:id and style='SWING' for update")
        .param("id", recommendationId)
        .query(Long.class)
        .single();
    return jdbc.sql(
                """
                with prior as (
                  select * from recommendation_revision
                  where recommendation_id=:id order by revision desc limit 1
                )
                insert into recommendation_revision
                  (recommendation_id,revision,run_id,instrument_id,state,session_date,
                   observed_at,published_at,valid_until,change_reason,event_key,rank_in_run,
                   warnings,lifecycle_evidence,market_evidence_id)
                select p.recommendation_id,p.revision+1,p.run_id,p.instrument_id,e.decision,
                       p.session_date,e.observed_at,:now,p.valid_until,e.decision,
                       encode(sha256(convert_to('market:' || e.id::text,'UTF8')),'hex'),
                       p.rank_in_run,case when e.decision='STALE' and e.observation_kind='FEED_GAP'
                         and not (p.warnings @> '["MARKET_DATA_GAP"]'::jsonb)
                         then p.warnings || '["MARKET_DATA_GAP"]'::jsonb
                         when e.decision='TRIGGERED' and e.observation_kind='SESSION_OPEN'
                           and e.source_event_key like 'confirmed-session-open:%'
                         then p.warnings || '["DELAYED_OPEN_CONFIRMATION"]'::jsonb
                         else p.warnings end,
                       jsonb_build_object('reason',e.reason,'previousRevision',p.revision),e.id
                from prior p join recommendation_market_evidence e
                  on e.recommendation_id=p.recommendation_id and e.evaluated_revision=p.revision
                where e.id=:evidence and p.state='PUBLISHED'
                  and e.decision in ('TRIGGERED','INVALIDATED','STALE')
                  and e.assessed_at <= :now and e.observed_at >= p.published_at
                  and p.valid_until > :now
                """)
            .param("id", recommendationId)
            .param("evidence", evidenceId)
            .param("now", Timestamp.from(now))
            .update()
        == 1;
  }
}
