package com.auratrade.intelligence;

import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.marketdata.MarketDataGapRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Sampled research observations, not a complete tick history or execution confirmation. */
@Service
class IntradayQuoteLifecycle {
  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final LiveQuoteCache quotes;
  private final MarketDataGapRegistry gaps;
  private final Clock clock;

  IntradayQuoteLifecycle(
      JdbcClient jdbc,
      TransactionTemplate transactions,
      LiveQuoteCache quotes,
      MarketDataGapRegistry gaps,
      Clock clock) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.quotes = quotes;
    this.gaps = gaps;
    this.clock = clock;
  }

  private record Active(long id, long instrumentId, Instant publishedAt) {}

  int reconcile() {
    Instant now = clock.instant();
    List<Active> active =
        jdbc.sql(
                """
                select h.id,h.instrument_id,p.published_at from recommendation h
                cross join lateral (
                  select state,valid_until,published_at from recommendation_revision
                  where recommendation_id=h.id order by revision desc limit 1
                ) p
                where h.style='INTRADAY' and p.state='PUBLISHED' and p.valid_until>:now
                order by h.id limit 100
                """)
            .param("now", Timestamp.from(now))
            .query(
                (rs, n) -> new Active(rs.getLong(1), rs.getLong(2), rs.getTimestamp(3).toInstant()))
            .list();
    int revised = 0;
    var missing = gaps.snapshot();
    for (var item : active) {
      var tick = quotes.observation(item.instrumentId()).orElse(null);
      boolean gap = missing.contains(item.instrumentId());
      boolean stale =
          now.isAfter(item.publishedAt().plusSeconds(30))
              && (gap || tick == null || tick.eventTime().isBefore(now.minusSeconds(30)));
      if (stale) {
        if (Boolean.TRUE.equals(
            transactions.execute(tx -> append(item.id(), now, now, now, null, null, true))))
          revised++;
      } else if (!gap
          && tick != null
          && !tick.eventTime().isBefore(item.publishedAt())
          && !tick.eventTime().isBefore(now.minusSeconds(5))
          && !tick.eventTime().isAfter(tick.receivedAt())
          && !tick.receivedAt().isAfter(now)
          && tick.providerKey().startsWith("NSE_EQ|")) {
        if (Boolean.TRUE.equals(
            transactions.execute(tx ->
                append(
                    item.id(),
                    now,
                    tick.eventTime(),
                    tick.receivedAt(),
                    java.math.BigDecimal.valueOf(tick.lastPrice()),
                    tick.providerKey(),
                    false)))) revised++;
      }
    }
    return revised;
  }

  private boolean append(
      long id,
      Instant now,
      Instant observed,
      Instant received,
      java.math.BigDecimal price,
      String providerKey,
      boolean stale) {
    jdbc.sql("select id from recommendation where id=:id and style='INTRADAY' for update")
        .param("id", id)
        .query(Long.class)
        .single();
    return jdbc.sql(
                """
                with prior as (
                  select * from recommendation_revision
                  where recommendation_id=:id order by revision desc limit 1
                ), eligible as (
                  select p.*,w.candle_source
                  from prior p join intraday_run_window w on w.run_id=p.run_id
                  join strategy_evaluation e on e.run_id=p.run_id
                    and e.instrument_id=p.instrument_id
                  where p.state='PUBLISHED' and p.valid_until>:now
                    and exists (select 1 from instrument_live il where il.id=p.instrument_id)
                    and p.published_at<=:observed and w.candle_source='UPSTOX_LIVE'
                    and (:stale or (
                      exists (select 1 from instrument_provider_key k
                        where k.instrument_id=p.instrument_id and k.provider='UPSTOX'
                          and k.provider_key=:key and p.session_date between k.first_seen_on and k.last_seen_on)
                      and :price>= (e.trade_plan->>'entry')::numeric
                      and :price<= (e.trade_plan->>'maxEntry')::numeric))
                ), evidence as (
                  insert into recommendation_market_evidence
                    (recommendation_id,evaluated_revision,provider,source_event_key,
                     observation_kind,observed_at,received_at,assessed_at,price,
                     source_verified,coverage_complete,decision,reason)
                  select recommendation_id,revision,candle_source,:event,
                    case when :stale then 'FEED_GAP' else 'TRADE' end,
                    :observed,:received,:now,:price,not :stale,not :stale,
                    case when :stale then 'STALE' else 'TRIGGERED' end,
                    case when :stale then 'Live observation missing or recovery pending'
                      else 'Sampled live price within research entry range' end
                  from eligible returning id,recommendation_id,decision
                )
                insert into recommendation_revision
                  (recommendation_id,revision,run_id,instrument_id,state,session_date,
                   candle_time,observed_at,published_at,valid_until,change_reason,event_key,
                   rank_in_run,warnings,lifecycle_evidence,market_evidence_id)
                select p.recommendation_id,p.revision+1,p.run_id,p.instrument_id,e.decision,
                       p.session_date,p.candle_time,:observed,:now,p.valid_until,e.decision,
                       encode(sha256(convert_to('market:'||e.id::text,'UTF8')),'hex'),
                       p.rank_in_run,p.warnings,
                       jsonb_build_object('sampledObservation',true,'executionConfirmed',false),e.id
                from eligible p join evidence e on e.recommendation_id=p.recommendation_id
                """)
            .param("id", id)
            .param("now", Timestamp.from(now))
            .param("observed", Timestamp.from(observed))
            .param("received", Timestamp.from(received))
            .param("price", price, java.sql.Types.NUMERIC)
            .param("key", providerKey, java.sql.Types.VARCHAR)
            .param("stale", stale)
            .param("event", (stale ? "gap:" : "quote:") + observed)
            .update()
        == 1;
  }
}
