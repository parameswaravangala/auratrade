package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.backtest.ReplayCapitalModel;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.paperbroker.AccountExecutionPolicy;
import com.auratrade.paperbroker.RecommendationDecisionPreview;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.strategy.TradePlan;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class SwingRecommendationPublisherIT extends PostgresIntegrationTest {
  @Autowired JdbcClient jdbc;
  @Autowired PlatformTransactionManager transactions;
  @Autowired ObjectMapper json;
  @Autowired AccountExecutionPolicy executionPolicy;
  @Autowired AuditLog audit;
  @Autowired com.auratrade.paperbroker.RecommendationRiskEvidence previewRisk;
  @Autowired com.auratrade.marketdata.MarketDataProvider candleProvider;
  @Autowired TradingCalendar previewCalendar;

  private long instrument;
  private SwingRecommendationPublisher publisher;

  @BeforeEach
  void preparePublicationFixture() {
    instrument =
        jdbc.sql(
                """
                insert into instrument(exchange,trading_symbol,series,segment,instrument_type,
                  tick_size,lot_size,first_seen_on,last_seen_on)
                values ('NSE','AT18FIXTURE','EQ','EQ','EQ',0.05,1,'2026-01-05','2026-01-05')
                on conflict (exchange,segment,trading_symbol) where isin is null
                do update set last_seen_on=excluded.last_seen_on returning id
                """)
            .query(Long.class)
            .single();
    jdbc.sql("delete from candle where instrument_id=:instrument")
        .param("instrument", instrument)
        .update();
    jdbc.sql(
            """
            insert into strategy_version(strategy_id,version,name,description,descriptor,parameters,registered_at)
            values ('at18-test','1.0.0','Fixture','Fixture','{"style":"SWING"}','{}',now())
            """)
        .update();
    publisher =
        new SwingRecommendationPublisher(
            jdbc,
            new TransactionTemplate(transactions),
            new TradingCalendar(Set.of(), Set.of(), Set.of(2026)),
            json,
            Clock.fixed(Instant.parse("2026-01-05T15:00:00Z"), ZoneOffset.UTC));
  }

  @Test
  void identicalRetryKeepsOneIdentityAndRevision() {
    long run = run("1", "COMPLETED", "100", "PASSED");
    var first = publisher.publish(run, instrument);
    var retry = publisher.publish(run, instrument);

    assertThat(first.changed()).isTrue();
    assertThat(retry.changed()).isFalse();
    assertThat(retry.recommendationId()).isEqualTo(first.recommendationId());
    assertThat(count("recommendation")).isEqualTo(1);
    assertThat(count("recommendation_revision")).isEqualTo(1);
  }

  @Test
  void concurrentIdenticalPublicationCreatesOneRevision() throws Exception {
    long run = run("1", "COMPLETED", "100", "PASSED");
    var start = new CountDownLatch(1);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var a =
          pool.submit(() -> {
            start.await();
            return publisher.publish(run, instrument);
          });
      var b =
          pool.submit(() -> {
            start.await();
            return publisher.publish(run, instrument);
          });
      start.countDown();
      var first = a.get(15, TimeUnit.SECONDS);
      var second = b.get(15, TimeUnit.SECONDS);
      assertThat(first.recommendationId()).isEqualTo(second.recommendationId());
      assertThat(first.changed()).isNotEqualTo(second.changed());
    }
    assertThat(count("recommendation_revision")).isEqualTo(1);
  }

  @Test
  void supersededRunRejectedAndHeaderRolledBack() {
    long old = run("1", "COMPLETED", "100", "PASSED");
    long latest = run("2", "COMPLETED", "104", "PASSED");

    assertThatThrownBy(() -> publisher.publish(old, instrument))
        .hasMessageContaining("superseded evaluation");
    assertThat(count("recommendation")).isZero();
    assertThat(publisher.publish(latest, instrument).revision()).isEqualTo(1);
  }

  @Test
  void materialCorrectionPreservesPreviousRevision() {
    long first = run("1", "COMPLETED", "100", "PASSED");
    var initial = publisher.publish(first, instrument);
    long correction = run("2", "COMPLETED", "104", "PASSED");
    var revised = publisher.publish(correction, instrument);

    assertThat(revised.recommendationId()).isEqualTo(initial.recommendationId());
    assertThat(revised.revision()).isEqualTo(2);
    assertThat(
            jdbc.sql("select run_id from recommendation_revision order by revision")
                .query(Long.class)
                .list())
        .containsExactly(first, correction);
  }

  @Test
  void failedClosedAndNonpassingEvaluationsCannotPublish() {
    long failed = run("1", "FAILED_CLOSED", "100", "PASSED");
    long nonpassing = run("2", "COMPLETED", "100", "FAILED");

    assertThatThrownBy(() -> publisher.publish(failed, instrument))
        .hasMessageContaining("no publishable evaluation");
    assertThatThrownBy(() -> publisher.publish(nonpassing, instrument))
        .hasMessageContaining("no publishable evaluation");
    assertThat(count("recommendation")).isZero();
  }

  @Test
  void partialRunWarningIsPersistedAndHistoryCannotBeChanged() {
    long run = run("1", "PARTIAL", "100", "PASSED");
    publisher.publish(run, instrument);

    assertThat(
            jdbc.sql("select warnings @> '[\"PARTIAL_RUN\"]'::jsonb from recommendation_revision")
                .query(Boolean.class)
                .single())
        .isTrue();
    assertThatThrownBy(() -> jdbc.sql("update recommendation_revision set revision=2").update())
        .rootCause()
        .hasMessageContaining("append-only");
  }

  @Test
  void terminalRevisionDoesNotReopen() {
    long first = run("1", "COMPLETED", "100", "PASSED");
    var initial = publisher.publish(first, instrument);
    long rejecting = run("2", "COMPLETED", "100", "FAILED");
    jdbc.sql(
            """
            insert into recommendation_revision
              (recommendation_id,revision,run_id,instrument_id,state,session_date,
               observed_at,published_at,valid_until,change_reason,event_key,rank_in_run,warnings)
            select recommendation_id,2,:rejecting,instrument_id,'WITHDRAWN',session_date,
                   observed_at,published_at,valid_until,'WITHDRAWN',repeat('a',64),rank_in_run,warnings
            from recommendation_revision where recommendation_id=:id and revision=1
            """)
        .param("id", initial.recommendationId())
        .param("rejecting", rejecting)
        .update();
    long correction = run("3", "COMPLETED", "104", "PASSED");

    assertThat(publisher.publish(correction, instrument).changed()).isFalse();
    assertThat(count("recommendation_revision")).isEqualTo(2);
  }

  @Test
  void marketEvidenceCanAdvanceOnlyItsOwnRevisionOnce() {
    long run = run("1", "COMPLETED", "100", "PASSED");
    long id = publisher.publish(run, instrument).recommendationId();
    long evidence = marketEvidence(id);
    var writer = marketWriter("2026-01-06T04:00:02Z");

    assertThat(writer.append(id, evidence)).isTrue();
    assertThat(writer.append(id, evidence)).isFalse();
    assertThat(count("recommendation_revision")).isEqualTo(2);
    assertThat(
            jdbc.sql("select state from recommendation_revision order by revision")
                .query(String.class)
                .list())
        .containsExactly("PUBLISHED", "TRIGGERED");
  }

  @Test
  void marketEvidenceCannotTriggerAfterValidityDeadline() {
    long run = run("1", "COMPLETED", "100", "PASSED");
    long id = publisher.publish(run, instrument).recommendationId();
    long evidence = marketEvidence(id);

    assertThat(marketWriter("2026-01-06T10:00:00Z").append(id, evidence)).isFalse();
    assertThat(count("recommendation_revision")).isEqualTo(1);
  }

  @Test
  void lifecycleExpiryPreservesHistoryAndIsIdempotent() {
    long run = run("1", "COMPLETED", "100", "PASSED");
    publisher.publish(run, instrument);
    var lifecycle =
        new SwingRecommendationLifecycle(
            jdbc,
            new TransactionTemplate(transactions),
            Clock.fixed(Instant.parse("2026-01-06T10:00:00Z"), ZoneOffset.UTC));

    assertThat(lifecycle.reconcile(10).revised()).isEqualTo(1);
    assertThat(lifecycle.reconcile(10).revised()).isZero();
    assertThat(
            jdbc.sql("select state from recommendation_revision order by revision")
                .query(String.class)
                .list())
        .containsExactly("PUBLISHED", "EXPIRED");
  }

  @Test
  void assessmentPersistsEvidenceAndTransitionTogether() {
    TradePlan plan = plan("100");
    long run = runWithPlan("1", "COMPLETED", "PASSED", json.writeValueAsString(plan));
    long id = publisher.publish(run, instrument).recommendationId();
    var assessment = assessment();
    var observation = observation(true);

    assertThat(assessment.assess(id, 1, plan, observation, Duration.ofSeconds(30))).isTrue();
    assertThat(assessment.assess(id, 1, plan, observation, Duration.ofSeconds(30))).isFalse();
    assertThat(count("recommendation_market_evidence")).isEqualTo(1);
    assertThat(count("recommendation_revision")).isEqualTo(2);
    assertThat(
            jdbc.sql("select state from recommendation_revision where revision=2")
                .query(String.class)
                .single())
        .isEqualTo("TRIGGERED");
  }

  @Test
  void assessmentRejectsUnverifiedObservationAndDifferentPlan() {
    TradePlan plan = plan("100");
    long run = runWithPlan("1", "COMPLETED", "PASSED", json.writeValueAsString(plan));
    long id = publisher.publish(run, instrument).recommendationId();
    var assessment = assessment();

    assertThat(assessment.assess(id, 1, plan, observation(false), Duration.ofSeconds(30)))
        .isFalse();
    assertThatThrownBy(
            () -> assessment.assess(id, 1, plan("101"), observation(true), Duration.ofSeconds(30)))
        .hasMessageContaining("supplied plan differs");
    assertThat(count("recommendation_market_evidence")).isZero();
    assertThat(count("recommendation_revision")).isEqualTo(1);
  }

  @Test
  void accountPreviewPinsLatestResearchRevisionWithoutCreatingOrders() {
    long run = run("1", "COMPLETED", "100", "PASSED");
    long recommendation = publisher.publish(run, instrument).recommendationId();
    long account =
        jdbc.sql(
                """
                insert into paper_account(name,screen,initial_capital,cash,max_positions,
                    risk_per_trade,max_position,atr_multiple,max_hold_sessions,regime_filter,
                    slippage_bps,go_live_criteria,started_on,created_at)
                values ('preview-fixture','52w-high-breakout',100000,100000,5,
                    0.01,0.20,2,10,false,5,'fixture','2026-01-05',now())
                returning id
                """)
            .query(Long.class)
            .single();
    var policy =
        executionPolicy.change(
            account,
            AccountExecutionPolicy.Style.SWING,
            AccountExecutionPolicy.EntrySource.RECOMMENDATION_PREVIEW,
            0,
            "preview-fixture");
    var time =
        new java.util.concurrent.atomic.AtomicReference<>(Instant.parse("2026-01-05T15:01:00Z"));
    var preview =
        new RecommendationDecisionPreview(jdbc, executionPolicy, audit, time::get, previewRisk);
    var stale = preview.evaluate(account, "preview-fixture");
    assertThat(stale.decisions().getFirst().reason()).isEqualTo("STALE_DAILY_DATA");

    LocalDate candleDay = LocalDate.of(2026, 1, 5);
    for (int i = 0; i < 20; i++) {
      jdbc.sql(
              """
              insert into candle(instrument_id,bar_interval,source,ts,open,high,low,close,volume,ingested_at)
              values (:instrument,'DAY',:source,:stamp,100,100,100,100,100000,:ingested)
              """)
          .param("instrument", instrument)
          .param("source", candleProvider.name())
          .param(
              "stamp",
              Timestamp.from(
                  candleDay.atStartOfDay(com.auratrade.platform.time.MarketZones.IST).toInstant()))
          .param(
              "ingested",
              Timestamp.from(
                  candleDay
                      .atTime(TradingCalendar.SESSION_CLOSE)
                      .atZone(com.auratrade.platform.time.MarketZones.IST)
                      .toInstant()))
          .update();
      candleDay = previewCalendar.previousTradingDay(candleDay);
    }
    var first = preview.evaluate(account, "preview-fixture");
    assertThat(first.policyRevision()).isEqualTo(policy.revision());
    assertThat(first.decisions()).hasSize(1);
    assertThat(first.decisions().getFirst().candidate().recommendationId())
        .isEqualTo(recommendation);
    assertThat(first.decisions().getFirst().candidate().revision()).isEqualTo(1);
    assertThat(first.decisions().getFirst().outcome()).isEqualTo("ELIGIBLE_FOR_FURTHER_REVIEW");
    assertThat(first.decisions().getFirst().marketEvidence().averageTradedValue())
        .isEqualByComparingTo("10000000");
    assertThat(countPaperOrders(account)).isZero();

    assertThat(
            marketWriter("2026-01-06T04:00:02Z")
                .append(recommendation, marketEvidence(recommendation)))
        .isTrue();
    time.set(Instant.parse("2026-01-06T04:00:03Z"));
    var next = preview.evaluate(account, "preview-fixture");
    assertThat(next.decisions()).hasSize(1);
    assertThat(next.decisions().getFirst().candidate().revision()).isEqualTo(2);
    assertThat(next.decisions().getFirst().reason()).isEqualTo("NOT_PUBLISHED");
    assertThat(countPaperOrders(account)).isZero();
    assertThat(
            jdbc.sql(
                    """
                    select count(*) from audit_event
                    where actor='preview-fixture' and action='RECOMMENDATION_DECISION_PREVIEW'
                    """)
                .query(Long.class)
                .single())
        .isEqualTo(3);
  }

  @Test
  void currentReaderFiltersOnlyAfterSelectingLatestRevision() {
    long run = run("1", "COMPLETED", "100", "PASSED");
    long id = publisher.publish(run, instrument).recommendationId();
    var reader = new CurrentRecommendationReader(jdbc);
    var session = LocalDate.of(2026, 1, 5);

    var active = reader.find("at18-test", "1.0.0", "SWING", session, "PUBLISHED", 5);
    assertThat(active).hasSize(1);
    assertThat(active.getFirst().id()).isEqualTo(id);
    assertThat(active.getFirst().rank()).isEqualTo(1);
    assertThat(marketWriter("2026-01-06T04:00:02Z").append(id, marketEvidence(id))).isTrue();

    assertThat(reader.find("at18-test", "1.0.0", "SWING", session, "PUBLISHED", 5)).isEmpty();
    var terminal = reader.find("at18-test", "1.0.0", "SWING", session, "TRIGGERED", 5);
    assertThat(terminal).hasSize(1);
    assertThat(terminal.getFirst().revision()).isEqualTo(2);
    assertThat(reader.find("at18-test", "1.0.0", "INTRADAY", session, "ALL", 5)).isEmpty();
    assertThat(reader.find("at18-test", "2.0.0", "SWING", session, "ALL", 5)).isEmpty();
  }

  @Test
  void historyReaderRetainsEvidenceAndPagesWithoutOverlap() {
    long run = run("1", "COMPLETED", "100", "PASSED");
    long id = publisher.publish(run, instrument).recommendationId();
    long evidence = marketEvidence(id);
    assertThat(marketWriter("2026-01-06T04:00:02Z").append(id, evidence)).isTrue();

    var reader = new RecommendationHistoryReader(jdbc);
    var newest = reader.history(id, Integer.MAX_VALUE, 1);
    assertThat(newest).hasSize(1);
    assertThat(newest.getFirst().state()).isEqualTo("TRIGGERED");
    assertThat(newest.getFirst().marketEvidenceId()).isEqualTo(evidence);

    var older = reader.history(id, newest.getFirst().revision(), 1);
    assertThat(older).hasSize(1);
    assertThat(older.getFirst().state()).isEqualTo("PUBLISHED");
    assertThat(older.getFirst().marketEvidenceId()).isNull();
    assertThat(reader.history(id, older.getFirst().revision(), 1)).isEmpty();
  }

  @Test
  void outboxRecordsExactlyOneEventPerCommittedRevision() {
    long run = run("1", "COMPLETED", "100", "PASSED");
    long id = publisher.publish(run, instrument).recommendationId();
    publisher.publish(run, instrument);
    assertThat(count("recommendation_outbox")).isEqualTo(1);

    long evidence = marketEvidence(id);
    assertThat(marketWriter("2026-01-06T04:00:02Z").append(id, evidence)).isTrue();
    assertThat(marketWriter("2026-01-06T04:00:02Z").append(id, evidence)).isFalse();
    assertThat(
            jdbc.sql("select revision from recommendation_outbox order by revision")
                .query(Integer.class)
                .list())
        .containsExactly(1, 2);
  }

  @Test
  void expiredOutboxLeaseCanBeReclaimedAndOldWorkerIsFenced() {
    long run = run("1", "COMPLETED", "100", "PASSED");
    publisher.publish(run, instrument);
    var queue = new RecommendationOutboxQueue(jdbc);
    var first = queue.claim(1, 60).getFirst();
    assertThat(queue.claim(1, 60)).isEmpty();

    jdbc.sql("update recommendation_outbox set lease_until=now()-interval '1 second'").update();
    var second = queue.claim(1, 60).getFirst();
    assertThat(second.id()).isEqualTo(first.id());
    assertThat(second.token()).isNotEqualTo(first.token());
    assertThat(second.attempt()).isEqualTo(2);
    assertThat(queue.acknowledge(first)).isFalse();
    assertThat(queue.retry(first)).isFalse();
    assertThat(queue.acknowledge(second)).isTrue();
    assertThat(queue.claim(1, 60)).isEmpty();
  }

  @Test
  void outboxRetryReleasesLeaseButDefersNextClaim() {
    long run = run("1", "COMPLETED", "100", "PASSED");
    publisher.publish(run, instrument);
    var queue = new RecommendationOutboxQueue(jdbc);
    var event = queue.claim(1, 60).getFirst();
    assertThat(queue.retry(event)).isTrue();
    assertThat(queue.acknowledge(event)).isFalse();
    assertThat(
            jdbc.sql(
                    """
                    select lease_token is null and lease_until is null
                      and delivered_at is null and next_attempt_at > recorded_at
                    from recommendation_outbox
                    """)
                .query(Boolean.class)
                .single())
        .isTrue();
    jdbc.sql("update recommendation_outbox set next_attempt_at=now()-interval '1 second'").update();
    var retried = queue.claim(1, 60).getFirst();
    assertThat(retried.id()).isEqualTo(event.id());
    assertThat(retried.attempt()).isEqualTo(2);
  }

  @Test
  void dispatcherAcknowledgesSuccessfulDeliveryAndDoesNotRepeatIt() {
    long run = run("1", "COMPLETED", "100", "PASSED");
    long id = publisher.publish(run, instrument).recommendationId();
    var seen = new java.util.ArrayList<String>();
    var dispatcher =
        new RecommendationEventDispatcher(
            new RecommendationOutboxQueue(jdbc), (rec, rev) -> seen.add(rec + ":" + rev));

    var result = dispatcher.dispatch(10, 60);
    assertThat(result.claimed()).isEqualTo(1);
    assertThat(result.acknowledged()).isEqualTo(1);
    assertThat(result.retried()).isZero();
    assertThat(result.leaseLost()).isZero();
    assertThat(dispatcher.dispatch(10, 60).claimed()).isZero();
    assertThat(seen).containsExactly(id + ":1");
  }

  @Test
  void dispatcherRetriesFailedDeliveryWithoutLosingEvent() {
    long run = run("1", "COMPLETED", "100", "PASSED");
    publisher.publish(run, instrument);
    var queue = new RecommendationOutboxQueue(jdbc);
    var failing =
        new RecommendationEventDispatcher(
            queue,
            (rec, rev) -> {
              throw new IllegalStateException("synthetic transport failure");
            });

    var failed = failing.dispatch(1, 60);
    assertThat(failed.claimed()).isEqualTo(1);
    assertThat(failed.retried()).isEqualTo(1);
    assertThat(failed.acknowledged()).isZero();
    jdbc.sql("update recommendation_outbox set next_attempt_at=now()-interval '1 second'").update();
    var recovered = new RecommendationEventDispatcher(queue, (rec, rev) -> {});
    assertThat(recovered.dispatch(1, 60).acknowledged()).isEqualTo(1);
    assertThat(queue.claim(1, 60)).isEmpty();
  }

  @Test
  void automaticSwingPublicationUsesLatestCompleteRunAndIsIdempotent() {
    run("1", "COMPLETED", "100", "PASSED");
    var runtime = swingRuntime();
    LocalDate session = LocalDate.of(2026, 1, 5);

    assertThat(runtime.publishLatest("at18-test", "1.0.0", session)).isEqualTo(1);
    assertThat(runtime.publishLatest("at18-test", "1.0.0", session)).isZero();
    run("2", "PARTIAL", "104", "PASSED");
    assertThat(runtime.publishLatest("at18-test", "1.0.0", session)).isZero();
    assertThat(count("recommendation_revision")).isEqualTo(1);
  }

  @Test
  void recommendationInboxDeliveryIsPrivateAndIdempotentAcrossRetries() {
    long owner = notificationUser("at18-alert-owner", "OWNER", "ACTIVE");
    long accountUser = notificationUser("at18-alert-user", "ACCOUNT_USER", "ACTIVE");
    long disabled = notificationUser("at18-alert-disabled", "OWNER", "DISABLED");
    long run = run("1", "COMPLETED", "100", "PASSED");
    long recommendation = publisher.publish(run, instrument).recommendationId();
    var sink = new RecommendationInboxSink(jdbc);

    sink.publish(recommendation, 1);
    sink.publish(recommendation, 1);

    assertThat(
            jdbc.sql(
                    """
                    select user_id from user_notification
                    where recommendation_event_id is not null and user_id in (:ids)
                    order by user_id
                    """)
                .param("ids", List.of(owner, accountUser, disabled))
                .query(Long.class)
                .list())
        .containsExactly(owner);
    assertThat(
            jdbc.sql("select link from user_notification where user_id=:id")
                .param("id", owner)
                .query(String.class)
                .single())
        .isEqualTo("/v2/alerts?recommendation=" + recommendation);
    var dispatcher = new RecommendationEventDispatcher(new RecommendationOutboxQueue(jdbc), sink);
    assertThat(dispatcher.dispatch(10, 60).acknowledged()).isEqualTo(1);
    assertThat(dispatcher.dispatch(10, 60).claimed()).isZero();
    assertThat(
            jdbc.sql("select count(*) from user_notification where user_id=:id")
                .param("id", owner)
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  @Test
  void radarOverviewPreservesPublishedPlanAfterWithdrawal() {
    long first = run("1", "COMPLETED", "100", "PASSED");
    long id = publisher.publish(first, instrument).recommendationId();
    run("2", "COMPLETED", "100", "FAILED");
    var lifecycle =
        new SwingRecommendationLifecycle(
            jdbc,
            new TransactionTemplate(transactions),
            Clock.fixed(Instant.parse("2026-01-05T15:01:00Z"), ZoneOffset.UTC));
    assertThat(lifecycle.reconcile(10).revised()).isEqualTo(1);

    var reader = new CurrentRecommendationReader(jdbc);
    assertThat(reader.recent("SWING", "PUBLISHED", 10)).isEmpty();
    var result = reader.recent("SWING", "WITHDRAWN", 10).getFirst();
    assertThat(result.id()).isEqualTo(id);
    assertThat(result.revision()).isEqualTo(2);
    assertThat(result.planRevision()).isEqualTo(1);
    assertThat(json.readTree(result.targetPricesJson()).get(0).decimalValue())
        .isEqualByComparingTo("110");
    assertThat(reader.recent("INTRADAY", "ALL", 10)).isEmpty();
  }

  @Test
  void swingFeedGapClosesEntryMonitoringAndCreatesOneWarningEvent() {
    long run = run("1", "COMPLETED", "100", "PASSED");
    long id = publisher.publish(run, instrument).recommendationId();
    var gaps = new com.auratrade.marketdata.MarketDataGapRegistry();
    var monitor =
        new SwingFeedGapLifecycle(
            jdbc,
            new TransactionTemplate(transactions),
            gaps,
            new TradingCalendar(Set.of(), Set.of(), Set.of(2026)),
            Clock.fixed(Instant.parse("2026-01-06T04:00:02Z"), ZoneOffset.UTC));

    assertThat(monitor.reconcile()).isZero();
    gaps.mark(instrument);
    assertThat(monitor.reconcile()).isEqualTo(1);
    assertThat(monitor.reconcile()).isZero();
    var stale = new CurrentRecommendationReader(jdbc).recent("SWING", "STALE", 10).getFirst();
    assertThat(stale.id()).isEqualTo(id);
    assertThat(stale.revision()).isEqualTo(2);
    assertThat(stale.warningsJson()).contains("MARKET_DATA_GAP");
    assertThat(
            jdbc.sql(
                    """
                    select not source_verified and not coverage_complete and price is null
                    from recommendation_market_evidence where recommendation_id=:id
                    """)
                .param("id", id)
                .query(Boolean.class)
                .single())
        .isTrue();
    assertThat(count("recommendation_outbox")).isEqualTo(2);
  }

  @Test
  void entryProximityAdvisoryDoesNotTriggerOrRepeat() {
    long owner = notificationUser("at18-proximity-owner", "OWNER", "ACTIVE");
    long run = runWithPlan("1", "COMPLETED", "PASSED", json.writeValueAsString(plan("100")));
    long id = publisher.publish(run, instrument).recommendationId();
    jdbc.sql(
            """
            insert into instrument_provider_key
              (provider,provider_key,instrument_id,first_seen_on,last_seen_on)
            values ('UPSTOX','NSE_EQ|AT18-PROXIMITY',:instrument,'2026-01-05','2026-01-06')
            on conflict (provider,provider_key) do update set instrument_id=excluded.instrument_id
            """)
        .param("instrument", instrument)
        .update();
    Instant now = Instant.parse("2026-01-06T04:00:02Z");
    Clock fixed = Clock.fixed(now, ZoneOffset.UTC);
    var quotes = new com.auratrade.marketdata.LiveQuoteCache(fixed);
    var gaps = new com.auratrade.marketdata.MarketDataGapRegistry();
    var runtime =
        new RecommendationProximityRuntime(
            jdbc,
            new TransactionTemplate(transactions),
            quotes,
            gaps,
            new TradingCalendar(Set.of(), Set.of(), Set.of(2026)),
            fixed);
    quotes.onTick(
        new com.auratrade.marketdata.LiveMarketTick(
            instrument, "NSE_EQ|AT18-PROXIMITY", now.minusSeconds(10), now, now, 99.75, null));
    assertThat(runtime.reconcile()).isZero();
    quotes.onTick(
        new com.auratrade.marketdata.LiveMarketTick(
            instrument, "NSE_EQ|AT18-PROXIMITY", now.minusSeconds(1), now, now, 99.75, null));
    gaps.mark(instrument);
    assertThat(runtime.reconcile()).isZero();
    gaps.clear(instrument);
    assertThat(runtime.reconcile()).isPositive();
    assertThat(runtime.reconcile()).isZero();
    assertThat(count("recommendation_revision")).isEqualTo(1);
    assertThat(count("recommendation_outbox")).isEqualTo(1);
    assertThat(
            jdbc.sql(
                    """
                    select count(*) from user_notification
                    where user_id=:owner and kind='RECOMMENDATION_ENTRY_NEAR'
                      and recommendation_advisory_key=:key
                      and recommendation_advisory_evidence->>'executionConfirmed'='false'
                    """)
                .param("owner", owner)
                .param("key", "entry-near:" + id + ":1")
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  @Test
  void negativeNewsAdvisoryIsDeduplicatedWithoutLifecycleChange() {
    long owner = notificationUser("at18-news-owner", "OWNER", "ACTIVE");
    jdbc.sql(
            """
            insert into strategy_version
              (strategy_id,version,name,description,descriptor,parameters,registered_at)
            values ('news-fixture','1.0.0','Fixture','Fixture','{"style":"INTRADAY"}','{}',now())
            """)
        .update();
    long first = newsFixtureRun("a", "2026-01-06T04:00:00Z", "{}");
    long id =
        jdbc.sql(
                """
                insert into recommendation
                  (strategy_id,strategy_version,instrument_id,style,signal_session,
                   signal_type,setup_key,first_published_at)
                values ('news-fixture','1.0.0',:instrument,'INTRADAY','2026-01-06',
                  'VWAP_RECLAIM','VWAP_RECLAIM:2026-01-06','2026-01-06 04:01:01+00')
                returning id
                """)
            .param("instrument", instrument)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into recommendation_revision
              (recommendation_id,revision,run_id,instrument_id,state,session_date,
               candle_time,observed_at,published_at,valid_until,change_reason,event_key,rank_in_run)
            values (:id,1,:run,:instrument,'PUBLISHED','2026-01-06',
              '2026-01-06 04:00:00+00','2026-01-06 04:01:00+00',
              '2026-01-06 04:01:01+00','2026-01-06 04:16:00+00','NEW',repeat('c',64),1)
            """)
        .param("id", id)
        .param("run", first)
        .param("instrument", instrument)
        .update();
    String trace = "2f448860-cddb-4dcc-ae71-8a543c71a68f";
    String evidence =
        """
        {"impactReviews":[{"recommendationId":%d,"revision":1,"direction":"NEGATIVE","traceId":"%s"}],
         "candidateNews":{"reactions":[{"reaction":{"traceId":"%s","outcome":"MATERIAL_MOVE",
           "abnormalMoveBps":-200,"marketReactionAt":"2026-01-06T04:02:00Z"}}]}}
        """
            .formatted(id, trace, trace);
    newsFixtureRun("b", "2026-01-06T04:02:00Z", evidence);
    newsFixtureRun("d", "2026-01-06T04:03:00Z", evidence);
    var runtime =
        new RecommendationNewsWarningRuntime(
            jdbc,
            new TransactionTemplate(transactions),
            Clock.fixed(Instant.parse("2026-01-06T04:05:00Z"), ZoneOffset.UTC));
    assertThat(runtime.reconcile()).isPositive();
    assertThat(runtime.reconcile()).isZero();
    assertThat(count("recommendation_revision")).isEqualTo(1);
    assertThat(count("recommendation_outbox")).isEqualTo(1);
    assertThat(
            jdbc.sql(
                    """
                    select count(*) from user_notification
                    where user_id=:owner and kind='RECOMMENDATION_NEWS_RISK'
                      and recommendation_advisory_key=:key
                    """)
                .param("owner", owner)
                .param("key", "news-risk:" + id + ":" + trace)
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  private long newsFixtureRun(String key, String start, String evidence) {
    return newsFixtureRun(key, start, evidence, null, intradayPlan(100, 101, 95, 110));
  }

  private static String intradayPlan(int entry, int cap, int stop, int target) {
    return """
    {"signalType":"VWAP_RECLAIM","validUntil":"2026-01-06T04:16:00Z",
     "entry":%d,"maxEntry":%d,"stop":%d,"target":%d,"invalidation":96}
    """
        .formatted(entry, cap, stop, target);
  }

  private long newsFixtureRun(
      String key, String start, String evidence, Long regimeId, String plan) {
    long run =
        jdbc.sql(
                """
                insert into strategy_run
                  (strategy_id,strategy_version,session_date,status,provider,universe_scope,
                   universe_count,universe_hash,data_as_of,regime_read_seq,regime_snapshot_ids,
                   canonical_inputs,input_hash,idempotency_key,evaluation_count,covered_count,passed_count,
                   partial_count,failed_count,not_evaluated_count,skipped_count,error_count,
                   coverage_pct,app_version,started_at,completed_at)
                values ('news-fixture','1.0.0','2026-01-06','COMPLETED','UPSTOX_LIVE','NIFTY500',
                  500,repeat('0',64),'2026-01-06',0,cast(:regimeIds as jsonb),'{}',
                  repeat('0',64),:key,500,500,1,
                  0,499,0,0,0,100,'test',cast(:start as timestamptz),
                  cast(:start as timestamptz)+interval '1 minute')
                returning id
                """)
            .param("key", key.repeat(64))
            .param("regimeIds", regimeId == null ? "[]" : "[" + regimeId + "]")
            .param("start", start)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into intraday_run_window
              (run_id,window_start,window_end,membership_date,candle_source)
            values (:run,cast(:start as timestamptz),cast(:start as timestamptz)+interval '1 minute',
              '2026-01-06','UPSTOX_LIVE')
            """)
        .param("run", run)
        .param("start", start)
        .update();
    jdbc.sql(
            """
            insert into strategy_evaluation
              (run_id,instrument_id,symbol,evaluation_status,score,explanation,trade_plan)
            values (:run,:instrument,'AT18FIXTURE','PASSED',80,'fixture',
              cast(:plan as jsonb))
            """)
        .param("run", run)
        .param("instrument", instrument)
        .param("plan", plan)
        .update();
    jdbc.sql(
            """
            insert into intraday_evaluation_evidence
              (run_id,instrument_id,candle_time,observed_at,open,high,low,close,volume,
               volume_complete,evidence)
            values (:run,:instrument,cast(:start as timestamptz),
              cast(:start as timestamptz)+interval '1 minute',100,101,99,100,1000,true,
              cast(:evidence as jsonb))
            """)
        .param("run", run)
        .param("instrument", instrument)
        .param("start", start)
        .param("evidence", evidence)
        .update();
    return run;
  }

  @Test
  void regimeCorrectionWarnsOnceAndDoesNotChangeTradePlan() {
    long owner = notificationUser("at18-regime-owner", "OWNER", "ACTIVE");
    long index =
        jdbc.sql(
                """
                insert into instrument(exchange,trading_symbol,series,segment,instrument_type,
                  tick_size,lot_size,first_seen_on,last_seen_on)
                values ('NSE','NIFTY','INDEX','INDEX','INDEX',0.05,1,'2026-01-05','2026-01-05')
                on conflict (exchange,segment,trading_symbol) where isin is null
                do update set last_seen_on=greatest(instrument.last_seen_on, excluded.last_seen_on) returning id
                """)
            .query(Long.class)
            .single();
    long baseline = regimeFixture(index, "BULLISH", "2026-01-05T12:00:00Z");
    long run =
        runWithPlan("1", "COMPLETED", "PASSED", json.writeValueAsString(plan("100")), baseline);
    long id = publisher.publish(run, instrument).recommendationId();
    var runtime =
        new RecommendationRegimeWarningRuntime(
            jdbc,
            new TransactionTemplate(transactions),
            new TradingCalendar(Set.of(), Set.of(), Set.of(2026)),
            Clock.fixed(Instant.parse("2026-01-06T04:05:00Z"), ZoneOffset.UTC));

    assertThat(runtime.reconcile()).isZero();
    regimeFixture(index, "BULLISH", "2026-01-06T03:00:00Z");
    assertThat(runtime.reconcile()).isZero();
    long current = regimeFixture(index, "BEARISH", "2026-01-06T04:00:00Z");
    regimeFixture(index, "SIDEWAYS", "2026-01-06T04:06:00Z");
    assertThat(runtime.reconcile()).isPositive();
    assertThat(runtime.reconcile()).isZero();
    assertThat(count("recommendation_revision")).isEqualTo(1);
    assertThat(count("recommendation_outbox")).isEqualTo(1);
    assertThat(
            jdbc.sql(
                    """
                    select recommendation_advisory_evidence->>'currentState'
                    from user_notification where user_id=:owner
                      and kind='RECOMMENDATION_REGIME_CHANGED'
                      and recommendation_advisory_key=:key
                    """)
                .param("owner", owner)
                .param("key", "regime-change:" + id + ":" + baseline + ":" + current)
                .query(String.class)
                .single())
        .isEqualTo("BEARISH");
  }

  private long regimeFixture(long index, String state, String computed) {
    return jdbc.sql(
            """
            insert into regime_snapshot(methodology_id,methodology_version,granularity,
              index_instrument_id,candle_source,adjustment,session_date,state,complete,
              calibration,features,bars_used,data_as_of,read_seq,input_hash,hash_schema,computed_at)
            values ('nifty-trend','1.0.0','EOD',:index,'UPSTOX','ADJUSTED','2026-01-05',
              :state,true,'UNCALIBRATED','{}',50,'2026-01-05',nextval('regime_read_seq'),
              repeat('0',64),'regime-input-v2',cast(:computed as timestamptz))
            returning id
            """)
        .param("index", index)
        .param("state", state)
        .param("computed", computed)
        .query(Long.class)
        .single();
  }

  @Test
  void liveIntradayRevisionsRequireStabilityAndCannotWidenRisk() {
    jdbc.sql(
            """
            insert into strategy_version
              (strategy_id,version,name,description,descriptor,parameters,registered_at)
            values ('news-fixture','1.0.0','Fixture','Fixture','{"style":"INTRADAY"}','{}',now())
            """)
        .update();
    long index =
        jdbc.sql(
                """
                insert into instrument(exchange,trading_symbol,series,segment,instrument_type,
                  tick_size,lot_size,first_seen_on,last_seen_on)
                values ('NSE','NIFTY','INDEX','INDEX','INDEX',0.05,1,'2026-01-05','2026-01-05')
                on conflict (exchange,segment,trading_symbol) where isin is null
                do update set last_seen_on=greatest(instrument.last_seen_on, excluded.last_seen_on) returning id
                """)
            .query(Long.class)
            .single();
    long regime = regimeFixture(index, "BULLISH", "2026-01-05T12:00:00Z");
    var now =
        new java.util.concurrent.atomic.AtomicReference<>(Instant.parse("2026-01-06T04:01:01Z"));
    var intraday = new IntradayRecommendationPublisher(jdbc, now::get);
    var tx = new TransactionTemplate(transactions);
    long first =
        newsFixtureRun("a", "2026-01-06T04:00:00Z", "{}", regime, intradayPlan(100, 101, 95, 110));
    var initial = tx.execute(t -> intraday.publish(first));
    assertThat(initial).hasSize(1);
    long early =
        newsFixtureRun("b", "2026-01-06T04:02:00Z", "{}", regime, intradayPlan(102, 103, 97, 112));
    now.set(Instant.parse("2026-01-06T04:03:01Z"));
    var throttled = tx.execute(t -> intraday.publish(early));
    assertThat(throttled).isEmpty();
    long wider =
        newsFixtureRun("c", "2026-01-06T04:05:00Z", "{}", regime, intradayPlan(103, 104, 95, 115));
    now.set(Instant.parse("2026-01-06T04:06:01Z"));
    var rejected = tx.execute(t -> intraday.publish(wider));
    assertThat(rejected).isEmpty();
    long eligible =
        newsFixtureRun("d", "2026-01-06T04:06:00Z", "{}", regime, intradayPlan(102, 103, 97, 112));
    now.set(Instant.parse("2026-01-06T04:07:01Z"));
    var revised = tx.execute(t -> intraday.publish(eligible));
    var repeated = tx.execute(t -> intraday.publish(eligible));
    assertThat(revised).hasSize(1);
    assertThat(repeated).isEmpty();
    assertThat(count("recommendation")).isEqualTo(1);
    assertThat(count("recommendation_revision")).isEqualTo(2);
    assertThat(count("recommendation_outbox")).isEqualTo(2);
    assertThat(
            jdbc.sql("select count(distinct valid_until) from recommendation_revision")
                .query(Long.class)
                .single())
        .isEqualTo(1L);
    assertThat(
            jdbc.sql("select change_reason from recommendation_revision order by revision")
                .query(String.class)
                .list())
        .containsExactly("NEW", "MATERIAL_CHANGE");
  }

  @Test
  void swingDailyInvalidationRequiresConfirmedHistoryAndPreservesEvidence() {
    var plan =
        new TradePlan(
            new TradePlan.Entry(
                TradePlan.EntryType.BUY_STOP, new BigDecimal("100"), new BigDecimal("105"), 3),
            new BigDecimal("90"),
            "fixture stop",
            List.of(new TradePlan.Target(BigDecimal.ONE, BigDecimal.ONE)),
            new TradePlan.TrailingRule.None(),
            new TradePlan.Invalidation.CloseBelow(new BigDecimal("96"), "fixture close below"),
            5);
    long run = runWithPlan("1", "COMPLETED", "PASSED", json.writeValueAsString(plan));
    long id = publisher.publish(run, instrument).recommendationId();
    jdbc.sql(
            """
            insert into candle
              (instrument_id,bar_interval,source,ts,open,high,low,close,volume,ingested_at)
            values (:instrument,'DAY','UPSTOX','2026-01-05 18:30:00+00',
              98,100,94,95,1000,'2026-01-06 15:00:00+00')
            """)
        .param("instrument", instrument)
        .update();
    jdbc.sql(
            """
            insert into job_run
              (job_name,trigger_type,window_from,window_to,status,started_at,finished_at,
               items_ok,items_failed)
            values ('price-adjustments','MANUAL','2026-01-06','2026-01-06','SUCCEEDED',
              '2026-01-06 15:30:00+00','2026-01-06 16:00:00+00',1,0)
            """)
        .update();
    var runtime =
        new SwingDailyCloseLifecycle(
            jdbc,
            new TransactionTemplate(transactions),
            new TradingCalendar(Set.of(), Set.of(), Set.of(2026)),
            Clock.fixed(Instant.parse("2026-01-07T04:00:00Z"), ZoneOffset.UTC));
    assertThat(runtime.reconcile()).isZero();
    jdbc.sql(
            """
            update candle set ingested_at='2026-01-07 03:00:00+00',
              history_confirmed_at='2026-01-07 03:00:00+00'
            where instrument_id=:instrument and bar_interval='DAY'
            """)
        .param("instrument", instrument)
        .update();
    assertThat(runtime.reconcile()).isEqualTo(1);
    assertThat(runtime.reconcile()).isZero();
    assertThat(
            jdbc.sql(
                    """
                    select decision from recommendation_market_evidence
                    where recommendation_id=:id
                    """)
                .param("id", id)
                .query(String.class)
                .single())
        .isEqualTo("INVALIDATED");
    assertThat(count("recommendation_revision")).isEqualTo(2);
    assertThat(count("recommendation_outbox")).isEqualTo(2);
  }

  @Test
  void confirmedOpeningTriggerRemainsDelayedAndCannotChaseAboveCap() {
    var plan =
        new TradePlan(
            new TradePlan.Entry(
                TradePlan.EntryType.NEXT_OPEN, new BigDecimal("100"), new BigDecimal("105"), 3),
            new BigDecimal("90"),
            "fixture stop",
            List.of(new TradePlan.Target(BigDecimal.ONE, BigDecimal.ONE)),
            new TradePlan.TrailingRule.None(),
            new TradePlan.Invalidation.None(),
            5);
    long run = runWithPlan("1", "COMPLETED", "PASSED", json.writeValueAsString(plan));
    long id = publisher.publish(run, instrument).recommendationId();
    jdbc.sql(
            """
            insert into candle
              (instrument_id,bar_interval,source,ts,open,high,low,close,volume,
               ingested_at,history_confirmed_at)
            values (:instrument,'DAY','UPSTOX','2026-01-05 18:30:00+00',
              106,108,99,102,1000,'2026-01-07 03:00:00+00','2026-01-07 03:00:00+00')
            """)
        .param("instrument", instrument)
        .update();
    jdbc.sql(
            """
            insert into job_run
              (job_name,trigger_type,window_from,window_to,status,started_at,finished_at,
               items_ok,items_failed)
            values ('price-adjustments','MANUAL','2026-01-06','2026-01-06','SUCCEEDED',
              '2026-01-06 15:30:00+00','2026-01-06 16:00:00+00',1,0)
            """)
        .update();
    var runtime =
        new SwingDailyCloseLifecycle(
            jdbc,
            new TransactionTemplate(transactions),
            new TradingCalendar(Set.of(), Set.of(), Set.of(2026)),
            Clock.fixed(Instant.parse("2026-01-07T04:00:00Z"), ZoneOffset.UTC));
    assertThat(runtime.reconcile()).isZero();
    jdbc.sql(
            """
            update candle set open=102 where instrument_id=:instrument and bar_interval='DAY'
            """)
        .param("instrument", instrument)
        .update();
    assertThat(runtime.reconcile()).isEqualTo(1);
    assertThat(runtime.reconcile()).isZero();
    var triggered = new CurrentRecommendationReader(jdbc).recent("SWING", "TRIGGERED", 10);
    assertThat(triggered).hasSize(1);
    assertThat(triggered.getFirst().id()).isEqualTo(id);
    assertThat(triggered.getFirst().warningsJson()).contains("DELAYED_OPEN_CONFIRMATION");
    assertThat(count("recommendation_outbox")).isEqualTo(2);
  }

  @Test
  void swingShadowReplayPinsRevisionAndKeepsPartialExitSeparateFromOpenMark() {
    var halfExit =
        new TradePlan(
            new TradePlan.Entry(
                TradePlan.EntryType.BUY_STOP, BigDecimal.valueOf(100), BigDecimal.valueOf(105), 1),
            BigDecimal.valueOf(90),
            "fixture stop",
            List.of(new TradePlan.Target(BigDecimal.ONE, new BigDecimal("0.5"))),
            new TradePlan.TrailingRule.None(),
            new TradePlan.Invalidation.None(),
            5);
    long original =
        runWithPlan("1", "COMPLETED", "PASSED", json.writeValueAsString(halfExit), null, "UPSTOX");
    var preOpenPublisher =
        new SwingRecommendationPublisher(
            jdbc,
            new TransactionTemplate(transactions),
            new TradingCalendar(Set.of(), Set.of(), Set.of(2026)),
            json,
            Clock.fixed(Instant.parse("2026-01-06T03:00:00Z"), ZoneOffset.UTC));
    var published = preOpenPublisher.publish(original, instrument);
    long alternate =
        runWithPlan(
            "2", "COMPLETED", "PASSED", json.writeValueAsString(plan("104")), null, "UPSTOX");
    assertThat(preOpenPublisher.publish(alternate, instrument).revision()).isEqualTo(2);
    jdbc.sql(
            """
            insert into candle (instrument_id,bar_interval,source,ts,open,high,low,close,
                volume,ingested_at,history_confirmed_at)
            values
              (:instrument,'DAY','UPSTOX','2026-01-05T00:00:00+05:30',99,101,95,100,1000,
                '2026-01-05T14:00:00Z','2026-01-05T14:00:00Z'),
              (:instrument,'DAY','UPSTOX','2026-01-06T00:00:00+05:30',101,111,98,106,1000,
                '2026-01-07T03:00:00Z','2026-01-07T03:00:00Z'),
              (:instrument,'DAY','UPSTOX','2026-01-07T00:00:00+05:30',104,105,89,91,1000,
                '2026-01-08T03:00:00Z','2026-01-08T03:00:00Z')
            """)
        .param("instrument", instrument)
        .update();
    var shadow =
        new SwingShadowReplay(
            jdbc,
            json,
            new TradingCalendar(Set.of(), Set.of(), Set.of(2026)),
            () -> Instant.parse("2026-01-08T04:00:00Z"));
    var date = LocalDate.of(2026, 1, 5);
    var beforeConfirmation = shadow.replay(date, Instant.parse("2026-01-06T12:00:00Z")).getFirst();
    assertThat(beforeConfirmation.result().required("state").asString()).isEqualTo("DATA_GAP");
    assertThat(beforeConfirmation.result().required("entryPrice").isNull()).isTrue();
    var cutoff = Instant.parse("2026-01-07T04:00:00Z");
    var open = shadow.replay(date, cutoff).getFirst();
    assertThat(open.recommendationId()).isEqualTo(published.recommendationId());
    assertThat(open.revision()).isEqualTo(1);
    assertThat(open.result().required("state").asString()).isEqualTo("OPEN");
    assertThat(open.result().required("entryPrice").decimalValue()).isEqualByComparingTo("101");
    assertThat(open.result().required("realizedGrossPerOriginalShare").decimalValue())
        .isEqualByComparingTo("4.5");
    assertThat(open.result().required("unrealizedGrossPerOriginalShare").decimalValue())
        .isEqualByComparingTo("2.5");
    assertThat(shadow.replay(date, cutoff).getFirst().id()).isEqualTo(open.id());
    var closed = shadow.replay(date, Instant.parse("2026-01-08T04:00:00Z")).getFirst();
    assertThat(closed.result().required("state").asString()).isEqualTo("CLOSED");
    assertThat(closed.result().required("exits").size()).isEqualTo(2);
    assertThat(closed.result().required("realizedGrossPerOriginalShare").decimalValue())
        .isEqualByComparingTo("-1");
    assertThat(shadow.latest(date)).containsExactly(closed);
    var inputs =
        new ReplayCapitalModel.Settings(
            BigDecimal.valueOf(10_000),
            new BigDecimal("0.01"),
            new BigDecimal("0.2"),
            5,
            0,
            0,
            0,
            new BigDecimal("0.1"));
    var portfolio = new SwingShadowPortfolio(jdbc, json);
    var openCapital = portfolio.value(date, cutoff, inputs);
    assertThat(openCapital.eligibleSignals()).isEqualTo(1);
    assertThat(openCapital.result().open()).isEqualTo(1);
    assertThat(openCapital.result().realizedNetPnl()).isEqualByComparingTo("36");
    assertThat(openCapital.result().unrealizedGrossPnl()).isEqualByComparingTo("25");
    var closedCapital = portfolio.value(date, closed.evaluatedThrough(), inputs);
    assertThat(closedCapital.result().closed()).isEqualTo(1);
    assertThat(closedCapital.result().realizedNetPnl()).isEqualByComparingTo("-19");
    assertThat(
            jdbc.sql("select count(*) from paper_order where instrument_id=:id")
                .param("id", instrument)
                .query(Long.class)
                .single())
        .isZero();
  }

  private SwingResearchRuntime swingRuntime() {
    return new SwingResearchRuntime(
        jdbc,
        new com.auratrade.strategy.StrategyRegistry(List.of()),
        new TradingCalendar(Set.of(), Set.of(), Set.of(2026)),
        Clock.fixed(Instant.parse("2026-01-05T15:00:00Z"), ZoneOffset.UTC),
        new TransactionTemplate(transactions),
        json,
        new EodIntelligenceReport(jdbc));
  }

  private long notificationUser(String username, String role, String status) {
    return jdbc.sql(
            """
            insert into app_user(username,display_name,password_hash,role,status,created_at,created_by)
            values (:username,:username,'fixture',:role,:status,now(),'test')
            on conflict(username) do update set role=excluded.role,status=excluded.status
            returning id
            """)
        .param("username", username)
        .param("role", role)
        .param("status", status)
        .query(Long.class)
        .single();
  }

  private SwingObservationAssessment assessment() {
    return new SwingObservationAssessment(
        jdbc,
        new TransactionTemplate(transactions),
        new TradingCalendar(Set.of(), Set.of(), Set.of(2026)),
        json,
        Clock.fixed(Instant.parse("2026-01-06T04:00:02Z"), ZoneOffset.UTC));
  }

  private RecommendationObservation observation(boolean verified) {
    return new RecommendationObservation(
        instrument,
        "upstox",
        "fixture-key",
        "fixture-event",
        SwingMarketObservationPolicy.Kind.TRADE,
        Instant.parse("2026-01-06T04:00:00Z"),
        Instant.parse("2026-01-06T04:00:01Z"),
        new BigDecimal("101"),
        verified,
        true);
  }

  private static TradePlan plan(String trigger) {
    return new TradePlan(
        new TradePlan.Entry(
            TradePlan.EntryType.BUY_STOP, new BigDecimal(trigger), new BigDecimal("105"), 1),
        new BigDecimal("90"),
        "fixture stop",
        List.of(new TradePlan.Target(BigDecimal.ONE, BigDecimal.ONE)),
        new TradePlan.TrailingRule.None(),
        new TradePlan.Invalidation.None(),
        5);
  }

  private RecommendationMarketEvidenceWriter marketWriter(String now) {
    return new RecommendationMarketEvidenceWriter(
        jdbc,
        new TransactionTemplate(transactions),
        Clock.fixed(Instant.parse(now), ZoneOffset.UTC));
  }

  private long marketEvidence(long id) {
    return jdbc.sql(
            """
            insert into recommendation_market_evidence
              (recommendation_id,evaluated_revision,provider,source_event_key,observation_kind,
               observed_at,received_at,assessed_at,price,source_verified,coverage_complete,decision,reason)
            values (:id,1,'upstox','fixture-event','TRADE',
              '2026-01-06 04:00:00+00','2026-01-06 04:00:01+00','2026-01-06 04:00:02+00',
              100,true,true,'TRIGGERED','synthetic test observation')
            returning id
            """)
        .param("id", id)
        .query(Long.class)
        .single();
  }

  private long countPaperOrders(long account) {
    return jdbc.sql("select count(*) from paper_order where account_id = :account")
        .param("account", account)
        .query(Long.class)
        .single();
  }

  private long count(String table) {
    return jdbc.sql("select count(*) from " + table).query(Long.class).single();
  }

  private long run(String key, String status, String trigger, String evaluation) {
    return runWithPlan(
        key,
        status,
        evaluation,
        """
        {"entry":{"trigger":"%s","validSessions":1},"stop":"90","targets":[{"rMultiple":"1"}]}
        """
            .formatted(trigger));
  }

  private long runWithPlan(String key, String status, String evaluation, String plan) {
    return runWithPlan(key, status, evaluation, plan, null);
  }

  private long runWithPlan(
      String key, String status, String evaluation, String plan, Long regimeId) {
    return runWithPlan(key, status, evaluation, plan, regimeId, "upstox");
  }

  private long runWithPlan(
      String key, String status, String evaluation, String plan, Long regimeId, String provider) {
    long id =
        jdbc.sql(
                """
                insert into strategy_run(strategy_id,strategy_version,session_date,status,provider,
                  universe_scope,universe_count,universe_hash,data_as_of,regime_read_seq,
                  regime_snapshot_ids,canonical_inputs,input_hash,idempotency_key,evaluation_count,covered_count,
                  passed_count,partial_count,failed_count,not_evaluated_count,skipped_count,error_count,
                  coverage_pct,failure_code,app_version,started_at,completed_at)
                values ('at18-test','1.0.0','2026-01-05',:status,:provider,'ALL_EQ',1,repeat('0',64),
                  '2026-01-05',0,cast(:regimeIds as jsonb),'{}',repeat('0',64),:key,1,1,
                  case when :evaluation='PASSED' then 1 else 0 end,0,
                  case when :evaluation='FAILED' then 1 else 0 end,0,0,0,100,
                  case when :status='FAILED_CLOSED' then 'FIXTURE' else null end,'test',
                  '2026-01-05 13:00:00+00','2026-01-05 14:00:00+00')
                returning id
                """)
            .param("status", status)
            .param("key", key.repeat(64))
            .param("provider", provider)
            .param("regimeIds", regimeId == null ? "[]" : "[" + regimeId + "]")
            .param("evaluation", evaluation)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into strategy_evaluation(run_id,instrument_id,symbol,evaluation_status,
              score,explanation,trade_plan)
            values (:id,:instrument,'AT18FIXTURE',:evaluation,
              case when :evaluation='PASSED' then 80 else 0 end,'fixture',
              case when :evaluation='PASSED' then cast(:plan as jsonb) else null end)
            """)
        .param("id", id)
        .param("instrument", instrument)
        .param("evaluation", evaluation)
        .param("plan", plan)
        .update();
    return id;
  }
}
