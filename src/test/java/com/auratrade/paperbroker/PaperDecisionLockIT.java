package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.backtest.CostModel;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.screener.ScreenerService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PaperDecisionLockIT extends PostgresIntegrationTest {
  @Autowired PaperRepository repo;
  @Autowired JdbcClient jdbc;
  @Autowired TradingCalendar calendar;
  @Autowired PlatformTransactionManager transactions;
  @Autowired CandleSeriesReader reader;
  @Autowired MarketDataProvider provider;
  @Autowired ScreenerService screener;
  final LocalDate d = LocalDate.parse("2025-03-24");
  final LocalDate fill = d.plusDays(1);
  final Instant cutoff = PaperRepository.decideBy(fill);
  final AtomicReference<Instant> time = new AtomicReference<>(cutoff.minusSeconds(30));
  long accountId, orderId;
  TransactionTemplate tx;

  private PaperTradingService service() {
    Clock clock = mock(Clock.class);
    when(clock.instant()).thenAnswer(i -> time.get());
    return new PaperTradingService(
        repo,
        reader,
        provider,
        screener,
        calendar,
        tx,
        jdbc,
        clock,
        CostModel.zerodhaDelivery(),
        new com.auratrade.platform.audit.AuditLog(jdbc, clock));
  }

  @BeforeEach
  void seed() {
    tx = new TransactionTemplate(transactions);
    jdbc.sql("update autonomy_master set enabled=false").update();
    jdbc.sql(
            "truncate simulation_plan_alert, simulation_research_plan, discovery_ranking, discovery_run, price_adjustment, strategy_lifecycle_event, strategy_lifecycle, specialist_validated_release, specialist_independent_verification, specialist_verification_reference, specialist_operator_review, market_intelligence_shadow_review, market_intelligence_assessment, market_intelligence_duplicate_delivery, market_intelligence_event, market_intelligence_source_document, intraday_opportunity_transition, intraday_opportunity, paper_review, "
                + "paper_strategy_exit, paper_strategy_authorization, paper_equity, paper_signal_snapshot, paper_trade, paper_position, paper_order, "
                + "paper_account_settings, paper_account_event, paper_account_execution_policy, paper_activity_runtime_state, paper_account, candle_quality, historical_identity_extraction, historical_identity_observation, nse_bhavcopy_absence, nse_bhavcopy_import_selection, nse_bhavcopy_archive, candle, backfill_item, backfill_request, "
                + "autonomy_switch_event, paper_account_autonomy, watchlist_item, watchlist, instrument_alias, instrument_provider_key, nse_pit_evidence, instrument restart identity")
        .update();
    long id =
        jdbc.sql(
                """
                insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
                values ('NSE', 'EQ', 'ACME', 'EQ', 'EQ', 'ACME LTD', 'INE000A01004', 0.05, 1,
                        '2026-01-01', '2026-01-01')
                returning id
                """)
            .query(Long.class)
            .single();
    accountId = account(service()).id();
    orderId =
        repo.insertOrder(
            accountId,
            id,
            "ACME",
            "BUY",
            5,
            "ENTRY",
            d,
            fill,
            BigDecimal.TEN,
            BigDecimal.ONE,
            null,
            BigDecimal.valueOf(100),
            time.get());
  }

  private PaperRepository.Account account(PaperTradingService paper) {
    return paper.open(
        new PaperRepository.Account(
            0,
            "test",
            "52w-high-breakout",
            new BigDecimal("1000000"),
            new BigDecimal("1000000"),
            10,
            new BigDecimal("0.01"),
            new BigDecimal("0.20"),
            BigDecimal.valueOf(3),
            120,
            false,
            5,
            "Paper CAGR above Nifty for 12 months with drawdown under 20%",
            d,
            true,
            "ACTIVE"));
  }

  @Autowired AccountLifecycle lifecycle;
  @Autowired com.auratrade.platform.autonomy.AutonomySwitches switches;

  private <T> Future<T> blocked(Supplier<T> decision, Runnable beforeRelease, boolean orderLock) {
    try (var pool = Executors.newSingleThreadExecutor()) {
      return tx.execute(status -> {
        com.auratrade.platform.autonomy.AutonomySwitches.lockMasterForDecision(jdbc);
        if (orderLock)
          jdbc.sql("select id from paper_order where id=:id for update")
              .param("id", orderId)
              .query(Long.class)
              .single();
        else repo.lockStatus(accountId).orElseThrow();
        int holder = pid();
        var waiter = new java.util.concurrent.CompletableFuture<Integer>();
        var result =
            pool.submit(() ->
                tx.execute(s -> {
                  jdbc.sql("set local lock_timeout = '15s'").update();
                  waiter.complete(pid());
                  return decision.get();
                }));
        org.awaitility.Awaitility.await()
            .until(() ->
                waiter.isDone()
                    && jdbc.sql("select :holder = any(pg_blocking_pids(:waiter))")
                        .param("holder", holder)
                        .param("waiter", waiter.join())
                        .query(Boolean.class)
                        .single());
        beforeRelease.run();
        return result;
      });
    }
  }

  private int pid() {
    return jdbc.sql("select pg_backend_pid()").query(Integer.class).single();
  }

  private void refused(Future<?> pending, String reason, String expected) {
    assertThatThrownBy(() -> pending.get(10, TimeUnit.SECONDS))
        .hasCauseInstanceOf(IllegalStateException.class)
        .hasStackTraceContaining(reason);
    assertThat(repo.order(orderId).orElseThrow().status()).isEqualTo(expected);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
  void deadlineCrossedBehindLock(boolean orderLock) {
    var paper = service();
    refused(
        blocked(
            () -> paper.decide(orderId, true, "owner", null), () -> time.set(cutoff), orderLock),
        "decision window closed",
        "PROPOSED");
  }

  @Test
  void closureWins() {
    var paper = service();
    refused(
        blocked(
            () -> paper.decide(orderId, true, "owner", null),
            () -> lifecycle.change(accountId, "CLOSING", "owner", null, null),
            false),
        "account is closed",
        "EXPIRED");
  }

  @Test
  void revocationWins() {
    switches.setMaster(true, "owner", null);
    switches.setAccount(accountId, true, "owner", null);
    var paper = service();
    refused(
        blocked(
            () -> paper.decide(orderId, true, PaperTradingService.AUTONOMOUS, null),
            () -> switches.setAccount(accountId, false, "owner", null),
            false),
        "automatic approval is disabled",
        "PROPOSED");
  }

  @Test
  void oneApprovalSurvivesContentionAndServiceRecreation() {
    var paper = service();
    refused(
        blocked(
            () -> paper.decide(orderId, true, "second", null),
            () -> paper.decide(orderId, true, "first", null),
            false),
        "not PROPOSED",
        "APPROVED");
    assertThatThrownBy(() -> service().decide(orderId, true, "retry", null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("not PROPOSED");
    assertThat(repo.order(orderId).orElseThrow().decidedBy()).isEqualTo("first");
  }

  @Test
  void manualLimitUsesActualSessionDecisionTime() throws Exception {
    var paper = service();
    var inside = cutoff.plusSeconds(3600);
    var result =
        blocked(
            () -> paper.decide(orderId, true, "owner", null, null, BigDecimal.TEN),
            () -> time.set(inside),
            false);
    assertThat(result.get().decidedAt()).isEqualTo(inside);
  }

  @Test
  void approvalBeforeClosureIsWithdrawn() throws Exception {
    var paper = service();
    var closed =
        blocked(
            () -> lifecycle.change(accountId, "CLOSING", "owner", null, null),
            () -> paper.decide(orderId, true, "owner", null),
            false);
    assertThat(closed.get().status()).isEqualTo("CLOSED");
    assertThat(repo.order(orderId).orElseThrow().status()).isEqualTo("EXPIRED");
  }

  @Test
  void approvalBeforeRevocationIsWithdrawn() throws Exception {
    enable();
    var paper = service();
    blocked(
            () -> switches.setAccount(accountId, false, "owner", null),
            () -> paper.decide(orderId, true, PaperTradingService.AUTONOMOUS, null),
            false)
        .get();
    var order = repo.order(orderId).orElseThrow();
    assertThat(order.status()).isEqualTo("PROPOSED");
    assertThat(order.decidedAt()).isNull();
    assertThat(order.statusNote()).contains("withdrawn");
  }

  private void enable() {
    switches.setMaster(true, "owner", null);
    switches.setAccount(accountId, true, "owner", null);
  }

  @Test
  void automaticLimitHasNoManualSessionException() {
    enable();
    var paper = service();
    refused(
        blocked(
            () ->
                paper.decide(
                    orderId, true, PaperTradingService.AUTONOMOUS, null, null, BigDecimal.TEN),
            () -> time.set(cutoff.plusSeconds(60)),
            false),
        "decision window closed",
        "PROPOSED");
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
  void fillAndRevocationSerialize(boolean fillFirst) throws Exception {
    enable();
    var paper = service();
    var approved = paper.decide(orderId, true, PaperTradingService.AUTONOMOUS, null);
    var cash = repo.account(accountId).orElseThrow().cash();
    repo.upsertEquity(accountId, new PaperRepository.EquityPoint(d, cash, cash, 0));
    jdbc.sql(
"""
insert into candle(instrument_id,bar_interval,source,ts,open,high,low,close,volume,ingested_at)
values(:id,'DAY',:source,:ts,100,101,99,100,10000,:now)
""")
        .param("id", approved.instrumentId())
        .param("source", provider.name())
        .param(
            "ts",
            java.sql.Timestamp.from(
                d.atStartOfDay(com.auratrade.platform.time.MarketZones.IST).toInstant()))
        .param("now", java.sql.Timestamp.from(time.get()))
        .update();
    time.set(cutoff.plusSeconds(60));
    var price = BigDecimal.valueOf(100);
    var open = com.auratrade.marketdata.Candle.daily(fill, price, price, price, price, 10000);
    Supplier<Boolean> attempt = () -> paper.fillDuringSession(orderId, fill, open, null);
    if (fillFirst) {
      blocked(
              () -> switches.setAccount(accountId, false, "owner", null),
              () -> assertThat(attempt.get()).isTrue(),
              false)
          .get();
    } else {
      assertThat(
              blocked(attempt, () -> switches.setAccount(accountId, false, "owner", null), false)
                  .get())
          .isFalse();
    }
    assertThat(service().fillDuringSession(orderId, fill, open, null)).isFalse();
    assertThat(repo.positions(accountId)).hasSize(fillFirst ? 1 : 0);
    assertThat(repo.order(orderId).orElseThrow().status())
        .isEqualTo(fillFirst ? "FILLED" : "PROPOSED");
  }
}
