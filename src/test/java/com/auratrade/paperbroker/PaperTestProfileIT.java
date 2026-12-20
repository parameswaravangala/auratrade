package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleIngestionService;
import com.auratrade.marketdata.CandleRepository;
import com.auratrade.marketdata.CandleValidator;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.QualityRules;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.security.AppUserRepository;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.TestSessions;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.ActiveProfiles;

/**
 * OM-27 disposable paper-test profile, the actual profile (not the dev profile with the scope
 * switched on). The window is the real one: from Friday 2026-12-18 20:00 IST (breakout session,
 * after the EOD close) to Monday 2026-12-21 15:30 IST (fill). The sessions are 2026-12-18,
 * 2026-12-21 and 2026-12-22. Mocked at the provider boundary: the session bars come from a
 * synthetic provider, with no provider contact; the stream, external fetch and EOD job are off in
 * this profile. The prerequisite is a controlled end-of-day fixture plus bars stored through the
 * real ingestion path.
 *
 * <p>Decisions before the open are taken for the prior session (the Monday rule): the breakout
 * session's proposal is made after its close (20:15) and approved before the next open.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "auratrade.paper-test.enabled=true",
      "auratrade.paper-test.account-id=" + PaperTestProfileIT.ACCOUNT,
      "auratrade.paper-test.starts-at=2026-12-18T20:00:00+05:30",
      "auratrade.paper-test.ends-at=2026-12-21T15:30:00+05:30",
      "auratrade.jobs.enabled=true",
      "auratrade.jobs.allowlist=paper-trading-test",
      "auratrade.jobs.paper-trading.live-delay-ms=3600000",
      "auratrade.jobs.paper-trading.activity-delay-ms=3600000",
      "spring.main.allow-bean-definition-overriding=true"
    })
@ActiveProfiles("paper-test")
class PaperTestProfileIT extends PostgresIntegrationTest {

  static final long ACCOUNT = 987654401L;
  static final long OTHER = 987654402L;
  static final String PASSWORD = "profile password";
  private static final PaperScopedLifecycleIT.MutableClock CLOCK =
      new PaperScopedLifecycleIT.MutableClock(Instant.parse("2026-12-18T14:30:00Z"));
  private static final PaperScopedLifecycleIT.SessionProvider SYNTHETIC =
      new PaperScopedLifecycleIT.SessionProvider();

  @Value("${local.server.port}")
  int port;

  @Autowired JobRunner jobRunner;
  @Autowired PaperTradingJob paperJob;
  @Autowired PaperTradingService paperService;
  @Autowired PaperRepository repo;
  @Autowired PaperSessionFills fills;
  @Autowired ApplicationContext context;
  @Autowired SignalReference signalReference;
  @Autowired PaperActivityJournal journal;
  @Autowired TradingCalendar calendar;
  @Autowired CandleRepository candleRepository;
  @Autowired MarketDataProvider provider;
  @Autowired AppUserRepository users;
  @Autowired JdbcClient jdbc;

  private static final LocalDate BREAKOUT = LocalDate.parse("2026-12-18");
  private static final LocalDate FILL = LocalDate.parse("2026-12-21");
  private static final LocalDate AFTER = LocalDate.parse("2026-12-22");
  private long instrumentId;
  private String providerKey;
  private String owner;

  @BeforeEach
  void setUp() {
    jdbc.sql("update job_lock set locked_until = timestamptz '2000-01-01 00:00:00+00'").update();
    for (String sql :
        new String[] {
          "DELETE FROM paper_activity_runtime_state WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_test_eligibility_revocation WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_test_eligibility WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_review WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_equity WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_signal_snapshot WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_trade WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_position WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_order WHERE account_id IN (:a, :b)",
          "DELETE FROM job_run WHERE job_name = 'eod-candles'"
        }) {
      jdbc.sql(sql).param("a", ACCOUNT).param("b", OTHER).update();
    }
    insertAccount(ACCOUNT, "profile-scoped");
    insertAccount(OTHER, "profile-control");
    resetRadarFixtures();
    SYNTHETIC.sessionBars.clear();
    SYNTHETIC.callSizes.clear();
    fills.resetSessionState();
    SYNTHETIC.beforeEachCall = () -> {};

    String tag = Long.toString(System.nanoTime() % 1_000_000_000L);
    String symbol = "PF" + tag.substring(0, Math.min(6, tag.length()));
    instrumentId = insertInstrument(symbol, tag);
    providerKey = provider.name() + "|" + symbol;
    List<LocalDate> days =
        calendar.tradingDaysBetween(LocalDate.parse("2024-01-01"), LocalDate.parse("2026-12-24"));
    int start = days.size() - 257;
    assertThat(days.get(start + 252)).as("the fixture's breakout session").isEqualTo(BREAKOUT);
    List<Candle> bars = new ArrayList<>();
    for (int i = start; i < start + 252; i++) {
      bars.add(bar(days.get(i), "100", "101", "99", "100", 200_000));
    }
    bars.add(bar(BREAKOUT, "104", "106", "103", "105", 600_000));
    bars.add(bar(FILL, "105", "107", "104", "106", 300_000));
    bars.add(bar(AFTER, "104", "104", "103", "104", 250_000));
    var result = ingestion(bars).ingest(symbol, Interval.DAY, days.get(start), AFTER);
    assertThat(result.hasErrors()).isFalse();
    assertThat(result.stored()).isEqualTo(bars.size());
    SYNTHETIC.sessionBars.put(providerKey, bar(FILL, "105", "107", "104", "106", 300_000));
    owner = "profile-owner-" + System.nanoTime() % 1_000_000;
    TestSessions.createUser(users, owner, PASSWORD, Role.OWNER, false);
  }

  /**
   * The breakout session (2026-12-18, a Friday) is also the trace test's session. Leftover
   * high-volume bars from this suite crowd the trace's share out of the screen's ten-name
   * shortlist, so this suite removes its own candles afterwards.
   */
  @AfterEach
  void removeThisSuitesCandles() {
    jdbc.sql("DELETE FROM candle WHERE instrument_id = :id").param("id", instrumentId).update();
    jdbc.sql("DELETE FROM discovery_ranking WHERE instrument_id = :id")
        .param("id", instrumentId)
        .update();
    resetRadarFixtures();
  }

  /**
   * Each test starts and ends with the accounts on their screen and no stored Radar session for the
   * breakout. The accounts are shared across tests, so a Radar test must not leak its screen or its
   * ranking into the next one.
   */
  private void resetRadarFixtures() {
    jdbc.sql("UPDATE paper_account SET screen = '52w-high-breakout' WHERE id IN (:a, :b)")
        .param("a", ACCOUNT)
        .param("b", OTHER)
        .update();
    jdbc.sql(
            "UPDATE paper_account_settings SET screen = '52w-high-breakout'"
                + " WHERE account_id IN (:a, :b)")
        .param("a", ACCOUNT)
        .param("b", OTHER)
        .update();
    deleteStoredRanking(BREAKOUT);
  }

  /**
   * The completed end-of-day run the paper job plans from, through {@code to}. It finishes at 19:30
   * IST on {@code to}, the scheduled end-of-day time, so it sits on the simulated timeline and
   * before the 20:15 paper run of that session.
   */
  private void completedEodThrough(LocalDate to) {
    completedEodThrough(to, "SUCCEEDED");
  }

  private void completedEodThrough(LocalDate to, String status) {
    Timestamp finished = Timestamp.from(ist(to, 19, 30));
    jdbc.sql(
            """
            INSERT INTO job_run (job_name, trigger_type, window_from, window_to, status, items_ok,
                items_failed, started_at, finished_at)
            VALUES ('eod-candles', 'SCHEDULE', DATE '2024-01-01', :to, :status, 1, 0, :at, :at)
            """)
        .param("to", to)
        .param("status", status)
        .param("at", finished)
        .update();
  }

  /**
   * Missing prerequisite: no completed end-of-day run, so the job plans nothing and proposes
   * nothing.
   */
  @Test
  void aMissingEodRunProposesNothingEvenWithAGrant() throws Exception {
    CLOCK.set(ist(BREAKOUT, 20, 5));
    var browser = new TestSessions.Browser(port);
    assertThat(browser.signIn(owner, PASSWORD).statusCode()).isEqualTo(204);
    assertThat(browser.postJson(grantPath(), "{\"note\":\"profile: missing EOD\"}").statusCode())
        .isEqualTo(200);

    assertThat(runPaperJobAt(ist(BREAKOUT, 20, 15)))
        .as("no completed EOD run: the runner has nothing owed")
        .isEqualTo(JobRunner.Result.NOTHING_DUE);
    assertThat(repo.orders(ACCOUNT, "PROPOSED", 50)).as("no EOD run, no proposal").isEmpty();
  }

  /**
   * Stale prerequisite: the last completed run ends before the breakout, so the breakout is not
   * owed.
   */
  @Test
  void aStaleEodRunEndingBeforeTheBreakoutProposesNothing() throws Exception {
    completedEodThrough(BREAKOUT.minusDays(1));
    CLOCK.set(ist(BREAKOUT, 20, 5));
    var browser = new TestSessions.Browser(port);
    assertThat(browser.signIn(owner, PASSWORD).statusCode()).isEqualTo(204);
    assertThat(browser.postJson(grantPath(), "{\"note\":\"profile: stale EOD\"}").statusCode())
        .isEqualTo(200);

    assertThat(runPaperJobAt(ist(BREAKOUT, 20, 15)))
        .as("the last completed run ends before the window: nothing owed")
        .isEqualTo(JobRunner.Result.NOTHING_DUE);
    assertThat(repo.orders(ACCOUNT, "PROPOSED", 50)).as("stale run, no proposal").isEmpty();
  }

  /**
   * The chain over HTTP: grant, proposal after the breakout's close, owner approval before the next
   * open, the fill in session, the journal, then revocation over HTTP. After the revocation the job
   * proposes nothing for the account on the next session, and the control account is untouched.
   */
  @Test
  void grantProposeApproveFillJournalRevokeAndRefuseOverTheRealProfile() throws Exception {
    completedEodThrough(BREAKOUT);
    var browser = new TestSessions.Browser(port);
    assertThat(browser.signIn(owner, PASSWORD).statusCode()).isEqualTo(204);

    CLOCK.set(ist(BREAKOUT, 20, 5));
    assertThat(browser.postJson(grantPath(), "{\"note\":\"profile: chain\"}").statusCode())
        .isEqualTo(200);
    assertThat(repo.paperTestEligible(ACCOUNT)).isTrue();

    // Proposal after the breakout's close; the decision is for the next session's open.
    assertThat(runPaperJobAt(ist(BREAKOUT, 20, 15)))
        .as("the breakout session is owed and processed")
        .isEqualTo(JobRunner.Result.RAN);
    var proposals = repo.orders(ACCOUNT, "PROPOSED", 50);
    assertThat(proposals).as("the breakout proposal").isNotEmpty();
    long orderId = proposals.get(0).id();

    // Approval over HTTP, before the fill date's open.
    CLOCK.set(ist(FILL, 8, 30));
    var approve =
        browser.postJson(
            "/api/v1/paper/orders/" + orderId + "/approve",
            "{\"note\":\"approved in profile test\"}");
    assertThat(approve.statusCode()).as(approve.body()).isEqualTo(200);
    assertThat(statusOf(orderId)).isEqualTo("APPROVED");

    // The fill at the open, in session, through the fill worker.
    CLOCK.set(ist(FILL, 10, 0));
    fills.fillApproved();
    assertThat(statusOf(orderId)).as("filled in session").isEqualTo("FILLED");

    // The journal observes the scoped account in the window.
    CLOCK.set(ist(FILL, 10, 5));
    journal.observe();
    assertThat(runtimeRows(ACCOUNT)).isPositive();
    assertThat(runtimeRows(OTHER)).isZero();

    // Revocation over HTTP: the abort, with no window check.
    CLOCK.set(ist(FILL, 11, 0));
    var revoke =
        browser.postJson(
            "/api/v1/owner/accounts/" + ACCOUNT + "/paper-test/revoke",
            "{\"note\":\"profile: revoke after the fill\"}");
    assertThat(revoke.statusCode()).as(revoke.body()).isEqualTo(200);
    assertThat(repo.paperTestEligible(ACCOUNT)).isFalse();

    // After the revocation: the job makes no new proposal for the account on the next session.
    // A genuinely due session: the completed run now reaches AFTER, so the only thing refusing the
    // account is the revocation. (The positive control for this is aDueSessionIsProcessed...)
    completedEodThrough(AFTER);
    int before = repo.orders(ACCOUNT, "PROPOSED", 50).size();
    long runsBefore = jobRunCount();
    assertThat(runPaperJobAt(ist(AFTER, 20, 15)))
        .as("refused by the marker check before any lease or plan")
        .isEqualTo(JobRunner.Result.DISABLED);
    assertThat(jobRunCount()).as("a refused run writes no job_run row").isEqualTo(runsBefore);
    assertThat(repo.orders(ACCOUNT, "PROPOSED", 50))
        .as("no new proposal after revocation")
        .hasSize(before);
    assertThat(equityRows(ACCOUNT, AFTER))
        .as("the refused session was not processed: no equity for it")
        .isZero();

    // The control account: no orders, cash unchanged.
    assertThat(countOrders(OTHER)).as("control: no orders").isZero();
    assertThat(
            jdbc.sql("SELECT cash FROM paper_account WHERE id = :id")
                .param("id", OTHER)
                .query(BigDecimal.class)
                .single())
        .as("control: cash")
        .isEqualByComparingTo(new BigDecimal("1000000"));
  }

  /**
   * Positive control for the after-revoke case: with the grant in place and the same completed run
   * through the next session, the runner processes the job and the scoped account gets proposals.
   * Without this, the refusal in the chain test could pass for an unrelated reason.
   */
  @Test
  void aDueSessionIsProcessedWhileTheGrantHolds() throws Exception {
    completedEodThrough(BREAKOUT);
    var browser = new TestSessions.Browser(port);
    assertThat(browser.signIn(owner, PASSWORD).statusCode()).isEqualTo(204);
    CLOCK.set(ist(BREAKOUT, 20, 5));
    assertThat(browser.postJson(grantPath(), "{\"note\":\"profile: control\"}").statusCode())
        .isEqualTo(200);

    assertThat(runPaperJobAt(ist(BREAKOUT, 20, 15)))
        .as("the grant holds, so the due session is processed")
        .isEqualTo(JobRunner.Result.RAN);
    // The session was processed: the account's equity is recorded for it.
    assertThat(equityRows(ACCOUNT, BREAKOUT))
        .as("the due session is processed: equity is recorded for it")
        .isEqualTo(1L);
  }

  /**
   * Freshness: the end-of-day run is complete through the breakout, but this share has no breakout
   * bar, so its history stops a session early. The job is owed and processed, but the share is not
   * proposed. (The chain test is the positive control: with the bar present the account is
   * proposed.)
   */
  @Test
  void aShareWithoutItsBreakoutBarIsNotProposed() throws Exception {
    completedEodThrough(BREAKOUT);
    jdbc.sql(
            """
            DELETE FROM candle WHERE instrument_id = :id AND bar_interval = 'DAY'
                AND ts >= :from AND ts < :to
            """)
        .param("id", instrumentId)
        .param("from", Timestamp.from(ist(BREAKOUT, 0, 0)))
        .param("to", Timestamp.from(ist(BREAKOUT.plusDays(1), 0, 0)))
        .update();
    grantEligibility("profile: no breakout bar");

    assertThat(runPaperJobAt(ist(BREAKOUT, 20, 15)))
        .as("the breakout session is owed and processed")
        .isEqualTo(JobRunner.Result.RAN);
    assertThat(proposalsFor(instrumentId))
        .as("a share with no breakout bar is stale and not proposed")
        .isZero();
  }

  /**
   * Live master is one-way: the database refuses to demote a live share to a historical-only
   * identity in place, so the profile's live shares stay live. Historical shares are excluded from
   * proposals in {@code HistoricalPaperGuardIT}; this checks the guard that protects this share.
   */
  @Test
  void aLiveShareCannotBeDemotedToHistoricalInPlace() {
    assertThatThrownBy(() ->
            jdbc.sql("UPDATE instrument SET identity_scope = 'HISTORICAL_ONLY' WHERE id = :id")
                .param("id", instrumentId)
                .update())
        .hasMessageContaining("cannot be demoted to HISTORICAL_ONLY");
    assertThat(
            jdbc.sql("SELECT identity_scope FROM instrument WHERE id = :id")
                .param("id", instrumentId)
                .query(String.class)
                .single())
        .isEqualTo("LIVE_MASTER");
  }

  /**
   * Scoped expiry: the window ends on 2026-12-21 (Monday, 15:30 IST). A completed run that reaches
   * 2026-12-22 must not be processed for the scoped account, even with the grant in place.
   */
  @Test
  void aSessionAfterTheWindowIsNotProcessed() throws Exception {
    LocalDate afterWindow = LocalDate.parse("2026-12-22");
    completedEodThrough(afterWindow);
    grantEligibility("profile: after the window");

    long runsBefore = jobRunCount();
    assertThat(runPaperJobAt(ist(afterWindow, 20, 15)))
        .as("refused: the session is past the window end")
        .isEqualTo(JobRunner.Result.DISABLED);
    assertThat(jobRunCount()).as("a refused run writes no job_run row").isEqualTo(runsBefore);
    assertThat(equityRows(ACCOUNT, afterWindow))
        .as("no equity is recorded for a session after the window")
        .isZero();
    assertThat(repo.orders(ACCOUNT, "PROPOSED", 50)).as("no proposal after the window").isEmpty();
  }

  /**
   * Provider mapping: a share with no provider key is not proposed for the scoped account, even
   * when the session is owed and its bars are present. The positive control is the chain test,
   * where the same share, with its key, is proposed.
   */
  @Test
  void aShareWithoutAProviderKeyIsNotProposed() throws Exception {
    completedEodThrough(BREAKOUT);
    deleteMapping();
    grantEligibility("profile: no provider key");

    assertThat(runPaperJobAt(ist(BREAKOUT, 20, 15)))
        .as("the breakout session is owed and processed")
        .isEqualTo(JobRunner.Result.RAN);
    assertThat(proposalsFor(instrumentId))
        .as("a share with no provider key is not proposed for the scoped account")
        .isZero();
  }

  /**
   * Provider mapping lost after a proposal: approval of that proposal is refused, and the order
   * stays PROPOSED.
   */
  @Test
  void aMappingLostAfterProposalBlocksItsApproval() throws Exception {
    completedEodThrough(BREAKOUT);
    grantEligibility("profile: mapping lost before approval");
    assertThat(runPaperJobAt(ist(BREAKOUT, 20, 15)))
        .as("the breakout session is owed and processed")
        .isEqualTo(JobRunner.Result.RAN);
    long orderId = repo.orders(ACCOUNT, "PROPOSED", 50).get(0).id();

    deleteMapping();
    CLOCK.set(ist(FILL, 8, 30));
    assertThatThrownBy(() -> paperService.decide(orderId, true, owner, "approve without mapping"))
        .hasMessageContaining(PaperTradingService.MAPPING_BLOCK);
    assertThat(statusOf(orderId))
        .as("refused approval leaves the order proposed")
        .isEqualTo("PROPOSED");
  }

  /**
   * Provider mapping lost after approval: the session fill worker does not fill the approved order,
   * so it stays APPROVED. The approval itself was allowed while the mapping existed.
   */
  @Test
  void aMappingLostAfterApprovalStopsItsFill() throws Exception {
    completedEodThrough(BREAKOUT);
    grantEligibility("profile: mapping lost before fill");
    assertThat(runPaperJobAt(ist(BREAKOUT, 20, 15)))
        .as("the breakout session is owed and processed")
        .isEqualTo(JobRunner.Result.RAN);
    long orderId = repo.orders(ACCOUNT, "PROPOSED", 50).get(0).id();
    CLOCK.set(ist(FILL, 8, 30));
    paperService.decide(orderId, true, owner, "approve with mapping");
    assertThat(statusOf(orderId)).isEqualTo("APPROVED");

    deleteMapping();
    CLOCK.set(ist(FILL, 10, 0));
    fills.fillApproved();
    assertThat(statusOf(orderId))
        .as("without a current mapping the approved order is not filled")
        .isEqualTo("APPROVED");
  }

  private void deleteMapping() {
    jdbc.sql("DELETE FROM instrument_provider_key WHERE instrument_id = :id")
        .param("id", instrumentId)
        .update();
  }

  /**
   * Mapping lost after approval, window bounds (OM-27 review). Without the fill session's
   * end-of-day run completed, nothing is processed on Monday at 15:15. After the window ends
   * (Monday 15:30), the 20:15 run is refused even with the end-of-day run completed. The end-of-day
   * fill with a lost mapping is tested in PaperScopedLiveTickIT, where the timestamps run in order.
   */
  @Test
  void aMappingLostAfterApprovalIsNotProcessedWithoutEndOfDayOrAfterExpiry() throws Exception {
    completedEodThrough(BREAKOUT);
    grantEligibility("profile: mapping lost, end of day");
    assertThat(runPaperJobAt(ist(BREAKOUT, 20, 15)))
        .as("the breakout session is owed and processed")
        .isEqualTo(JobRunner.Result.RAN);
    long orderId = repo.orders(ACCOUNT, "PROPOSED", 50).get(0).id();
    CLOCK.set(ist(FILL, 8, 30));
    paperService.decide(orderId, true, owner, "approve with mapping");
    assertThat(statusOf(orderId)).isEqualTo("APPROVED");

    deleteMapping();
    // Without the fill session's end-of-day run completed, nothing is processed on Monday at 15:15.
    // The run may re-check the breakout session, but it cannot process the fill session.
    assertThat(runPaperJobAt(ist(FILL, 15, 15))).isEqualTo(JobRunner.Result.RAN);
    assertThat(equityRows(ACCOUNT, FILL)).as("no equity for the fill session").isZero();
    assertThat(statusOf(orderId)).as("still approved, not filled").isEqualTo("APPROVED");

    // After the window ends (Monday 15:30), the 20:15 run is refused even with the run completed.
    completedEodThrough(FILL);
    long runsBefore = jobRunCount();
    assertThat(paperJob.refusal(ist(FILL, 20, 15)))
        .contains("paper-test window ended at " + ist(FILL, 15, 30));
    assertThat(runPaperJobAt(ist(FILL, 20, 15)))
        .as("refused: Monday 20:15 is after the window end")
        .isEqualTo(JobRunner.Result.DISABLED);
    assertThat(jobRunCount()).isEqualTo(runsBefore);
    assertThat(equityRows(ACCOUNT, FILL)).as("expired: no equity for the fill session").isZero();
    assertThat(statusOf(orderId)).as("expired window: not filled").isEqualTo("APPROVED");
    assertThat(repo.positions(ACCOUNT)).as("no position opened").isEmpty();
    assertThat(cashOf(ACCOUNT)).as("cash unchanged").isEqualByComparingTo("1000000");
  }

  /**
   * Mapping lost after approval, direct call: the in-session fill is refused under the account lock
   * before any mutation, so the order stays APPROVED and no position is opened.
   */
  @Test
  void aDirectFillIsRefusedAfterTheMappingIsLost() throws Exception {
    completedEodThrough(BREAKOUT);
    grantEligibility("profile: mapping lost, direct fill");
    assertThat(runPaperJobAt(ist(BREAKOUT, 20, 15)))
        .as("the breakout session is owed and processed")
        .isEqualTo(JobRunner.Result.RAN);
    long orderId = repo.orders(ACCOUNT, "PROPOSED", 50).get(0).id();
    CLOCK.set(ist(FILL, 8, 30));
    paperService.decide(orderId, true, owner, "approve with mapping");
    deleteMapping();

    CLOCK.set(ist(FILL, 10, 0));
    assertThat(
            paperService.fillDuringSession(
                orderId, FILL, providerKey, bar(FILL, "105", "107", "104", "106", 300_000), null))
        .as("the direct fill is refused without a current mapping")
        .isFalse();
    assertThat(statusOf(orderId)).isEqualTo("APPROVED");
    assertThat(repo.positions(ACCOUNT)).as("no position opened").isEmpty();
    assertThat(cashOf(ACCOUNT)).as("cash unchanged").isEqualByComparingTo("1000000");
  }

  /**
   * Mapping lost during the provider fetch: the fill worker selects the approved order, then the
   * mapping is removed while the provider is called. The order is not filled.
   */
  @Test
  void aMappingLostDuringTheFetchIsNotFilled() throws Exception {
    completedEodThrough(BREAKOUT);
    grantEligibility("profile: mapping lost during fetch");
    assertThat(runPaperJobAt(ist(BREAKOUT, 20, 15)))
        .as("the breakout session is owed and processed")
        .isEqualTo(JobRunner.Result.RAN);
    long orderId = repo.orders(ACCOUNT, "PROPOSED", 50).get(0).id();
    CLOCK.set(ist(FILL, 8, 30));
    paperService.decide(orderId, true, owner, "approve with mapping");
    assertThat(statusOf(orderId)).isEqualTo("APPROVED");

    CLOCK.set(ist(FILL, 10, 0));
    SYNTHETIC.beforeEachCall = this::deleteMapping;
    try {
      fills.fillApproved();
    } finally {
      SYNTHETIC.beforeEachCall = () -> {};
    }
    assertThat(statusOf(orderId))
        .as("mapping lost during the fetch: not filled")
        .isEqualTo("APPROVED");
    assertThat(repo.positions(ACCOUNT)).as("no position opened").isEmpty();
  }

  private BigDecimal cashOf(long accountId) {
    return jdbc.sql("SELECT cash FROM paper_account WHERE id = :id")
        .param("id", accountId)
        .query(BigDecimal.class)
        .single();
  }

  /** The scheduler's registered task names, as the scheduler holds them. */
  private List<String> scheduledTaskNames() {
    return context.getBeansOfType(ScheduledTaskHolder.class).values().stream()
        .flatMap(holder -> holder.getScheduledTasks().stream())
        .map(task -> task.getTask().toString())
        .toList();
  }

  /** The runnable the scheduler calls for the fill worker's registered task. */
  private Runnable scheduledFillRunnable(String methodName) {
    return context.getBeansOfType(ScheduledTaskHolder.class).values().stream()
        .flatMap(holder -> holder.getScheduledTasks().stream())
        .map(ScheduledTask::getTask)
        .filter(task -> task.toString().endsWith("PaperSessionFills." + methodName))
        .map(task -> task.getRunnable())
        .findFirst()
        .orElseThrow(() ->
            new AssertionError(
                "no scheduled task for " + methodName + ": " + scheduledTaskNames()));
  }

  /**
   * The scheduler registers the fill worker's entry point, and not the test-only reset. A missing
   * or moved annotation would silently stop the production fill schedule, so this is asserted
   * directly.
   */
  @Test
  void theSchedulerRegistersTheFillWorkerAndNotItsTestReset() throws Exception {
    assertThat(scheduledTaskNames())
        .as("the fill worker is a registered scheduled task")
        .anyMatch(name -> name.endsWith("PaperSessionFills.fillApproved"));
    assertThat(scheduledTaskNames())
        .as("the test reset is never a scheduled task")
        .noneMatch(name -> name.endsWith("PaperSessionFills.resetSessionState"));
    assertThat(PaperSessionFills.class.getMethod("fillApproved").getAnnotation(Scheduled.class))
        .as("fillApproved carries the production schedule")
        .isNotNull();
    assertThat(
            PaperSessionFills.class
                .getDeclaredMethod("resetSessionState")
                .isAnnotationPresent(Scheduled.class))
        .as("the test reset is not annotated")
        .isFalse();
  }

  /**
   * An approved order is filled by the registered scheduled task, with no direct call to the worker
   * from the test. The scheduler calls this same runnable; the test only triggers it once.
   */
  @Test
  void theRegisteredFillTaskFillsAnApprovedOrderWithoutADirectCall() throws Exception {
    completedEodThrough(BREAKOUT);
    grantEligibility("profile: scheduler-driven fill");
    assertThat(runPaperJobAt(ist(BREAKOUT, 20, 15)))
        .as("the breakout session is owed and processed")
        .isEqualTo(JobRunner.Result.RAN);
    long orderId = repo.orders(ACCOUNT, "PROPOSED", 50).get(0).id();
    CLOCK.set(ist(FILL, 8, 30));
    paperService.decide(orderId, true, owner, "approve for the scheduled fill");
    assertThat(statusOf(orderId)).isEqualTo("APPROVED");

    CLOCK.set(ist(FILL, 10, 0));
    scheduledFillRunnable("fillApproved").run();
    assertThat(statusOf(orderId)).as("filled by the registered task").isEqualTo("FILLED");
  }

  /**
   * The share's key is replaced while the provider is being read. The worker read the price under
   * the old key, so the fill is refused. The order stays APPROVED, and nothing is booked.
   */
  @Test
  void aKeyReplacedDuringTheFetchIsNotFilled() throws Exception {
    long orderId = approvedOrderWithKeyReplacedDuringFetch("UPSTOX|REPLACED-" + System.nanoTime());
    assertThat(statusOf(orderId))
        .as("the price was read under a key that is no longer current")
        .isEqualTo("APPROVED");
    assertThat(repo.positions(ACCOUNT)).as("no position opened").isEmpty();
    assertThat(cashOf(ACCOUNT)).as("cash unchanged").isEqualByComparingTo("1000000");
  }

  /** A key replaced by a blank value during the fetch is refused, not treated as mapped. */
  @Test
  void aBlankKeyReplacedDuringTheFetchIsNotFilled() throws Exception {
    long orderId = approvedOrderWithKeyReplacedDuringFetch("   ");
    assertThat(statusOf(orderId)).as("a blank key is no mapping").isEqualTo("APPROVED");
    assertThat(repo.positions(ACCOUNT)).as("no position opened").isEmpty();
  }

  /** Positive control: the same key written again during the fetch is still the current key. */
  @Test
  void aKeyRewrittenWithTheSameValueDuringTheFetchIsStillFilled() throws Exception {
    long orderId = approvedOrderWithKeyReplacedDuringFetch(providerKey);
    assertThat(statusOf(orderId)).as("the observed key is still current").isEqualTo("FILLED");
  }

  /**
   * Approves the proposal, then runs the fill worker while the provider call writes the replacement
   * key. Returns the order id.
   */
  private long approvedOrderWithKeyReplacedDuringFetch(String replacement) throws Exception {
    completedEodThrough(BREAKOUT);
    grantEligibility("profile: key replaced during fetch");
    assertThat(runPaperJobAt(ist(BREAKOUT, 20, 15)))
        .as("the breakout session is owed and processed")
        .isEqualTo(JobRunner.Result.RAN);
    long orderId = repo.orders(ACCOUNT, "PROPOSED", 50).get(0).id();
    CLOCK.set(ist(FILL, 8, 30));
    paperService.decide(orderId, true, owner, "approve before the replacement");
    assertThat(statusOf(orderId)).isEqualTo("APPROVED");

    CLOCK.set(ist(FILL, 10, 0));
    SYNTHETIC.beforeEachCall = () -> replaceKey(replacement);
    try {
      fills.fillApproved();
    } finally {
      SYNTHETIC.beforeEachCall = () -> {};
    }
    return orderId;
  }

  private void replaceKey(String replacement) {
    jdbc.sql(
            "UPDATE instrument_provider_key SET provider_key = :k"
                + " WHERE instrument_id = :id AND provider = :p")
        .param("k", replacement)
        .param("id", instrumentId)
        .param("p", provider.name())
        .update();
  }

  /**
   * Runs the registered scheduled task whose name ends with {@code suffix}, as the scheduler does.
   */
  private void runScheduled(String suffix) {
    context.getBeansOfType(ScheduledTaskHolder.class).values().stream()
        .flatMap(holder -> holder.getScheduledTasks().stream())
        .map(ScheduledTask::getTask)
        .filter(task -> task.toString().endsWith(suffix))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no scheduled task " + suffix))
        .getRunnable()
        .run();
  }

  private long countRows(String table) {
    return jdbc.sql("select count(*) from " + table).query(Long.class).single();
  }

  /**
   * End to end on the scheduler's own tasks, on synthetic data with no provider call. The stored
   * signal is read by the read-only reference first, which writes nothing. The registered paper job
   * then proposes at its evening time, the owner approves over HTTP before the open, and the
   * registered fill task fills at the open. The test calls neither the job nor the worker directly.
   */
  @Test
  void theScheduledPaperWorkflowRunsFromEndOfDayToFillOnItsOwnTasks() throws Exception {
    completedEodThrough(BREAKOUT);
    var browser = new TestSessions.Browser(port);
    assertThat(browser.signIn(owner, PASSWORD).statusCode()).isEqualTo(204);
    CLOCK.set(ist(BREAKOUT, 20, 5));
    assertThat(
            browser
                .postJson(grantPath(), "{\"note\":\"profile: scheduled workflow\"}")
                .statusCode())
        .isEqualTo(200);

    // Friday-style reference: the stored signal for the breakout session, read without any write.
    storeRanking(BREAKOUT, 75);
    long ordersBefore = countRows("paper_order");
    long equityBefore = countRows("paper_equity");
    var reference = signalReference.of("52w-high-breakout", BREAKOUT);
    assertThat(reference.processed()).as("the reference never reports processing").isFalse();
    assertThat(reference.executionSession()).isEqualTo(FILL);
    assertThat(countRows("paper_order"))
        .as("the reference writes no orders")
        .isEqualTo(ordersBefore);
    assertThat(countRows("paper_equity"))
        .as("the reference writes no equity")
        .isEqualTo(equityBefore);

    // The evening job (its registered task) proposes the breakout entry after the close.
    CLOCK.set(ist(BREAKOUT, 20, 15));
    runScheduled("PaperTradingConfig$Trigger_.paperTrading");
    // Other suites' shares can also qualify on the shared database; this test's share is the
    // subject.
    assertThat(proposalsFor(instrumentId))
        .as("the scheduled job proposed this share once")
        .isEqualTo(1);
    long orderId =
        repo.orders(ACCOUNT, "PROPOSED", 500).stream()
            .filter(o -> o.instrumentId() == instrumentId)
            .findFirst()
            .orElseThrow()
            .id();

    // The owner approves before the open, over HTTP. The decision is human.
    CLOCK.set(ist(FILL, 8, 30));
    var approve =
        browser.postJson(
            "/api/v1/paper/orders/" + orderId + "/approve",
            "{\"note\":\"approved before the open\"}");
    assertThat(approve.statusCode()).as(approve.body()).isEqualTo(200);

    // The registered fill task fills it at the open.
    CLOCK.set(ist(FILL, 10, 0));
    runScheduled("PaperSessionFills.fillApproved");
    assertThat(statusOf(orderId)).as("filled by the scheduled fill task").isEqualTo("FILLED");
    assertThat(
            repo.positions(ACCOUNT).stream().filter(p -> p.instrumentId() == instrumentId).count())
        .as("one position opened in this share")
        .isEqualTo(1);
  }

  private void grantEligibility(String note) throws Exception {
    var browser = new TestSessions.Browser(port);
    assertThat(browser.signIn(owner, PASSWORD).statusCode()).isEqualTo(204);
    CLOCK.set(ist(BREAKOUT, 20, 5));
    assertThat(browser.postJson(grantPath(), "{\"note\":\"" + note + "\"}").statusCode())
        .isEqualTo(200);
  }

  private long proposalsFor(long instrument) {
    return jdbc.sql(
            "SELECT count(*) FROM paper_order WHERE account_id = :a AND instrument_id = :i"
                + " AND status = 'PROPOSED'")
        .param("a", ACCOUNT)
        .param("i", instrument)
        .query(Long.class)
        .single();
  }

  /**
   * Radar chain while the session's ranking is not stored: the account is owed the session but
   * waits for its ranking. It proposes nothing and writes no equity row for the session. When the
   * ranking is stored, the same session is retried and the stored share is proposed.
   */
  @Test
  void aRadarAccountWaitsForItsRankingThenProposesFromTheSameSession() throws Exception {
    useRadarScreen();
    completedEodThrough(BREAKOUT);
    grantEligibility("profile: radar waits then proposes");

    assertThat(paperService.waitingForRadar(ACCOUNT, BREAKOUT))
        .as("no stored ranking for the session: the account waits")
        .isTrue();
    assertThat(runPaperJobAt(ist(BREAKOUT, 20, 15)))
        .as("the breakout session is owed; the account waits for its ranking")
        .isEqualTo(JobRunner.Result.RAN);
    assertThat(repo.orders(ACCOUNT, "PROPOSED", 50)).as("waiting: no Radar proposal").isEmpty();
    assertThat(equityRows(ACCOUNT, BREAKOUT))
        .as("waiting writes no equity row for the session")
        .isZero();

    storeRanking(BREAKOUT, 75);
    assertThat(paperService.waitingForRadar(ACCOUNT, BREAKOUT))
        .as("the ranking is stored: the account no longer waits")
        .isFalse();
    assertThat(runPaperJobAt(ist(BREAKOUT, 20, 45)))
        .as("the same session is retried once its ranking is stored")
        .isEqualTo(JobRunner.Result.RAN);
    assertThat(proposalsFor(instrumentId))
        .as("the stored qualifying share is proposed for the Radar account")
        .isEqualTo(1L);
  }

  /**
   * Partial data: the end-of-day run is PARTIAL (the job counts it as complete) and this share has
   * no breakout bar. The session is processed, but the share is not proposed from missing data.
   */
  @Test
  void aPartialEodRunDoesNotProposeAShareWithMissingBars() throws Exception {
    completedEodThrough(BREAKOUT, "PARTIAL");
    jdbc.sql(
            """
            DELETE FROM candle WHERE instrument_id = :id AND bar_interval = 'DAY'
                AND ts >= :from AND ts < :to
            """)
        .param("id", instrumentId)
        .param("from", Timestamp.from(ist(BREAKOUT, 0, 0)))
        .param("to", Timestamp.from(ist(BREAKOUT.plusDays(1), 0, 0)))
        .update();
    grantEligibility("profile: partial run, missing bar");

    assertThat(runPaperJobAt(ist(BREAKOUT, 20, 15)))
        .as("a PARTIAL run is complete for the job: the session is processed")
        .isEqualTo(JobRunner.Result.RAN);
    assertThat(proposalsFor(instrumentId))
        .as("a share with missing bars is not proposed from a partial run")
        .isZero();
  }

  private void useRadarScreen() {
    jdbc.sql("UPDATE paper_account SET screen = 'discovery-radar' WHERE id = :id")
        .param("id", ACCOUNT)
        .update();
    jdbc.sql("UPDATE paper_account_settings SET screen = 'discovery-radar' WHERE account_id = :id")
        .param("id", ACCOUNT)
        .update();
  }

  private void deleteStoredRanking(LocalDate session) {
    jdbc.sql("DELETE FROM discovery_ranking WHERE as_of = :d AND candle_source = :s")
        .param("d", session)
        .param("s", provider.name())
        .update();
    jdbc.sql("DELETE FROM discovery_run WHERE as_of = :d AND candle_source = :s")
        .param("d", session)
        .param("s", provider.name())
        .update();
  }

  /** A stored session with this share as the one qualifying row (score at least 60, one tag). */
  private void storeRanking(LocalDate session, int score) {
    deleteStoredRanking(session);
    jdbc.sql(
            """
            INSERT INTO discovery_run (as_of, candle_source, evaluated, scored, skipped, computed_at)
            VALUES (:d, :s, 1, 1, '{}'::jsonb, :now)
            """)
        .param("d", session)
        .param("s", provider.name())
        .param("now", Timestamp.from(ist(session, 19, 0)))
        .update();
    jdbc.sql(
            """
            INSERT INTO discovery_ranking (as_of, candle_source, instrument_id, symbol, name,
                score_rank, score, patterns, factors, unavailable_factors)
            VALUES (:d, :s, :id, 'PFTEST', 'profile radar', 1, :score,
                '["volume-expansion"]'::jsonb, '[]'::jsonb, '[]'::jsonb)
            """)
        .param("d", session)
        .param("s", provider.name())
        .param("id", instrumentId)
        .param("score", score)
        .update();
  }

  private long equityRows(long accountId, LocalDate session) {
    return jdbc.sql("SELECT count(*) FROM paper_equity WHERE account_id = :a AND session_date = :d")
        .param("a", accountId)
        .param("d", session)
        .query(Long.class)
        .single();
  }

  private long jobRunCount() {
    return jdbc.sql("SELECT count(*) FROM job_run WHERE job_name = 'paper-trading-test'")
        .query(Long.class)
        .single();
  }

  /**
   * Runs the paper job through the real runner and returns what the runner reports. A LOCKED result
   * is retried briefly (a startup catch-up may hold the lease); anything else is the answer, and
   * every test asserts it, so a refusal or a failure cannot pass as "nothing to do".
   */
  private JobRunner.Result runPaperJobAt(Instant at) {
    CLOCK.set(at);
    JobRunner.Result result = JobRunner.Result.LOCKED;
    for (int attempt = 0; attempt < 40 && result == JobRunner.Result.LOCKED; attempt++) {
      result = jobRunner.run(paperJob, JobRunRepository.Trigger.MANUAL);
      if (result == JobRunner.Result.LOCKED) {
        try {
          Thread.sleep(250);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          break;
        }
      }
    }
    return result;
  }

  private String grantPath() {
    return "/api/v1/owner/accounts/" + ACCOUNT + "/paper-test/grant";
  }

  private String statusOf(long orderId) {
    return jdbc.sql("SELECT status FROM paper_order WHERE id = :id")
        .param("id", orderId)
        .query(String.class)
        .single();
  }

  private long runtimeRows(long accountId) {
    return jdbc.sql("SELECT count(*) FROM paper_activity_runtime_state WHERE account_id = :id")
        .param("id", accountId)
        .query(Long.class)
        .single();
  }

  private long countOrders(long accountId) {
    return jdbc.sql("SELECT count(*) FROM paper_order WHERE account_id = :id")
        .param("id", accountId)
        .query(Long.class)
        .single();
  }

  private void insertAccount(long id, String name) {
    jdbc.sql(
            """
            INSERT INTO paper_account (id, name, screen, initial_capital, cash, max_positions,
                risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                slippage_bps, go_live_criteria, started_on, created_at, status)
            VALUES (:id, :name, '52w-high-breakout', 1000000, 1000000, 10, 0.01, 0.2, 3, 120,
                false, 5, 'test only', :started, now(), 'ACTIVE')
            ON CONFLICT (id) DO UPDATE SET status = 'ACTIVE', cash = 1000000, started_on = :started
            """)
        .param("id", id)
        .param("name", name)
        .param("started", BREAKOUT)
        .update();
  }

  private long insertInstrument(String symbol, String tag) {
    long id =
        jdbc.sql(
                """
                INSERT INTO instrument (exchange, segment, trading_symbol, series, instrument_type,
                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
                VALUES ('NSE', 'EQ', :s, 'EQ', 'EQ', :s, :isin, 0.05, 1, '2020-01-02', '2020-01-02')
                RETURNING id
                """)
            .param("s", symbol)
            .param("isin", PaperLockedWritesIT.isin(tag))
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            UPDATE instrument SET last_seen_on = (
                SELECT max(last_seen_on) FROM instrument_live WHERE exchange = 'NSE')
            WHERE id = :id
            """)
        .param("id", id)
        .update();
    jdbc.sql(
            """
            INSERT INTO instrument_provider_key (provider, provider_key, instrument_id,
                first_seen_on, last_seen_on)
            VALUES (:p, :k, :id, '2020-01-02', '2020-01-02')
            """)
        .param("p", provider.name())
        .param("k", provider.name() + "|" + symbol)
        .param("id", id)
        .update();
    return id;
  }

  private CandleIngestionService ingestion(List<Candle> bars) {
    var feed =
        new MarketDataProvider() {
          @Override
          public String name() {
            return provider.name();
          }

          @Override
          public Set<Interval> supportedIntervals() {
            return EnumSet.of(Interval.DAY);
          }

          @Override
          public List<Candle> candles(
              String providerKey, Interval interval, LocalDate from, LocalDate to) {
            return bars;
          }
        };
    return new CandleIngestionService(
        feed,
        candleRepository,
        new CandleValidator(calendar, QualityRules.defaults()),
        Clock.fixed(Instant.parse("2026-12-28T00:00:00Z"), MarketZones.IST));
  }

  private static Instant ist(LocalDate date, int hour, int minute) {
    return date.atTime(LocalTime.of(hour, minute)).atZone(MarketZones.IST).toInstant();
  }

  private static Candle bar(LocalDate date, String o, String h, String l, String c, long v) {
    return Candle.daily(
        date, new BigDecimal(o), new BigDecimal(h), new BigDecimal(l), new BigDecimal(c), v);
  }

  /** The controlled clock and the synthetic provider (mocked at the provider boundary). */
  @TestConfiguration
  static class Wiring {
    @Bean
    @Primary
    Clock testClock() {
      return CLOCK;
    }

    @Primary
    @Bean(name = "candleProvider")
    PaperScopedLifecycleIT.SessionProvider candleProvider() {
      return SYNTHETIC;
    }
  }
}
