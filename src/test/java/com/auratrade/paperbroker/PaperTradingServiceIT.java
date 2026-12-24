package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.backtest.CostModel;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.LiveMarketTick;
import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.SessionBarProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import com.auratrade.screener.ScreenerService;
import com.auratrade.strategy.TradePlan;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A full paper round trip on made-up data (no exchange data) over the real NSE calendar and the
 * real 52-week breakout screen: propose, approve before the open, fill, stop out, sell, journal.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PaperTradingServiceIT extends PostgresIntegrationTest {

  @Autowired PaperRepository repo;
  @Autowired CandleSeriesReader reader;
  @Autowired MarketDataProvider provider;
  @Autowired ScreenerService screener;
  @Autowired TradingCalendar calendar;
  @Autowired PlatformTransactionManager transactions;
  @Autowired JdbcClient jdbc;
  @Autowired AccountExecutionPolicy executionPolicy;

  private List<LocalDate> days;
  private LocalDate d; // breakout session
  private LocalDate n1; // entry fill
  private LocalDate n2; // stop breached
  private LocalDate n3; // exit fill

  private PaperTradingService at(Instant now) {
    return new PaperTradingService(
        repo,
        reader,
        provider,
        screener,
        calendar,
        new TransactionTemplate(transactions),
        jdbc,
        Clock.fixed(now, ZoneOffset.UTC),
        CostModel.zerodhaDelivery(),
        new com.auratrade.platform.audit.AuditLog(jdbc, Clock.fixed(now, ZoneOffset.UTC)));
  }

  private static Instant ist(LocalDate date, int hour, int minute) {
    return date.atTime(LocalTime.of(hour, minute)).atZone(MarketZones.IST).toInstant();
  }

  private void candle(long id, LocalDate date, String o, String h, String l, String c, long v) {
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                                volume, ingested_at)
            values (:id, 'DAY', :source, :ts, :o, :h, :l, :c, :v, :now)
            """)
        .param("id", id)
        .param("source", provider.name())
        .param("ts", Timestamp.from(date.atStartOfDay(MarketZones.IST).toInstant()))
        .param("o", new BigDecimal(o))
        .param("h", new BigDecimal(h))
        .param("l", new BigDecimal(l))
        .param("c", new BigDecimal(c))
        .param("v", v)
        .param("now", Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")))
        .update();
  }

  @BeforeEach
  void setUp() {
    jdbc.sql("update autonomy_master set enabled=false").update();
    jdbc.sql(
            "truncate holding_suggestion, omega_track_b_activation, omega_recommendation, paper_test_eligibility_revocation, paper_test_eligibility, simulation_plan_alert, simulation_research_plan, discovery_ranking, discovery_run, price_adjustment, strategy_lifecycle_event, strategy_lifecycle, specialist_validated_release, specialist_independent_verification, specialist_verification_reference, specialist_operator_review, market_intelligence_shadow_review, market_intelligence_assessment, market_intelligence_duplicate_delivery, market_intelligence_event, market_intelligence_source_document, intraday_opportunity_transition, intraday_opportunity, paper_review, "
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
    days =
        calendar.tradingDaysBetween(LocalDate.parse("2024-01-01"), LocalDate.parse("2025-03-31"));
    // 252 flat sessions (high 101, low 99, close 100, 200,000 shares = INR 2 crore a day).
    int start = days.size() - 257;
    for (int i = start; i < start + 252; i++) {
      candle(id, days.get(i), "100", "101", "99", "100", 200_000);
    }
    d = days.get(start + 252);
    n1 = days.get(start + 253);
    n2 = days.get(start + 254);
    n3 = days.get(start + 255);
    candle(id, d, "104", "106", "103", "105", 600_000); // breakout on 3x volume
    candle(id, n1, "105", "107", "104", "106", 300_000); // entry fills at this open
    candle(id, n2, "104", "104", "90", "92", 400_000); // low 90 breaches the stop
    candle(id, n3, "95", "96", "93", "94", 300_000); // exit fills at this open
  }

  private PaperRepository.Account account(PaperTradingService paper) {
    return named(paper, "test");
  }

  private PaperRepository.Account named(PaperTradingService paper, String name) {
    var created = open(paper, name);
    jdbc.sql(
            "insert into paper_test_eligibility (account_id, purpose, granted_by, note) values (:id, 'PAPER_TEST', 'test', 'test fixture')")
        .param("id", created.id())
        .update();
    return created;
  }

  private PaperRepository.Account open(PaperTradingService paper, String name) {
    return paper.open(
        new PaperRepository.Account(
            0,
            name,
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

  @Test
  void previewPolicyIsExplicitAndSuppressesLegacyEntryProposals() {
    var acc = account(at(ist(d, 20, 0)));
    var original = executionPolicy.get(acc.id());
    assertThat(original.tradingStyle()).isEqualTo(AccountExecutionPolicy.Style.SWING);
    assertThat(original.entrySource()).isEqualTo(AccountExecutionPolicy.EntrySource.LEGACY_SCREEN);
    assertThat(original.revision()).isZero();

    var preview =
        executionPolicy.change(
            acc.id(),
            AccountExecutionPolicy.Style.INTRADAY,
            AccountExecutionPolicy.EntrySource.RECOMMENDATION_PREVIEW,
            original.revision(),
            "policy-test");
    assertThat(preview.revision()).isEqualTo(1);
    assertThat(executionPolicy.get(acc.id())).isEqualTo(preview);
    assertThatThrownBy(() ->
            executionPolicy.change(
                acc.id(),
                AccountExecutionPolicy.Style.SWING,
                AccountExecutionPolicy.EntrySource.LEGACY_SCREEN,
                0,
                "policy-test"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("refresh and retry");
    var processed = at(ist(d, 20, 15)).process(acc.id(), d);
    assertThat(processed.entriesProposed()).isZero();
    assertThat(repo.orders(acc.id(), "PROPOSED", 10)).isEmpty();
    assertThat(at(ist(d, 20, 16)).autoApprove(acc.id())).isZero();
  }

  @Test
  void policyCannotChangeWhileLegacyOrderAwaitsDecision() {
    var acc = account(at(ist(d, 20, 0)));
    assertThat(at(ist(d, 20, 15)).process(acc.id(), d).entriesProposed()).isEqualTo(1);
    assertThatThrownBy(() ->
            executionPolicy.change(
                acc.id(),
                AccountExecutionPolicy.Style.INTRADAY,
                AccountExecutionPolicy.EntrySource.RECOMMENDATION_PREVIEW,
                0,
                "policy-test"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("open orders");
    assertThat(executionPolicy.get(acc.id()).revision()).isZero();
  }

  @Test
  void anAutonomousAccountApprovesItsOwnProposalsOnlyInsideTheWindow() {
    var acc = account(at(ist(d, 20, 0)));
    at(ist(d, 20, 15)).process(acc.id(), d);
    var buy = repo.orders(acc.id(), "PROPOSED", 10).get(0);

    assertThat(at(ist(d, 20, 16)).autoApprove(acc.id())).isZero();
    var sw = switches(ist(d, 20, 16));
    sw.setMaster(true, "owner", null);
    assertThat(at(ist(d, 20, 16)).autoApprove(acc.id())).isZero();
    sw.setAccount(acc.id(), true, "owner", null);

    // After 09:15 IST on the fill date nobody, autonomous or not, can approve it.
    assertThat(at(ist(n1, 9, 15)).autoApprove(acc.id())).isZero();
    assertThat(repo.order(buy.id()).orElseThrow().status()).isEqualTo("PROPOSED");

    assertThat(at(ist(d, 20, 16)).autoApprove(acc.id())).isEqualTo(1);
    var approved = repo.order(buy.id()).orElseThrow();
    assertThat(approved.status()).isEqualTo("APPROVED");
    assertThat(approved.decidedBy()).isEqualTo(PaperTradingService.AUTONOMOUS);
    assertThat(at(ist(d, 20, 17)).autoApprove(acc.id())).isZero();
  }

  @Test
  void aProcessedSessionIsRecordedPerAccountSoTheOtherAccountStaysDue() {
    // OM-27: the per-account lastProcessed is the ledger the scoped job relies on. Processing one
    // account must not mark the other account's session as done.
    var first = account(at(ist(d, 20, 0)));
    var second = named(at(ist(d, 20, 0)), "second");

    at(ist(d, 20, 15)).process(first.id(), d);

    assertThat(at(ist(d, 20, 16)).due(d))
        .extracting(PaperRepository.Account::id)
        .containsExactly(second.id());
    assertThat(repo.lastProcessed(first.id())).contains(d);
    assertThat(repo.lastProcessed(second.id())).isEmpty();
  }

  private PaperTradingService scopedAt(Instant now, PaperTestScope scope) {
    return new PaperTradingService(
        new PaperRepository(jdbc, scope),
        reader,
        provider,
        screener,
        calendar,
        new TransactionTemplate(transactions),
        jdbc,
        Clock.fixed(now, ZoneOffset.UTC),
        CostModel.zerodhaDelivery(),
        new com.auratrade.platform.audit.AuditLog(jdbc, Clock.fixed(now, ZoneOffset.UTC)),
        com.auratrade.paperbroker.RadarEntries.NONE,
        new PaperScopeGuard(scope));
  }

  @Test
  void theServiceRefusesSessionsOutsideTheWindowAndAfterItExpires() {
    // OM-27: the checks sit at the service boundary, so a direct call is refused too.
    var scoped = account(at(ist(d, 20, 0)));
    var scope = PaperTestScope.of(true, scoped.id(), d.toString(), n1.toString());
    bindScope(scoped.id(), scope);

    assertThatThrownBy(() -> scopedAt(ist(n1, 20, 15), scope).process(scoped.id(), n2))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("outside the paper-test window");
    assertThatThrownBy(() -> scopedAt(ist(n2, 10, 0), scope).process(scoped.id(), n1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("window has ended");
    assertThat(repo.lastProcessed(scoped.id())).isEmpty();
  }

  @Test
  void anAutonomousApprovalIsNotFilledUnderTheScope() {
    // An order the autonomy switch approved before the scope started must not fill under it.
    var acc = account(at(ist(d, 20, 0)));
    at(ist(d, 20, 15)).process(acc.id(), d);
    var buy = repo.orders(acc.id(), "PROPOSED", 10).get(0);
    var sw = switches(ist(d, 20, 16));
    sw.setMaster(true, "owner", null);
    sw.setAccount(acc.id(), true, "owner", null);
    assertThat(at(ist(d, 20, 16)).autoApprove(acc.id())).isEqualTo(1);
    assertThat(repo.order(buy.id()).orElseThrow().decidedBy())
        .isEqualTo(PaperTradingService.AUTONOMOUS);

    var scope = PaperTestScope.of(true, acc.id(), d.toString(), n3.toString());
    bindScope(acc.id(), scope);
    scopedAt(ist(n1, 20, 15), scope).process(acc.id(), n1);

    assertThat(repo.order(buy.id()).orElseThrow().status()).isEqualTo("APPROVED");
    assertThat(repo.positions(acc.id())).isEmpty();
  }

  @Test
  void theScopeStopsAutonomyAndOutOfWindowDecisionsAtTheServiceBoundary() {
    // OM-27: direct service calls are checked too, not only the HTTP layer.
    var acc = account(at(ist(d, 20, 0)));
    at(ist(d, 20, 15)).process(acc.id(), d);
    var buy = repo.orders(acc.id(), "PROPOSED", 10).get(0);
    var scope = PaperTestScope.of(true, acc.id(), n1.toString(), n3.toString());
    bindScope(acc.id(), scope);

    // Before the window opens: no decision, no processing, no approval.
    assertThatThrownBy(
            () -> scopedAt(ist(d, 20, 16), scope).decide(buy.id(), true, "param", "early"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("has not started");
    assertThatThrownBy(() -> scopedAt(ist(d, 20, 16), scope).process(acc.id(), d))
        .isInstanceOf(IllegalStateException.class);

    // Inside the window: autonomy never approves, and the autonomous path is a no-op.
    var sw = switches(ist(n1, 8, 0));
    sw.setMaster(true, "owner", null);
    sw.setAccount(acc.id(), true, "owner", null);
    assertThat(scopedAt(ist(n1, 8, 0), scope).autoApprove(acc.id())).isZero();
    assertThatThrownBy(() ->
            scopedAt(ist(n1, 8, 30), scope)
                .decide(buy.id(), true, PaperTradingService.AUTONOMOUS, "auto"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("autonomous decision");
    assertThat(repo.order(buy.id()).orElseThrow().status()).isEqualTo("PROPOSED");
  }

  @Test
  void theScopeRefusesOpeningAccountsAndReviewsOfOtherAccounts() {
    var acc = account(at(ist(d, 20, 0)));
    var scope = PaperTestScope.of(true, acc.id(), d.toString(), n3.toString());
    bindScope(acc.id(), scope);
    assertThatThrownBy(() -> named(scopedAt(ist(d, 20, 16), scope), "scope-blocked"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("opening accounts");
  }

  @Test
  void aScopedAccountWithoutTheEligibilityMarkerIsRefusedEverywhere() {
    // OM-27: an account that is not a dedicated paper-test account is refused, even when it exists.
    var unmarked = open(at(ist(d, 20, 0)), "unmarked");
    jdbc.sql("delete from paper_test_eligibility where account_id = :id")
        .param("id", unmarked.id())
        .update();
    var scope = PaperTestScope.of(true, unmarked.id(), d.toString(), n3.toString());
    assertThatThrownBy(() -> scopedAt(ist(d, 20, 15), scope).process(unmarked.id(), d))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("eligibility marker");
    assertThatThrownBy(() ->
            scopedAt(ist(d, 20, 15), scope)
                .resolveReview(999L, "NO_CORPORATE_ACTION", null, "p", "x"))
        .isInstanceOf(
            IllegalArgumentException
                .class); // not found: the eligibility check passes only for real accounts
    assertThat(at(ist(d, 20, 15)).paperTestEligible(unmarked.id())).isFalse();
  }

  @Test
  void revokingTheMarkerAbortsTheScopeAtOnceAndARevokedMarkerIsNotRegranted() {
    // OM-27: revocation is the abort, and it is terminal: admission refuses a new grant.
    var acc = account(at(ist(d, 20, 0)));
    var scope = PaperTestScope.of(true, acc.id(), d.toString(), n3.toString());
    bindScope(acc.id(), scope);
    var scopedRepo = new PaperRepository(jdbc, scope);
    var clock = Clock.fixed(ist(d, 20, 15), ZoneOffset.UTC);
    var markers =
        new com.auratrade.paperbroker.PaperTestMarkers(
            scopedRepo,
            new PaperScopeGuard(scope),
            new TransactionTemplate(transactions),
            new com.auratrade.platform.audit.AuditLog(jdbc, clock),
            clock);
    markers.revoke(acc.id(), "owner", "abort rehearsal");
    assertThat(scopedRepo.paperTestEligible(acc.id())).isFalse();
    assertThatThrownBy(() -> scopedAt(ist(d, 20, 15), scope).process(acc.id(), d))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("eligibility marker");
    assertThatThrownBy(() -> markers.grant(acc.id(), "owner", "re-grant after rehearsal"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("was revoked for this account");
  }

  private void bindScope(long accountId, PaperTestScope scope) {
    new PaperRepository(jdbc, scope).grantPaperTest(accountId, "test", "scope fixture");
  }

  @Test
  void theEligibilityMarkerCannotBeUpdated() {
    var acc = account(at(ist(d, 20, 0)));
    assertThatThrownBy(() ->
            jdbc.sql("update paper_test_eligibility set note = 'changed' where account_id = :id")
                .param("id", acc.id())
                .update())
        .hasMessageContaining("cannot be updated");
  }

  @Test
  void aScopedManualRoundTripFillsOnlyTheHumanApprovedBuy() {
    // OM-27 positive chain under the scope: data -> proposal -> manual approval -> simulated fill.
    var acc = account(at(ist(d, 20, 0)));
    var scope = PaperTestScope.of(true, acc.id(), d.toString(), n3.toString());
    bindScope(acc.id(), scope);
    // OM-27: a scoped account proposes only shares with a current provider mapping.
    storeProviderKey(
        jdbc.sql("select id from instrument where trading_symbol = 'ACME'")
            .query(Long.class)
            .single());

    var proposed = scopedAt(ist(d, 20, 15), scope).process(acc.id(), d);
    assertThat(proposed.entriesProposed()).isEqualTo(1);
    var buy = repo.orders(acc.id(), "PROPOSED", 10).get(0);

    scopedAt(ist(n1, 8, 30), scope).decide(buy.id(), true, "param", "manual approval");
    assertThat(repo.order(buy.id()).orElseThrow().decidedBy()).isEqualTo("param");

    var filled = scopedAt(ist(n1, 20, 15), scope).process(acc.id(), n1);
    assertThat(filled.filled()).isEqualTo(1);
    assertThat(repo.positions(acc.id())).hasSize(1);
    assertThat(repo.order(buy.id()).orElseThrow().status()).isEqualTo("FILLED");
  }

  @Test
  void aScopedRestartResumesFromItsLedgerAndNeverTouchesTheOtherAccount() {
    // OM-27: a restart (a new job instance) must pick up the scoped account's unprocessed sessions
    // from its own lastProcessed, even when the scoped watermark has moved past them, and must
    // never
    // process the other account.
    var scoped = account(at(ist(d, 20, 0)));
    var other = named(at(ist(d, 20, 0)), "other");
    var scope = PaperTestScope.of(true, scoped.id(), d.toString(), n3.toString());
    bindScope(scoped.id(), scope);
    var runs = new com.auratrade.platform.jobs.JobRunRepository(jdbc);
    var trigger = com.auratrade.platform.jobs.JobRunRepository.Trigger.SCHEDULE;
    // The EOD job has completed every session up to n3.
    runs.finish(
        runs.start(com.auratrade.marketdata.EodCandleJob.NAME, trigger, d, n3, ist(n3, 19, 0)),
        com.auratrade.platform.jobs.JobRunRepository.Status.SUCCEEDED,
        1,
        0,
        null,
        ist(n3, 19, 30));

    // Run 1 processes only session d, then the process stops (the "crash").
    var first = job(ist(d, 20, 15), scope, runs);
    var firstWindow = new com.auratrade.platform.jobs.ScheduledJob.JobWindow(d, d);
    first.execute(firstWindow);
    runs.finish(
        runs.start(PaperTradingJob.SCOPED_NAME, trigger, d, d, ist(d, 20, 15)),
        com.auratrade.platform.jobs.JobRunRepository.Status.PARTIAL,
        1,
        0,
        null,
        ist(d, 20, 16));
    // The watermark has moved past sessions n1 and n2 (a run that recorded them as done).
    runs.finish(
        runs.start(PaperTradingJob.SCOPED_NAME, trigger, n1, n3, ist(n1, 20, 15)),
        com.auratrade.platform.jobs.JobRunRepository.Status.PARTIAL,
        1,
        0,
        null,
        ist(n1, 20, 16));
    assertThat(repo.lastProcessed(scoped.id())).contains(d);

    // Restart: a new job instance plans from the scope's start, ignoring the watermark.
    var restarted = job(ist(n3, 20, 15), scope, runs);
    var window = restarted.plan(runs.lastCompletedWindowEnd(PaperTradingJob.SCOPED_NAME));
    assertThat(window).isPresent();
    assertThat(window.get().from()).isEqualTo(d);
    assertThat(window.get().to()).isEqualTo(n3);
    restarted.execute(window.get());

    assertThat(repo.lastProcessed(scoped.id())).contains(n3);
    assertThat(repo.lastProcessed(other.id())).isEmpty();
    assertThat(repo.orders(other.id(), null, 10)).isEmpty();
  }

  private PaperTradingJob job(
      Instant now, PaperTestScope scope, com.auratrade.platform.jobs.JobRunRepository runs) {
    return new PaperTradingJob(at(now), calendar, runs, switches(now), scope);
  }

  @Test
  void disablingAccountWithdrawsAutomaticApprovalAndPreventsStaleReapproval() {
    var buy = proposedBuy();
    var sw = switches(ist(n1, 8, 0));
    sw.setMaster(true, "owner", null);
    sw.setAccount(buy.accountId(), true, "owner", null);
    assertThat(at(ist(n1, 8, 0)).autoApprove(buy.accountId())).isEqualTo(1);
    sw.setAccount(buy.accountId(), false, "owner", null);
    assertThat(repo.order(buy.id()).orElseThrow().status()).isEqualTo("PROPOSED");
    assertThat(repo.order(buy.id()).orElseThrow().decidedBy()).isNull();
    assertThat(at(ist(n1, 8, 1)).autoApprove(buy.accountId())).isZero();
    assertThat(at(ist(n1, 9, 16)).fillDuringSession(buy.id(), n1, opening(n1), null)).isFalse();
    assertThat(repo.positions(buy.accountId())).isEmpty();
    // Manual approval is still a separate explicit decision.
    at(ist(n1, 8, 2)).decide(buy.id(), true, "owner", null);
    assertThat(at(ist(n1, 9, 16)).fillDuringSession(buy.id(), n1, opening(n1), null)).isTrue();
  }

  @Test
  void staleAutomaticApprovalCannotFillWithMasterOffEvenWithoutEventListener() {
    var buy = proposedBuy();
    var sw = switches(ist(n1, 8, 0));
    sw.setMaster(true, "owner", null);
    sw.setAccount(buy.accountId(), true, "owner", null);
    assertThat(at(ist(n1, 8, 0)).autoApprove(buy.accountId())).isEqualTo(1);
    // This fixture intentionally omits the platform event listener to exercise the fill fence.
    sw.setMaster(false, "owner", null);
    assertThat(at(ist(n1, 9, 16)).fillDuringSession(buy.id(), n1, opening(n1), null)).isFalse();
    assertThat(at(ist(n1, 20, 15)).process(buy.accountId(), n1).filled()).isZero();
    assertThat(repo.positions(buy.accountId())).isEmpty();
  }

  @Test
  void aFullRoundTripNeedsAHumanApprovalAtEachStep() {
    var acc = account(at(ist(d, 20, 0)));

    // Session D: the breakout is proposed as a BUY for the next session.
    var r1 = at(ist(d, 20, 15)).process(acc.id(), d);
    assertThat(r1.entriesProposed()).isEqualTo(1);
    var buy = repo.orders(acc.id(), "PROPOSED", 10).get(0);
    assertThat(buy.side()).isEqualTo("BUY");
    assertThat(buy.fillDate()).isEqualTo(n1);
    assertThat(buy.stopPrice()).isLessThan(new BigDecimal("105"));
    var snapshot =
        jdbc.sql(
                """
                select schema_version, signal_date, fill_date, payload
                from paper_signal_snapshot where paper_order_id = :order
                """)
            .param("order", buy.id())
            .query((rs, n) ->
                new Object[] {
                  rs.getString(1),
                  rs.getObject(2, LocalDate.class),
                  rs.getObject(3, LocalDate.class),
                  rs.getString(4)
                })
            .single();
    assertThat(snapshot[0]).isEqualTo("ohlcv-v1");
    assertThat(snapshot[1]).isEqualTo(d);
    assertThat(snapshot[2]).isEqualTo(n1);
    assertThat(snapshot[3].toString()).contains("rsi14", "volumeRatio20", "marketRegime");
    var persistedSnapshot = repo.signalSnapshots(acc.id()).get(0);
    assertThat(persistedSnapshot.orderId()).isEqualTo(buy.id());
    assertThat(persistedSnapshot.schemaVersion()).isEqualTo("ohlcv-v1");
    assertThat(persistedSnapshot.tradeId()).isNull();

    // Too late: after 09:15 IST on the fill date the window is closed.
    assertThatThrownBy(() -> at(ist(n1, 9, 15)).decide(buy.id(), true, "param", null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("window closed");
    at(ist(n1, 8, 30)).decide(buy.id(), true, "param", "looks fine");

    // Session N1: the approved BUY fills at the open plus 5 bps.
    var r2 = at(ist(n1, 20, 15)).process(acc.id(), n1);
    assertThat(r2.filled()).isEqualTo(1);
    var position = repo.positions(acc.id()).get(0);
    BigDecimal entry =
        new BigDecimal("105").multiply(new BigDecimal("1.0005")).setScale(4, RoundingMode.HALF_UP);
    assertThat(position.entryPrice()).isEqualByComparingTo(entry);
    BigDecimal value =
        entry.multiply(BigDecimal.valueOf(position.quantity())).setScale(2, RoundingMode.HALF_UP);
    BigDecimal cashAfterBuy =
        new BigDecimal("1000000")
            .subtract(value)
            .subtract(CostModel.zerodhaDelivery().buyCost(value));
    assertThat(repo.account(acc.id()).orElseThrow().cash())
        .isEqualByComparingTo(cashAfterBuy.setScale(2, RoundingMode.HALF_UP));

    // Session N2: the low breaches the stop, so a SELL is proposed for N3.
    var r3 = at(ist(n2, 20, 15)).process(acc.id(), n2);
    assertThat(r3.exitsProposed()).isEqualTo(1);
    var sell =
        repo.orders(acc.id(), "PROPOSED", 10).stream()
            .filter(o -> o.side().equals("SELL"))
            .findFirst()
            .orElseThrow();
    assertThat(sell.reason()).isEqualTo("STOP");
    at(ist(n3, 9, 0)).decide(sell.id(), true, "param", null);

    // Session N3: the SELL fills at the open minus 5 bps and the trade is journalled.
    at(ist(n3, 20, 15)).process(acc.id(), n3);
    assertThat(repo.positions(acc.id())).isEmpty();
    var trade = repo.trades(acc.id()).get(0);
    BigDecimal exit =
        new BigDecimal("95").multiply(new BigDecimal("0.9995")).setScale(4, RoundingMode.HALF_UP);
    assertThat(trade.exitPrice()).isEqualByComparingTo(exit);
    assertThat(trade.exitReason()).isEqualTo("STOP");
    Long linkedTrade =
        jdbc.sql("select paper_trade_id from paper_signal_snapshot where paper_order_id = :order")
            .param("order", buy.id())
            .query(Long.class)
            .single();
    assertThat(linkedTrade).isEqualTo(trade.id());
    var linkedSnapshot = repo.signalSnapshots(acc.id()).get(0);
    assertThat(linkedSnapshot.tradeId()).isEqualTo(trade.id());
    assertThat(linkedSnapshot.linkedAt()).isNotNull();
    BigDecimal proceeds =
        exit.multiply(BigDecimal.valueOf(position.quantity())).setScale(2, RoundingMode.HALF_UP);
    BigDecimal sellCost = CostModel.zerodhaDelivery().sellCost(proceeds);
    BigDecimal expectedPnl =
        proceeds
            .subtract(value)
            .subtract(sellCost)
            .subtract(position.entryCosts())
            .setScale(2, RoundingMode.HALF_UP);
    assertThat(trade.netPnl()).isEqualByComparingTo(expectedPnl);
    assertThat(repo.account(acc.id()).orElseThrow().cash())
        .isEqualByComparingTo(
            cashAfterBuy.add(proceeds).subtract(sellCost).setScale(2, RoundingMode.HALF_UP));
  }

  @Test
  void undecidedProposalsExpireAndNothingIsBought() {
    var acc = account(at(ist(d, 20, 0)));
    at(ist(d, 20, 15)).process(acc.id(), d);

    var r = at(ist(n1, 20, 15)).process(acc.id(), n1);

    assertThat(r.expired()).isEqualTo(1);
    assertThat(r.filled()).isZero();
    assertThat(repo.positions(acc.id())).isEmpty();
    assertThat(repo.orders(acc.id(), "EXPIRED", 10)).hasSize(1);
    assertThat(repo.signalSnapshots(acc.id())).hasSize(1);
    assertThat(repo.signalSnapshots(acc.id()).get(0).tradeId()).isNull();
  }

  private PaperRepository.Order proposedBuy() {
    var acc = account(at(ist(d, 20, 0)));
    at(ist(d, 20, 15)).process(acc.id(), d);
    return repo.orders(acc.id(), "PROPOSED", 10).get(0);
  }

  @Test
  void aProposalCarriesItsReferencePriceAndDeadline() {
    var buy = proposedBuy();

    assertThat(buy.referencePrice()).isNotNull().isPositive();
    assertThat(buy.decideBy()).isEqualTo(ist(n1, 9, 15));
    assertThat(buy.approvedQuantity()).isNull();
  }

  @Test
  void aBuyApprovedForFewerSharesFillsOnlyThose() {
    var buy = proposedBuy();
    long fewer = buy.quantity() / 2;

    var approved = at(ist(n1, 8, 0)).decide(buy.id(), true, "param", "half size", fewer, null);
    at(ist(n1, 20, 15)).process(buy.accountId(), n1);

    assertThat(approved.approvedQuantity()).isEqualTo(fewer);
    assertThat(approved.quantity()).isEqualTo(buy.quantity()); // the proposal is kept
    assertThat(repo.positions(buy.accountId()).get(0).quantity()).isEqualTo(fewer);
  }

  @Test
  void aBuyCannotBeApprovedForMoreThanProposedNorASellResized() {
    var buy = proposedBuy();
    var paper = at(ist(n1, 8, 0));

    assertThatThrownBy(() -> paper.decide(buy.id(), true, "param", null, buy.quantity() + 1, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("1 to " + buy.quantity());
    assertThatThrownBy(() -> paper.decide(buy.id(), false, "param", null, 1L, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(repo.order(buy.id()).orElseThrow().status()).isEqualTo("PROPOSED");
  }

  @Test
  void aSessionLimitWithoutAQualifiedTradeIsUnfilledAtReconciliation() {
    var buy = proposedBuy(); // the next open is 105
    at(ist(n1, 8, 0)).decide(buy.id(), true, "param", null, null, new BigDecimal("104.50"));

    var r = at(ist(n1, 20, 15)).process(buy.accountId(), n1);

    assertThat(r.unfilled()).isEqualTo(1);
    assertThat(repo.positions(buy.accountId())).isEmpty();
    var o = repo.order(buy.id()).orElseThrow();
    assertThat(o.status()).isEqualTo("UNFILLED");
    assertThat(o.statusNote()).contains("no qualifying live limit fill");
  }

  @Test
  void aLiveLimitRejectsStaleAndAboveLimitPricesThenFillsOnlyOnce() {
    var buy = proposedBuy();
    at(ist(n1, 10, 0)).decide(buy.id(), true, "param", null, null, new BigDecimal("104.50"));
    Instant now = ist(n1, 10, 1);
    var paper = at(now);
    var open = opening(n1);
    var old =
        new LiveMarketTick(
            buy.instrumentId(),
            "test",
            now.minusSeconds(61),
            now.minusSeconds(61),
            now,
            104.0,
            null);
    var above =
        new LiveMarketTick(
            buy.instrumentId(), "test", now.minusSeconds(2), now.minusSeconds(2), now, 105.0, null);
    var eligible =
        new LiveMarketTick(
            buy.instrumentId(), "test", now.minusSeconds(1), now.minusSeconds(1), now, 104.0, null);
    assertThat(paper.fillDuringSession(buy.id(), n1, open, old)).isFalse();
    assertThat(paper.fillDuringSession(buy.id(), n1, open, above)).isFalse();
    assertThat(repo.positions(buy.accountId())).isEmpty();
    assertThat(paper.fillDuringSession(buy.id(), n1, open, eligible)).isTrue();
    assertThat(paper.fillDuringSession(buy.id(), n1, open, eligible)).isFalse();
    var booked = repo.order(buy.id()).orElseThrow();
    assertThat(booked.sessionLimit()).isTrue();
    assertThat(booked.filledAt()).isEqualTo(now);
    assertThat(booked.fillBasis()).isEqualTo("LIVE_LIMIT_TRADE");
    assertThat(repo.positions(buy.accountId()))
        .singleElement()
        .satisfies(position -> assertThat(position.entryPrice()).isEqualByComparingTo("104.0520"));
    assertThat(at(ist(n1, 20, 15)).process(buy.accountId(), n1).filled()).isZero();
  }

  @Test
  void autonomousApprovalBecomesAHoldingDuringTheSessionAndReconcilesOnce() {
    var buy = proposedBuy();
    var sw = switches(ist(n1, 8, 0));
    sw.setMaster(true, "owner", null);
    sw.setAccount(buy.accountId(), true, "owner", null);
    assertThat(at(ist(n1, 8, 0)).autoApprove(buy.accountId())).isEqualTo(1);
    Instant now = ist(n1, 9, 16);
    var paper = at(now);
    assertThat(paper.fillDuringSession(buy.id(), n1, opening(d), null)).isFalse();
    jdbc.sql(
            """
            insert into instrument_provider_key
                (provider, provider_key, instrument_id, first_seen_on, last_seen_on)
            values (:provider, 'ACME-test', :instrument, :date, :date)
            """)
        .param("provider", provider.name())
        .param("instrument", buy.instrumentId())
        .param("date", d)
        .update();
    var feed =
        mock(MarketDataProvider.class, withSettings().extraInterfaces(SessionBarProvider.class));
    when(feed.name()).thenReturn(provider.name());
    var snapshots = (SessionBarProvider) feed;
    when(snapshots.maxKeysPerCall()).thenReturn(20);
    when(snapshots.latestSessionBars(List.of("ACME-test")))
        .thenReturn(Map.of("ACME-test", opening(n1)));
    new PaperSessionFills(
            repo, paper, feed, calendar, Clock.fixed(now, ZoneOffset.UTC), PaperTestScope.OFF)
        .fillApproved();
    var booked = repo.order(buy.id()).orElseThrow();
    assertThat(booked.status()).isEqualTo("FILLED");
    assertThat(booked.filledAt()).isEqualTo(now);
    assertThat(booked.fillBasis()).isEqualTo("SESSION_OPEN_SNAPSHOT");
    assertThat(repo.positions(buy.accountId())).hasSize(1);
    var activity =
        new com.auratrade.platform.audit.AuditLog(jdbc, Clock.fixed(now, ZoneOffset.UTC));
    assertThat(activity.paperActivity(buy.accountId(), n1))
        .extracting(com.auratrade.platform.audit.AuditLog.Entry::action)
        .contains("PAPER_EVALUATED", "ORDER_APPROVED", "ORDER_FILLED");
    assertThat(activity.paperActivity(buy.accountId(), n1.minusYears(20))).isEmpty();
    assertThat(repo.activityOrders(buy.accountId(), n1))
        .singleElement()
        .satisfies(order -> assertThat(order.id()).isEqualTo(buy.id()));
    assertThat(repo.positionPlans(buy.accountId()))
        .singleElement()
        .satisfies(plan -> {
          assertThat(plan.entryReference()).isEqualByComparingTo(buy.referencePrice());
          assertThat(plan.entryFilledAt()).isEqualTo(now);
          assertThat(plan.exitStatus()).isNull();
        });
    BigDecimal cash = repo.account(buy.accountId()).orElseThrow().cash();
    assertThat(at(ist(n1, 20, 15)).process(buy.accountId(), n1).filled()).isZero();
    assertThat(repo.account(buy.accountId()).orElseThrow().cash()).isEqualByComparingTo(cash);

    at(ist(n2, 20, 15)).process(buy.accountId(), n2);
    var sell = repo.orders(buy.accountId(), "PROPOSED", 10).getFirst();
    assertThat(sell.side()).isEqualTo("SELL");
    at(ist(n3, 8, 0)).decide(sell.id(), true, "tester", null, null, new BigDecimal("94"));
    assertThat(repo.positionPlans(buy.accountId()))
        .singleElement()
        .satisfies(plan -> {
          assertThat(plan.exitReference()).isEqualByComparingTo(sell.referencePrice());
          assertThat(plan.exitLimit()).isEqualByComparingTo("94");
          assertThat(plan.exitStatus()).isEqualTo("APPROVED");
        });
    Instant exitAt = ist(n3, 9, 17);
    Instant observed = exitAt.minusSeconds(1);
    var quote =
        new LiveMarketTick(sell.instrumentId(), "ACME-test", observed, observed, exitAt, 96, null);
    var exitOpen =
        Candle.daily(
            n3,
            new BigDecimal("95"),
            new BigDecimal("96"),
            new BigDecimal("94"),
            new BigDecimal("95"),
            10_000);
    assertThat(at(exitAt).fillDuringSession(sell.id(), n3, exitOpen, quote)).isTrue();
    assertThat(activity.paperActivity(buy.accountId(), n3))
        .filteredOn(event -> event.action().equals("ORDER_FILLED") && event.at().equals(exitAt))
        .singleElement()
        .satisfies(event ->
            assertThat(event.details())
                .containsEntry("side", "SELL")
                .containsKeys("tradeId", "quantity", "netPnl", "observedAt"));
    assertThat(repo.positions(buy.accountId())).isEmpty();
    assertThat(repo.trades(buy.accountId()))
        .singleElement()
        .satisfies(trade -> assertThat(trade.exitPrice()).isEqualByComparingTo("95.9520"));
    Clock valuationClock = Clock.fixed(exitAt, ZoneOffset.UTC);
    var valuation =
        new PaperLiveValuationService(
            repo, new LiveQuoteCache(valuationClock), valuationClock, reader, provider, calendar);
    assertThat(valuation.history(buy.accountId()))
        .singleElement()
        .satisfies(trade -> {
          assertThat(trade.proposedEntryReference()).isEqualByComparingTo(buy.referencePrice());
          assertThat(trade.approvedExitLimit()).isEqualByComparingTo("94");
          assertThat(trade.entryFilledAt()).isEqualTo(now);
          assertThat(trade.exitFilledAt()).isEqualTo(exitAt);
          assertThat(trade.exitDayPnl()).isPositive();
          assertThat(trade.exitDayReturnPct()).isPositive();
          assertThat(trade.totalReturnPct()).isNegative();
        });
    assertThat(at(ist(n3, 20, 15)).process(buy.accountId(), n3).filled()).isZero();
  }

  @Test
  void authorizedPlanBooksATargetAndThenAStopWithLinkedPaperActivity() {
    long baseline =
        jdbc.sql("select coalesce(max(id), 0) from audit_event").query(Long.class).single();
    var buy = proposedBuy();
    long run = storePlan(buy.instrumentId(), plan(TradePlan.EntryType.BUY_STOP, false));
    var approval = at(ist(n1, 8, 0));
    assertThat(approval.strategyChoices(buy.id()))
        .singleElement()
        .satisfies(choice -> {
          assertThat(choice.runId()).isEqualTo(run);
          assertThat(choice.version()).isEqualTo("1.0.0");
          assertThat(choice.maxShares()).isGreaterThanOrEqualTo(10);
        });
    assertThatThrownBy(() -> approval.decide(buy.id(), true, "owner", null, 10L, null, run + 1))
        .isInstanceOf(IllegalArgumentException.class);
    approval.decide(buy.id(), true, "owner", "Authorize the exact swing plan", 10L, null, run);
    storeProviderKey(buy.instrumentId());
    assertThat(repo.sessionOrders(n1, provider.name()))
        .singleElement()
        .satisfies(row -> assertThat(row.buyTrigger()).isEqualByComparingTo("106"));
    Instant entryTime = ist(n1, 10, 0);
    var entry = at(entryTime);
    assertThat(entry.fillDuringSession(buy.id(), n1, opening(n1), null)).isFalse();
    assertThat(
            entry.fillDuringSession(
                buy.id(), n1, opening(n1), liveTrade(buy.instrumentId(), 110, entryTime, 2)))
        .isFalse();
    var qualifying = liveTrade(buy.instrumentId(), 106, entryTime, 1);
    assertThat(entry.fillDuringSession(buy.id(), n1, opening(n1), qualifying)).isTrue();
    assertThat(entry.fillDuringSession(buy.id(), n1, opening(n1), qualifying)).isFalse();
    assertThat(entry.watchedPlanPositions(n1))
        .singleElement()
        .satisfies(watch -> assertThat(watch.target()).isEqualByComparingTo("111"));

    Instant targetTime = ist(n1, 10, 5);
    var target = at(targetTime);
    target.fillStrategyExits(
        buy.id(), n1, "ACME-test", opening(n1), liveTrade(buy.instrumentId(), 112, targetTime, 61));
    assertThat(repo.positions(buy.accountId()))
        .singleElement()
        .satisfies(position -> assertThat(position.quantity()).isEqualTo(10));
    var hitTarget = liveTrade(buy.instrumentId(), 112, targetTime, 1);
    target.fillStrategyExits(buy.id(), n1, "ACME-test", opening(n1), hitTarget);
    target.fillStrategyExits(buy.id(), n1, "ACME-test", opening(n1), hitTarget);
    assertThat(repo.positions(buy.accountId()))
        .singleElement()
        .satisfies(position -> assertThat(position.quantity()).isEqualTo(5));

    Instant stopTime = ist(n1, 10, 6);
    var stop = at(stopTime);
    var hitStop = liveTrade(buy.instrumentId(), 99, stopTime, 1);
    var f1 =
        java.util.concurrent.CompletableFuture.runAsync(
            () -> stop.fillStrategyExits(buy.id(), n1, "ACME-test", opening(n1), hitStop));
    var f2 =
        java.util.concurrent.CompletableFuture.runAsync(
            () -> stop.fillStrategyExits(buy.id(), n1, "ACME-test", opening(n1), hitStop));
    java.util.concurrent.CompletableFuture.allOf(f1, f2).join();
    assertThat(repo.positions(buy.accountId())).isEmpty();
    assertThat(repo.trades(buy.accountId()))
        .hasSize(2)
        .allSatisfy(trade -> assertThat(trade.quantity()).isEqualTo(5));
    assertThat(repo.trades(buy.accountId()))
        .extracting(PaperRepository.Trade::exitReason)
        .containsExactlyInAnyOrder("TARGET", "STOP");
    assertThat(
            repo.trades(buy.accountId()).stream()
                .filter(t -> t.exitReason().equals("STOP"))
                .findFirst()
                .orElseThrow()
                .exitPrice())
        .isEqualByComparingTo("98.9505");
    var activity =
        new com.auratrade.platform.audit.AuditLog(jdbc, Clock.fixed(stopTime, ZoneOffset.UTC));
    assertThat(
            activity.paperActivity(buy.accountId(), n1).stream()
                .filter(event -> event.id() > baseline && event.action().equals("ORDER_FILLED")))
        .extracting(event -> event.details().get("basis"))
        .containsExactlyInAnyOrder("STRATEGY_ENTRY_TRADE", "STRATEGY_TARGET", "STRATEGY_STOP");
    var performance =
        new PaperPerformanceService(
                repo, reader, provider, screener, Clock.fixed(stopTime, ZoneOffset.UTC))
            .performance(buy.accountId());
    assertThat(performance.criteria())
        .filteredOn(criterion -> criterion.id().equals("decided-before-open"))
        .singleElement()
        .satisfies(criterion ->
            assertThat(criterion.current())
                .isEqualTo("1 of 1 decided in time · 2 exits covered by entry approvals"));
  }

  @Test
  void anExplicitPlanOnAnAutonomousAccountUsesTheCompletedCloseAndNextEligibleOpen() {
    var buy = proposedBuy();
    long run = storePlan(buy.instrumentId(), plan(TradePlan.EntryType.NEXT_OPEN, true));
    var sw = switches(ist(n1, 8, 0));
    sw.setMaster(true, "owner", null);
    sw.setAccount(buy.accountId(), true, "owner", null);
    at(ist(n1, 8, 1)).decide(buy.id(), true, "owner", null, 10L, null, run);
    assertThat(at(ist(n1, 9, 16)).fillDuringSession(buy.id(), n1, opening(n1), null)).isTrue();
    storeProviderKey(buy.instrumentId());
    Instant midday = ist(n1, 12, 0);
    at(midday)
        .fillStrategyExits(
            buy.id(), n1, "ACME-test", opening(n1), liveTrade(buy.instrumentId(), 104, midday, 1));
    assertThat(repo.positions(buy.accountId())).hasSize(1);
    assertThat(repo.trades(buy.accountId())).isEmpty();

    Instant afterClose = ist(n1, 20, 15);
    assertThat(at(afterClose).process(buy.accountId(), n1).exitsProposed()).isZero();
    var activity =
        new com.auratrade.platform.audit.AuditLog(jdbc, Clock.fixed(afterClose, ZoneOffset.UTC));
    assertThat(activity.paperActivity(buy.accountId(), n1))
        .extracting(com.auratrade.platform.audit.AuditLog.Entry::action)
        .contains("PAPER_TRIGGERED");
    var exit = at(ist(n2, 9, 16));
    jdbc.sql("update paper_account set status = 'PAUSED' where id = :id")
        .param("id", buy.accountId())
        .update();
    exit.fillStrategyExits(buy.id(), n2, "ACME-test", opening(n2), null);
    assertThat(repo.positions(buy.accountId())).hasSize(1);
    jdbc.sql("update paper_account set status = 'ACTIVE' where id = :id")
        .param("id", buy.accountId())
        .update();
    exit.fillStrategyExits(buy.id(), n2, "ACME-test", opening(n1), null);
    assertThat(repo.positions(buy.accountId())).hasSize(1);
    exit.fillStrategyExits(buy.id(), n2, "ACME-test", opening(n2), null);
    assertThat(repo.positions(buy.accountId())).isEmpty();
    assertThat(repo.trades(buy.accountId()))
        .singleElement()
        .satisfies(trade -> {
          assertThat(trade.exitReason()).isEqualTo("INVALIDATED");
          assertThat(trade.quantity()).isEqualTo(10);
          assertThat(trade.exitPrice()).isEqualByComparingTo("104.9475");
        });
  }

  @Test
  void buyStopEntryWaitsAcrossItsApprovedWindowWithoutReconstructingAFillFromDailyHigh() {
    var buy = proposedBuy();
    long run = storePlan(buy.instrumentId(), plan(TradePlan.EntryType.BUY_STOP, false));
    at(ist(n1, 8, 0)).decide(buy.id(), true, "owner", null, 10L, null, run);
    storeProviderKey(buy.instrumentId());
    assertThat(at(ist(n1, 20, 15)).process(buy.accountId(), n1).filled()).isZero();
    assertThat(repo.order(buy.id()).orElseThrow().status()).isEqualTo("APPROVED");
    assertThat(repo.activityOrders(buy.accountId(), n2))
        .extracting(PaperRepository.Order::id)
        .contains(buy.id());
    assertThat(repo.hasOpenOrder(buy.accountId(), buy.instrumentId(), n2)).isTrue();
    Instant time = ist(n2, 10, 0);
    var paper = at(time);
    assertThat(
            paper.fillDuringSession(
                buy.id(), n2, opening(n2), liveTrade(buy.instrumentId(), 106, time, 1)))
        .isTrue();
    assertThat(repo.order(buy.id()).orElseThrow().fillDate()).isEqualTo(n2);
    assertThat(repo.linkedActivityOrders(buy.accountId(), n2, List.of(buy.id())))
        .extracting(PaperRepository.Order::id)
        .containsExactly(buy.id());
    assertThat(repo.linkedActivityOrders(buy.accountId(), n1, List.of(buy.id()))).isEmpty();
    assertThat(repo.linkedActivityOrders(buy.accountId() + 10000, n2, List.of(buy.id()))).isEmpty();
    var afterFill =
        new com.auratrade.platform.audit.AuditLog(jdbc, Clock.fixed(time, ZoneOffset.UTC));
    assertThat(afterFill.paperActivity(buy.accountId(), n2))
        .anySatisfy(event -> {
          assertThat(event.action()).isEqualTo("PAPER_EVALUATED");
          assertThat(event.details()).containsEntry("session", d.toString());
        });
    assertThat(paper.process(buy.accountId(), n2).filled()).isZero();
    var log = new com.auratrade.platform.audit.AuditLog(jdbc, Clock.fixed(time, ZoneOffset.UTC));
    assertThat(log.paperActivity(buy.accountId(), n1))
        .anySatisfy(event -> {
          assertThat(event.action()).isEqualTo("ORDER_APPROVED");
          assertThat(event.details()).containsEntry("strategyRunId", (int) run);
        });
    assertThat(repo.positions(buy.accountId()))
        .singleElement()
        .satisfies(p -> assertThat(p.entryDate()).isEqualTo(n2));
  }

  @Test
  void journalsQuoteFeedRecoveryAndOverdueEvaluationOncePerState() {
    var account = account(at(ist(d, 19, 0)));
    long after =
        jdbc.sql("select coalesce(max(id), 0) from audit_event").query(Long.class).single();
    var feed = mock(com.auratrade.marketdata.UpstoxMarketDataFeedClient.class);
    var stale = mock(com.auratrade.marketdata.UpstoxMarketDataFeedClient.FeedStatus.class);
    var streaming = mock(com.auratrade.marketdata.UpstoxMarketDataFeedClient.FeedStatus.class);
    when(stale.state()).thenReturn("CONNECTED_STALE");
    when(streaming.state()).thenReturn("STREAMING");
    when(feed.status()).thenReturn(stale, stale, streaming, streaming);
    Instant start = ist(n1, 9, 16);
    var clock1 = Clock.fixed(start, ZoneOffset.UTC);
    var audit = new com.auratrade.platform.audit.AuditLog(jdbc, clock1);
    var runs = new com.auratrade.platform.jobs.JobRunRepository(jdbc);
    var journal =
        new PaperActivityJournal(
            calendar,
            repo,
            feed,
            runs,
            jdbc,
            audit,
            transactions,
            clock1,
            new PaperScopeGuard(PaperTestScope.OFF));
    journal.observe();
    journal.observe();

    // A catch-up finishes before the next observation in the same market session.
    at(start.plusSeconds(2)).process(account.id(), d);
    var clock2 = Clock.fixed(start.plusSeconds(3), ZoneOffset.UTC);
    var laterAudit = new com.auratrade.platform.audit.AuditLog(jdbc, clock2);
    var afterRestart =
        new PaperActivityJournal(
            calendar,
            repo,
            feed,
            runs,
            jdbc,
            laterAudit,
            transactions,
            clock2,
            new PaperScopeGuard(PaperTestScope.OFF));
    afterRestart.observe();
    afterRestart.observe();

    assertThat(
            laterAudit.paperActivity(account.id(), n1).stream()
                .filter(event -> event.id() > after && "PAPER_RUNTIME".equals(event.action())))
        .extracting(event -> event.details().get("status"))
        .containsExactlyInAnyOrder("CONNECTED_STALE", "STREAMING", "MISSED", "RECOVERED");
    assertThat(laterAudit.paperActivity(account.id() + 10000, n1)).isEmpty();
  }

  private static TradePlan plan(TradePlan.EntryType entry, boolean invalidate) {
    return new TradePlan(
        new TradePlan.Entry(entry, BigDecimal.valueOf(106), BigDecimal.valueOf(108), 2),
        BigDecimal.valueOf(101),
        "fixture initial stop",
        List.of(new TradePlan.Target(BigDecimal.ONE, new BigDecimal("0.5"))),
        new TradePlan.TrailingRule.None(),
        invalidate
            ? new TradePlan.Invalidation.CloseBelow(new BigDecimal("106.50"), "close lost support")
            : new TradePlan.Invalidation.None(),
        5);
  }

  private long storePlan(long instrumentId, TradePlan plan) {
    jdbc.sql(
            """
            insert into strategy_version
              (strategy_id, version, name, description, descriptor, parameters, registered_at)
            values ('paper-fixture', '1.0.0', 'Fixture', 'Tests', '{"style":"SWING"}', '{}', :completed)
            """)
        .param("completed", java.sql.Timestamp.from(ist(d, 17, 0)))
        .update();
    long run =
        jdbc.sql(
                """
                insert into strategy_run
                  (strategy_id, strategy_version, session_date, status, provider, universe_scope,
                   universe_count, universe_hash, data_as_of, regime_read_seq, canonical_inputs, input_hash,
                   idempotency_key, evaluation_count, covered_count, passed_count, partial_count, failed_count,
                   not_evaluated_count, skipped_count, error_count, coverage_pct, app_version, started_at,
                   completed_at)
                values ('paper-fixture', '1.0.0', :date, 'COMPLETED', :provider, 'ALL_EQ',
                  1, repeat('0', 64), :date, 0, '{}', repeat('0', 64), repeat('1', 64),
                  1, 1, 1, 0, 0, 0, 0, 0, 100, 'fixture', :completed, :completed)
                returning id
                """)
            .param("date", d)
            .param("provider", provider.name())
            .param("completed", java.sql.Timestamp.from(ist(d, 17, 0)))
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into strategy_evaluation
              (run_id, instrument_id, symbol, evaluation_status, score, explanation, trade_plan)
            values (:run, :instrument, 'ACME', 'PASSED', 85, 'fixture', cast(:plan as jsonb))
            """)
        .param("run", run)
        .param("instrument", instrumentId)
        .param(
            "plan",
            tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(plan))
        .update();
    return run;
  }

  private void storeProviderKey(long instrumentId) {
    jdbc.sql(
            """
            insert into instrument_provider_key
              (provider, provider_key, instrument_id, first_seen_on, last_seen_on)
            values (:provider, 'ACME-test', :instrument, :date, :date)
            """)
        .param("provider", provider.name())
        .param("instrument", instrumentId)
        .param("date", d)
        .update();
  }

  private static LiveMarketTick liveTrade(
      long instrument, double price, Instant now, long ageSeconds) {
    Instant observed = now.minusSeconds(ageSeconds);
    return new LiveMarketTick(instrument, "ACME-test", observed, observed, now, price, null);
  }

  private static Candle opening(LocalDate date) {
    return Candle.daily(
        date,
        new BigDecimal("105"),
        new BigDecimal("106"),
        new BigDecimal("104"),
        new BigDecimal("105"),
        10_000);
  }

  @Test
  void aBulkDecisionReportsEachOrderOnItsOwn() {
    var buy = proposedBuy();

    var outcomes = at(ist(n1, 8, 0)).decideAll(List.of(buy.id(), 999_999L), true, "param", "batch");

    assertThat(outcomes).hasSize(2);
    assertThat(outcomes.get(0).ok()).isTrue();
    assertThat(outcomes.get(0).order().status()).isEqualTo("APPROVED");
    assertThat(outcomes.get(1).ok()).isFalse();
    assertThat(outcomes.get(1).error()).contains("no order 999999");
  }

  // ---- corporate-action guard (R0-02)

  private long acmeId() {
    return jdbc.sql("select id from instrument where trading_symbol = 'ACME'")
        .query(Long.class)
        .single();
  }

  private void replace(LocalDate date, String o, String h, String l, String c) {
    jdbc.sql("delete from candle where instrument_id = :id and ts = :ts")
        .param("id", acmeId())
        .param("ts", Timestamp.from(date.atStartOfDay(MarketZones.IST).toInstant()))
        .update();
    candle(acmeId(), date, o, h, l, c, 400_000);
  }

  /** Proposes on D, approves, fills on N1; returns the account id and the position. */
  private PaperRepository.Position held() {
    var buy = proposedBuy();
    at(ist(n1, 8, 0)).decide(buy.id(), true, "param", null);
    at(ist(n1, 20, 15)).process(buy.accountId(), n1);
    return repo.positions(buy.accountId()).get(0);
  }

  @Test
  void aSplitGapOpensAReviewInsteadOfAStopAndKeepsThePreGapMark() {
    var p = held();
    replace(n2, "53", "54", "52", "53"); // 1:2 split: open halves from N1's close of 106

    var r = at(ist(n2, 20, 15)).process(p.accountId(), n2);

    assertThat(r.exitsProposed()).isZero();
    assertThat(r.reviewsOpened()).isEqualTo(1);
    assertThat(repo.orders(p.accountId(), "PROPOSED", 10)).isEmpty();
    var review = repo.reviews(p.accountId(), "OPEN").get(0);
    assertThat(review.previousClose()).isEqualByComparingTo("106");
    assertThat(review.nearestRatio()).isEqualTo("bonus 1:1 or split 1:2");
    // Marked at the pre-gap close: no fake drawdown.
    BigDecimal cash = repo.account(p.accountId()).orElseThrow().cash();
    assertThat(r.equity())
        .isEqualByComparingTo(
            cash.add(new BigDecimal("106").multiply(BigDecimal.valueOf(p.quantity())))
                .setScale(2, RoundingMode.HALF_UP));

    // Next session the low is still under the old stop: still no exit while under review.
    var r3 = at(ist(n3, 20, 15)).process(p.accountId(), n3);
    assertThat(r3.exitsProposed()).isZero();
    assertThat(r3.reviewsOpened()).isZero(); // one open review per position
  }

  @Test
  void reconcilingAsASplitAdjustsThePosition() {
    var p = held();
    replace(n2, "53", "54", "52", "53");
    at(ist(n2, 20, 15)).process(p.accountId(), n2);
    var review = repo.reviews(p.accountId(), "OPEN").get(0);

    var resolved =
        at(ist(n3, 8, 0))
            .resolveReview(review.id(), "ADJUSTED", BigDecimal.valueOf(2), "param", "NSE 1:2");

    assertThat(resolved.status()).isEqualTo("RESOLVED");
    var after = repo.positions(p.accountId()).get(0);
    assertThat(after.quantity()).isEqualTo(p.quantity() * 2);
    assertThat(after.entryPrice())
        .isEqualByComparingTo(
            p.entryPrice().divide(BigDecimal.valueOf(2), 4, RoundingMode.HALF_UP));
    assertThat(after.stopPrice())
        .isEqualByComparingTo(p.stopPrice().divide(BigDecimal.valueOf(2), 4, RoundingMode.HALF_UP));
  }

  @Test
  void theScopeRefusesReviewsOfOtherAccountsAndOutsideTheWindow() {
    var p = held();
    replace(n2, "53", "54", "52", "53");
    at(ist(n2, 20, 15)).process(p.accountId(), n2);
    var review = repo.reviews(p.accountId(), "OPEN").get(0);
    var otherAccount = PaperTestScope.of(true, p.accountId() + 1000, n1.toString(), n3.toString());
    // Another account's review, even inside the window: refused, and nothing is resolved.
    assertThatThrownBy(() ->
            scopedAt(ist(n3, 8, 0), otherAccount)
                .resolveReview(review.id(), "NO_CORPORATE_ACTION", null, "param", "x"))
        .isInstanceOf(IllegalStateException.class);
    assertThat(repo.review(review.id()).orElseThrow().status()).isEqualTo("OPEN");
    // The scoped account, but before its window opens: refused.
    var later = PaperTestScope.of(true, p.accountId(), n3.toString(), n3.toString());
    assertThatThrownBy(() ->
            scopedAt(ist(n2, 8, 0), later)
                .resolveReview(review.id(), "NO_CORPORATE_ACTION", null, "param", "x"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("has not started");
    assertThat(repo.review(review.id()).orElseThrow().status()).isEqualTo("OPEN");
  }

  @Test
  void aFactorGivingFractionalSharesIsRefusedAndNothingChanges() {
    var p = held();
    replace(n2, "53", "54", "52", "53");
    at(ist(n2, 20, 15)).process(p.accountId(), n2);
    var review = repo.reviews(p.accountId(), "OPEN").get(0);
    var factor = p.quantity() % 2 == 0 ? new BigDecimal("1.25") : new BigDecimal("1.5");

    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> at(ist(n3, 8, 0)).resolveReview(review.id(), "ADJUSTED", factor, "param", null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(repo.review(review.id()).orElseThrow().status()).isEqualTo("OPEN");
    assertThat(repo.positions(p.accountId()).get(0).quantity()).isEqualTo(p.quantity());
  }

  @Test
  void reconcilingAsARealMoveLetsTheStopWorkNextSession() {
    var p = held();
    replace(n2, "53", "54", "52", "53");
    at(ist(n2, 20, 15)).process(p.accountId(), n2);
    var review = repo.reviews(p.accountId(), "OPEN").get(0);
    at(ist(n3, 8, 0)).resolveReview(review.id(), "NO_CORPORATE_ACTION", null, "param", "news");
    replace(n3, "52", "53", "50", "51"); // no gap from 53; low still under the stop

    var r = at(ist(n3, 20, 15)).process(p.accountId(), n3);

    assertThat(r.exitsProposed()).isEqualTo(1);
    assertThat(repo.orders(p.accountId(), "PROPOSED", 10).get(0).reason()).isEqualTo("STOP");
  }

  @Test
  void anApprovedSellIsNotFilledAtAGappedOpen() {
    var p = held();
    at(ist(n2, 20, 15)).process(p.accountId(), n2); // low 90 breaches the stop: SELL for N3
    var sell = repo.orders(p.accountId(), "PROPOSED", 10).get(0);
    at(ist(n3, 9, 0)).decide(sell.id(), true, "param", null);
    replace(n3, "46", "47", "45", "46"); // halves from N2's close of 92

    var r = at(ist(n3, 20, 15)).process(p.accountId(), n3);

    assertThat(r.unfilled()).isEqualTo(1);
    assertThat(r.reviewsOpened()).isEqualTo(1);
    assertThat(repo.order(sell.id()).orElseThrow().statusNote())
        .contains("possible corporate action");
    assertThat(repo.positions(p.accountId())).hasSize(1);
    assertThat(repo.trades(p.accountId())).isEmpty();
  }

  @Test
  void aRejectedProposalIsNeverFilled() {
    var acc = account(at(ist(d, 20, 0)));
    at(ist(d, 20, 15)).process(acc.id(), d);
    var buy = repo.orders(acc.id(), "PROPOSED", 10).get(0);
    at(ist(n1, 8, 0)).decide(buy.id(), false, "param", "too extended");

    at(ist(n1, 20, 15)).process(acc.id(), n1);

    assertThat(repo.positions(acc.id())).isEmpty();
    assertThat(repo.order(buy.id()).orElseThrow().status()).isEqualTo("REJECTED");
    assertThat(repo.signalSnapshots(acc.id())).hasSize(1);
    assertThat(repo.signalSnapshots(acc.id()).get(0).tradeId()).isNull();
  }

  @Test
  void anAccountNeedsGoLiveCriteriaWrittenUpFront() {
    assertThatThrownBy(() ->
            at(ist(d, 20, 0))
                .open(
                    new PaperRepository.Account(
                        0,
                        "x",
                        "52w-high-breakout",
                        BigDecimal.TEN,
                        BigDecimal.TEN,
                        1,
                        new BigDecimal("0.01"),
                        new BigDecimal("0.2"),
                        BigDecimal.ONE,
                        10,
                        false,
                        5,
                        " ",
                        d,
                        true,
                        "ACTIVE")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("ADR 0005");
  }

  // ---- lifecycle (ADR 0079 slice 4)

  private com.auratrade.platform.autonomy.AutonomySwitches switches(Instant now) {
    Clock clock = Clock.fixed(now, ZoneOffset.UTC);
    return new com.auratrade.platform.autonomy.AutonomySwitches(
        jdbc,
        new TransactionTemplate(transactions),
        clock,
        event -> {},
        new com.auratrade.platform.audit.AuditLog(jdbc, clock));
  }

  private AccountLifecycle lifecycle(Instant now) {
    Clock clock = Clock.fixed(now, ZoneOffset.UTC);
    return new AccountLifecycle(
        repo,
        new AccountAccess(jdbc),
        switches(now),
        new com.auratrade.platform.notifications.Notifications(jdbc, clock),
        new com.auratrade.platform.audit.AuditLog(jdbc, clock),
        new TransactionTemplate(transactions),
        clock,
        markers(clock));
  }

  @Test
  void pausingWithdrawsOpenBuysTurnsAutonomyOffAndProposesNoEntries() {
    var buy = proposedBuy();
    long id = buy.accountId();
    var sw = switches(ist(d, 20, 30));
    sw.setMaster(true, "owner", null);
    sw.setAccount(id, true, "owner", null);

    var paused = lifecycle(ist(d, 20, 40)).change(id, "PAUSED", "owner", null, "holiday");

    assertThat(paused.status()).isEqualTo("PAUSED");
    assertThat(paused.active()).isTrue();
    assertThat(sw.accounts().get(id).enabled()).isFalse();
    var withdrawn = repo.order(buy.id()).orElseThrow();
    assertThat(withdrawn.status()).isEqualTo("EXPIRED");
    assertThat(withdrawn.statusNote()).contains("account paused");
    assertThatThrownBy(() -> sw.setAccount(id, true, "owner", null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("only an ACTIVE account");
    assertThat(repo.statusEvents(id))
        .singleElement()
        .satisfies(e -> {
          assertThat(e.fromStatus()).isEqualTo("ACTIVE");
          assertThat(e.toStatus()).isEqualTo("PAUSED");
          assertThat(e.changedBy()).isEqualTo("owner");
          assertThat(e.note()).isEqualTo("holiday");
        });
    sw.setMaster(false, "owner", null);
  }

  @Test
  void aPausedAccountKeepsManagingExitsButProposesNoEntries() {
    var acc = account(at(ist(d, 20, 0)));
    lifecycle(ist(d, 19, 0)).change(acc.id(), "PAUSED", "owner", null, null);

    var r = at(ist(d, 20, 15)).process(acc.id(), d);

    assertThat(r.entriesProposed()).isZero();
    assertThat(r.note()).isEqualTo("account paused: no new entries");
  }

  @Test
  void aClosingAccountSellsEveryHoldingAndClosesOnceNothingIsLeft() {
    var p = held();
    long id = p.accountId();
    replace(n2, "106", "107", "105", "106"); // no stop, far from the holding limit
    lifecycle(ist(n1, 21, 0)).change(id, "CLOSING", "owner", null, "experiment over");

    var r2 = at(ist(n2, 20, 15)).process(id, n2);
    assertThat(r2.exitsProposed()).isEqualTo(1);
    assertThat(r2.entriesProposed()).isZero();
    var sell = repo.orders(id, "PROPOSED", 10).get(0);
    assertThat(sell.side()).isEqualTo("SELL");
    assertThat(sell.reason()).isEqualTo("CLOSE");
    assertThat(repo.account(id).orElseThrow().status()).isEqualTo("CLOSING");

    at(ist(n3, 8, 0)).decide(sell.id(), true, "param", null);
    var r3 = at(ist(n3, 20, 15)).process(id, n3);

    assertThat(r3.filled()).isEqualTo(1);
    assertThat(r3.note()).isEqualTo("account closed: nothing held and no open orders");
    var closed = repo.account(id).orElseThrow();
    assertThat(closed.status()).isEqualTo("CLOSED");
    assertThat(closed.active()).isFalse();
    assertThat(repo.statusEvents(id).get(0).changedBy()).isEqualTo(AccountLifecycle.PAPER_JOB);
    assertThat(at(ist(n3, 20, 30)).due(n3)).noneMatch(a -> a.id() == id);
    assertThatThrownBy(() -> lifecycle(ist(n3, 21, 0)).change(id, "ACTIVE", "owner", null, null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("CLOSED to ACTIVE");
  }

  @Test
  void closingAnAccountWithNothingHeldClosesItAtOnce() {
    var acc = account(at(ist(d, 20, 0)));
    var closed = lifecycle(ist(d, 19, 0)).change(acc.id(), "CLOSING", "owner", null, null);
    assertThat(closed.status()).isEqualTo("CLOSED");
    assertThatThrownBy(() -> lifecycle(ist(d, 19, 1)).change(acc.id(), "PAUSED", "o", null, null))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> lifecycle(ist(d, 19, 1)).change(acc.id(), "GONE", "o", null, null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  // ---- settings versions (ADR 0079 slice 5)

  private AccountSettingsService settings(Instant now) {
    Clock clock = Clock.fixed(now, ZoneOffset.UTC);
    return new AccountSettingsService(
        repo,
        screener,
        calendar,
        new com.auratrade.platform.audit.AuditLog(jdbc, clock),
        new TransactionTemplate(transactions),
        clock,
        markers(clock));
  }

  private PaperTestMarkers markers(Clock clock) {
    return new PaperTestMarkers(
        repo,
        new PaperScopeGuard(PaperTestScope.OFF),
        new TransactionTemplate(transactions),
        new com.auratrade.platform.audit.AuditLog(jdbc, clock),
        clock);
  }

  private static AccountSettingsService.Edit maxHold(int sessions, String reason) {
    return new AccountSettingsService.Edit(
        null, null, null, null, null, sessions, null, null, reason);
  }

  @Test
  void aSettingsEditAppliesFromTheNextSessionAndAPositionKeepsItsHoldingLimit() {
    var acc = account(at(ist(d, 19, 0)));
    assertThat(repo.settingsVersions(acc.id()))
        .singleElement()
        .satisfies(v -> assertThat(v.effectiveFrom()).isEqualTo(d));

    // Edited on D before the close: version 2 applies from N1, so D is processed with version 1.
    var v2 = settings(ist(d, 19, 30)).edit(acc.id(), maxHold(1, "short test hold"), "param");
    assertThat(v2.version()).isEqualTo(2);
    assertThat(v2.effectiveFrom()).isEqualTo(n1);
    assertThat(repo.account(acc.id()).orElseThrow().maxHoldSessions()).isEqualTo(1);
    assertThat(repo.settingsFor(acc.id(), d).orElseThrow().version()).isEqualTo(1);

    at(ist(d, 20, 15)).process(acc.id(), d);
    var buy = repo.orders(acc.id(), "PROPOSED", 10).get(0);
    at(ist(n1, 8, 0)).decide(buy.id(), true, "param", null);
    at(ist(n1, 20, 15)).process(acc.id(), n1); // fills under version 2: holding limit 1

    // Version 3 lifts the limit from N2, but the position keeps the limit it was bought under.
    settings(ist(n1, 20, 30)).edit(acc.id(), maxHold(120, "back to normal"), "param");
    replace(n2, "106", "107", "105", "106"); // no stop
    var r = at(ist(n2, 20, 15)).process(acc.id(), n2);

    assertThat(r.exitsProposed()).isEqualTo(1);
    var sell = repo.orders(acc.id(), "PROPOSED", 10).get(0);
    assertThat(sell.reason()).isEqualTo("TIME");
    assertThat(sell.detail()).contains("limit 1");
    assertThat(
            jdbc.sql("select count(*) from audit_event where action = 'SETTINGS_CHANGED'")
                .query(Integer.class)
                .single())
        .isGreaterThanOrEqualTo(2);
  }

  @Test
  void aSettingsEditNeedsAReasonAndAChange() {
    var acc = account(at(ist(d, 19, 0)));
    var s = settings(ist(d, 19, 30));
    assertThatThrownBy(() -> s.edit(acc.id(), maxHold(60, " "), "param"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("write why");
    assertThatThrownBy(() -> s.edit(acc.id(), maxHold(120, "same"), "param"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("nothing changed");
    assertThatThrownBy(() ->
            s.edit(
                acc.id(),
                new AccountSettingsService.Edit(
                    "no-such-screen", null, null, null, null, null, null, null, "try"),
                "param"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("unknown screen");
  }

  // ---- clone with changes (ADR 0079 slice 6)

  @Test
  void aCloneStartsFromTheSourceSettingsWithItsChangesAndIsLinked() {
    var paper = at(ist(d, 19, 0));
    var source = account(paper);
    var cloning =
        new AccountCloning(
            repo, paper, new com.auratrade.platform.audit.AuditLog(jdbc, Clock.systemUTC()), jdbc);

    var copy =
        cloning.cloneAccount(
            source.id(),
            new AccountCloning.Request("test-short-hold", null, null, d, maxHold(60, null)),
            "owner");

    assertThat(copy.id()).isNotEqualTo(source.id());
    assertThat(copy.maxHoldSessions()).isEqualTo(60);
    assertThat(copy.screen()).isEqualTo(source.screen());
    assertThat(copy.initialCapital()).isEqualByComparingTo(source.initialCapital());
    assertThat(copy.goLiveCriteria()).isEqualTo(source.goLiveCriteria());
    assertThat(copy.status()).isEqualTo("ACTIVE");
    assertThat(repo.clonedFrom()).containsEntry(copy.id(), source.id());
    assertThat(repo.settingsVersions(copy.id()))
        .singleElement()
        .satisfies(v -> assertThat(v.settings().maxHoldSessions()).isEqualTo(60));
    assertThat(repo.account(source.id()).orElseThrow().maxHoldSessions()).isEqualTo(120);
    assertThatThrownBy(() ->
            cloning.cloneAccount(
                source.id(),
                new AccountCloning.Request("TEST-short-hold", null, null, d, null),
                "owner"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("exists");
  }

  private void dropCandlesAfter(LocalDate last) {
    jdbc.sql("delete from candle where ts > :ts")
        .param("ts", Timestamp.from(last.atStartOfDay(MarketZones.IST).toInstant()))
        .update();
  }

  @Test
  void aManualBuyIsSizedByTheAccountRulesAndFillsAtTheNextOpen() {
    dropCandlesAfter(d);
    var paper = at(ist(d, 20, 0));
    var acc = account(paper);

    var preview = paper.previewManualBuy(acc.id(), " acme ");
    assertThat(preview.blockers()).isEmpty();
    assertThat(preview.symbol()).isEqualTo("ACME");
    assertThat(preview.signalDate()).isEqualTo(d);
    assertThat(preview.fillDate()).isEqualTo(n1);
    assertThat(preview.referencePrice()).isEqualByComparingTo("105");
    assertThat(preview.stopPrice()).isLessThan(preview.referencePrice());
    assertThat(preview.suggestedQuantity())
        .isPositive()
        .isEqualTo(Math.min(preview.byRisk(), Math.min(preview.byPositionCap(), preview.byCash())));
    assertThat(preview.freeSlots()).isEqualTo(10);

    var order = paper.placeManualBuy(acc.id(), "ACME", 10, null, "owner", "my pick");
    assertThat(order.status()).isEqualTo("APPROVED");
    assertThat(order.reason()).isEqualTo(PaperTradingService.MANUAL);
    assertThat(order.fillDate()).isEqualTo(n1);
    assertThat(order.quantityToTrade()).isEqualTo(10);
    assertThat(order.decidedBy()).isEqualTo("owner");

    // The same share cannot be bought twice for the same open, and the slot is taken.
    var again = paper.previewManualBuy(acc.id(), "ACME");
    assertThat(again.blockers()).anyMatch(b -> b.contains("already has an open order"));
    assertThat(again.freeSlots()).isEqualTo(9);
    assertThatThrownBy(() -> paper.placeManualBuy(acc.id(), "ACME", 1, null, "owner", null))
        .isInstanceOf(IllegalStateException.class);

    // It fills at the next open like any approved entry, with the preview's stop.
    candle(acmeId(), n1, "105", "107", "104", "106", 300_000);
    at(ist(n1, 20, 15)).process(acc.id(), n1);
    assertThat(repo.positions(acc.id()))
        .singleElement()
        .satisfies(p -> {
          assertThat(p.quantity()).isEqualTo(10);
          assertThat(p.stopPrice()).isEqualByComparingTo(preview.stopPrice());
        });
  }

  @Test
  void aManualBuyIsRefusedAboveTheSuggestedSizeOrForAnUnknownShare() {
    dropCandlesAfter(d);
    var paper = at(ist(d, 20, 0));
    var acc = account(paper);
    long max = paper.previewManualBuy(acc.id(), "ACME").suggestedQuantity();

    assertThatThrownBy(() -> paper.placeManualBuy(acc.id(), "ACME", max + 1, null, "owner", null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("quantity must be 1 to " + max);
    assertThat(repo.orders(acc.id(), "PROPOSED", 10)).isEmpty();
    assertThat(repo.orders(acc.id(), "APPROVED", 10)).isEmpty();

    assertThat(paper.previewManualBuy(acc.id(), "NOPE").blockers())
        .anyMatch(b -> b.contains("NOPE is not an active share"));
  }

  @Test
  void beforeTheOpenAManualBuyFillsTheSameDay() {
    dropCandlesAfter(d);
    var paper = at(ist(n1, 8, 30));
    var acc = account(paper);
    var preview = paper.previewManualBuy(acc.id(), "ACME");
    assertThat(preview.fillDate()).isEqualTo(n1);
    assertThat(preview.blockers()).isEmpty();
  }

  // ---- the Radar as entry source

  @Autowired com.auratrade.selection.DiscoveryRankingRepository rankings;

  @Test
  void aRadarAccountBuysFromThatSessionsStoredRankingAndWaitsUntilItIsStored() {
    Instant now = ist(d, 20, 0);
    var paper =
        new PaperTradingService(
            repo,
            reader,
            provider,
            screener,
            calendar,
            new TransactionTemplate(transactions),
            jdbc,
            Clock.fixed(now, ZoneOffset.UTC),
            CostModel.zerodhaDelivery(),
            new com.auratrade.platform.audit.AuditLog(jdbc, Clock.fixed(now, ZoneOffset.UTC)),
            PaperTradingConfig.radarEntries(rankings, provider.name()));
    var acc =
        paper.open(
            new PaperRepository.Account(
                0,
                "radar",
                RadarEntries.NAME,
                new BigDecimal("1000000"),
                new BigDecimal("1000000"),
                10,
                new BigDecimal("0.01"),
                new BigDecimal("0.20"),
                BigDecimal.valueOf(3),
                120,
                false,
                5,
                "synthetic criteria",
                d,
                true,
                "ACTIVE"));

    // No ranking stored for the session: the job waits, and a manual run proposes nothing.
    assertThat(paper.waitingForRadar(acc.id(), d)).isTrue();
    var before = paper.process(acc.id(), d);
    assertThat(before.entriesProposed()).isZero();
    assertThat(before.note()).contains("Radar ranking for " + d + " is not stored");

    // An older session's ranking is never used.
    storeRanking(days.get(days.indexOf(d) - 1), "90");
    assertThat(paper.waitingForRadar(acc.id(), d)).isTrue();

    storeRanking(d, "80");
    assertThat(paper.waitingForRadar(acc.id(), d)).isFalse();
    var after = paper.process(acc.id(), d);
    assertThat(after.entriesProposed()).isEqualTo(1);
    var journal = new com.auratrade.platform.audit.AuditLog(jdbc, Clock.fixed(now, ZoneOffset.UTC));
    assertThat(journal.paperActivity(acc.id(), n1))
        .anySatisfy(event -> {
          assertThat(event.action()).isEqualTo("PAPER_EVALUATED");
          assertThat(event.details())
              .containsEntry("strategy", RadarEntries.NAME)
              .containsEntry("evaluated", 1)
              .containsEntry("matched", 1);
        });
    assertThat(repo.orders(acc.id(), "PROPOSED", 10))
        .singleElement()
        .satisfies(o -> {
          assertThat(o.symbol()).isEqualTo("ACME");
          assertThat(o.side()).isEqualTo("BUY");
          assertThat(o.detail()).startsWith("Radar #1, score 80: 52w-high-breakout");
        });
  }

  @Test
  void theRadarIsOfferedNextToTheScreensAndCanBeChosenAsANewSettingsVersion() {
    var acc = account(at(ist(d, 20, 0)));
    var s = settings(ist(d, 20, 0));
    assertThat(s.screens())
        .extracting(ScreenerService.ScreenInfo::name)
        .contains(RadarEntries.NAME);
    var v =
        s.edit(
            acc.id(),
            new AccountSettingsService.Edit(
                RadarEntries.NAME, null, null, null, null, null, null, null, "follow the Radar"),
            "owner");
    assertThat(v.settings().screen()).isEqualTo(RadarEntries.NAME);
  }

  private void storeRanking(LocalDate session, String score) {
    jdbc.sql(
            """
            insert into discovery_run (as_of, candle_source, evaluated, scored, skipped,
                                       computed_at)
            values (:d, :source, 1, 1, '{}'::jsonb, now())
            """)
        .param("d", session)
        .param("source", provider.name())
        .update();
    jdbc.sql(
            """
            insert into discovery_ranking (as_of, candle_source, instrument_id, symbol, name,
                score_rank, score, patterns, factors, unavailable_factors)
            values (:d, :source, :id, 'ACME', 'ACME LTD', 1, :score,
                    '["52w-high-breakout"]'::jsonb, '[]'::jsonb, '[]'::jsonb)
            """)
        .param("d", session)
        .param("source", provider.name())
        .param("id", acmeId())
        .param("score", new BigDecimal(score))
        .update();
  }
}
