package com.auratrade.intelligence;

import com.auratrade.platform.time.MarketClock;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Reconciles elapsed research validity without asserting a missed or executed trade. */
@Service
class IntradayExpiryService {
  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final MarketClock clock;

  IntradayExpiryService(JdbcClient jdbc, TransactionTemplate transactions, MarketClock clock) {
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
                where h.style='INTRADAY' and p.state='PUBLISHED' and p.valid_until<=:now
                order by p.valid_until,h.id limit 100
                """)
            .param("now", Timestamp.from(now))
            .query(Long.class)
            .list();
    int expired = 0;
    for (long id : ids) {
      if (Boolean.TRUE.equals(transactions.execute(tx -> expire(id, now)))) expired++;
    }
    return expired;
  }

  private boolean expire(long id, Instant now) {
    jdbc.sql("select id from recommendation where id=:id and style='INTRADAY' for update")
        .param("id", id)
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
                   candle_time,observed_at,published_at,valid_until,change_reason,event_key,
                   rank_in_run,warnings,lifecycle_evidence)
                select recommendation_id,revision+1,run_id,instrument_id,'EXPIRED',
                       session_date,candle_time,:now,:now,valid_until,'EXPIRED',
                       encode(sha256(convert_to(recommendation_id::text||':'||
                         revision::text||':EXPIRED','UTF8')),'hex'),
                       rank_in_run,warnings,
                       jsonb_build_object('reason','ENTRY_VALIDITY_ELAPSED_TRIGGER_NOT_ASSESSED',
                         'previousRevision',revision,'previousRunId',run_id)
                from prior where state='PUBLISHED' and valid_until<=:now
                """)
            .param("id", id)
            .param("now", Timestamp.from(now))
            .update()
        == 1;
  }
}
