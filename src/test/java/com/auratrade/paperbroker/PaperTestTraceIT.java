package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.backtest.CostModel;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleIngestionService;
import com.auratrade.marketdata.CandleRepository;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.CandleValidator;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.QualityRules;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.security.AppUserRepository;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.TestSessions;
import com.auratrade.platform.time.MarketZones;
import com.auratrade.screener.ScreenerService;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * OM-27 end-to-end trace on the full application context with the paper-test scope on and no live
 * provider: the owner grants over HTTP, the scoped service proposes, the owner approves, the fill
 * happens at the next open, the owner revokes over HTTP, and the scope refuses the account from
 * then on. The audit log must show the grant before the revocation, in that order.
 *
 * <p>Decisions and fills run on fixed clocks, as in {@code PaperTradingServiceIT}; the HTTP calls
 * run on the real clock, since the grant and the revocation do not depend on the session time.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "auratrade.paper-test.enabled=true",
      "auratrade.paper-test.account-id=" + PaperTestTraceIT.ACCOUNT,
      "auratrade.paper-test.starts-at=2020-01-01T00:00:00+05:30",
      "auratrade.paper-test.ends-at=2099-12-31T23:59:59+05:30"
    })
class PaperTestTraceIT extends PostgresIntegrationTest {

  static final long ACCOUNT = 987654327L;
  static final String PASSWORD = "trace password";

  @Value("${local.server.port}")
  int port;

  @Autowired PaperRepository repo;
  @Autowired PaperScopeGuard guard;
  @Autowired CandleSeriesReader reader;
  @Autowired CandleRepository candleRepository;
  @Autowired ScreenerService screener;
  @Autowired TradingCalendar calendar;
  @Autowired MarketDataProvider provider;
  @Autowired PlatformTransactionManager transactions;
  @Autowired JdbcClient jdbc;
  @Autowired AppUserRepository users;

  private LocalDate d; // breakout session
  private LocalDate n1; // entry fill
  private LocalDate n2; // stop breached
  private long instrument;
  private String symbol;

  @BeforeEach
  void setUp() {
    jdbc.sql(
            """
            INSERT INTO paper_account (id, name, screen, initial_capital, cash, max_positions,
                risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                slippage_bps, go_live_criteria, started_on, created_at, status)
            VALUES (:id, 'trace', '52w-high-breakout', 1000000, 1000000, 10, 0.01, 0.2, 3, 120,
                false, 5, 'test only', '2020-01-01', now(), 'ACTIVE')
            ON CONFLICT (id) DO NOTHING
            """)
        .param("id", ACCOUNT)
        .update();
    for (String sql :
        new String[] {
          "UPDATE paper_account SET status = 'ACTIVE' WHERE id = :id",
          "DELETE FROM paper_test_eligibility_revocation WHERE account_id = :id",
          "DELETE FROM paper_test_eligibility WHERE account_id = :id",
          "DELETE FROM paper_order WHERE account_id = :id"
        }) {
      jdbc.sql(sql).param("id", ACCOUNT).update();
    }
    String tag = Long.toString(System.nanoTime() % 1_000_000_000L);
    symbol = "TR" + tag.substring(0, Math.min(6, tag.length()));
    instrument =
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
    // The screen universe is the live master on the newest last_seen_on for the exchange (see
    // CandleSeriesReader). Other suites leave instruments with later dates, which would exclude
    // this
    // fixture, so it takes that newest date itself.
    jdbc.sql(
            """
            UPDATE instrument SET last_seen_on = (
                SELECT max(last_seen_on) FROM instrument_live WHERE exchange = 'NSE')
            WHERE id = :id
            """)
        .param("id", instrument)
        .update();
    // The provider's own key for the share, so the ingestion path can resolve it by symbol.
    jdbc.sql(
            """
            INSERT INTO instrument_provider_key (provider, provider_key, instrument_id,
                first_seen_on, last_seen_on)
            VALUES (:p, :k, :id, '2020-01-02', '2020-01-02')
            """)
        .param("p", provider.name())
        .param("k", provider.name() + "|" + symbol)
        .param("id", instrument)
        .update();
    List<LocalDate> days =
        calendar.tradingDaysBetween(LocalDate.parse("2024-01-01"), LocalDate.parse("2025-03-31"));
    // 252 flat sessions (high 101, low 99, close 100, 200,000 shares), then the trace's four days.
    int start = days.size() - 257;
    List<Candle> bars = new ArrayList<>();
    for (int i = start; i < start + 252; i++) {
      bars.add(bar(days.get(i), "100", "101", "99", "100", 200_000));
    }
    d = days.get(start + 252);
    n1 = days.get(start + 253);
    n2 = days.get(start + 254);
    // Breakout on 6x volume: sibling suites leave shares with the same bars on 3x in this shared
    // database, and only the ten best are proposed, so a tie would drop this one now and then.
    bars.add(bar(d, "104", "106", "103", "105", 1_200_000));
    bars.add(bar(n1, "105", "107", "104", "106", 300_000)); // entry fills at this open
    bars.add(bar(n2, "104", "104", "90", "92", 400_000)); // low 90 breaches the stop
    // Stored through the real ingestion path (validation, then storage), not raw SQL.
    var result = ingestion(bars).ingest(symbol, Interval.DAY, days.get(start), n2);
    assertThat(result.hasErrors()).isFalse();
    assertThat(result.stored()).isEqualTo(bars.size());
  }

  /** The synthetic feed: it answers for the live provider's name, with the trace's bars only. */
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
        Clock.fixed(Instant.parse("2025-04-15T00:00:00Z"), MarketZones.IST));
  }

  /**
   * Fail closed: a bar with a hard ERROR (high below low) is refused by ingestion, and nothing is
   * stored for the share. Runs on its own fixture so it cannot affect the trace.
   */
  @Test
  void aBarWithAHardErrorIsRefusedAndNothingIsStored() {
    List<LocalDate> days =
        calendar.tradingDaysBetween(LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31"));
    var bad = List.of(bar(days.get(0), "100", "90", "110", "100", 1000)); // high < low
    var result = ingestion(bad).ingest(symbol, Interval.DAY, days.get(0), days.get(0));

    assertThat(result.hasErrors()).isTrue();
    assertThat(result.stored()).isZero();
    assertThat(
            jdbc.sql("select count(*) from candle where instrument_id = :id and ts = :ts")
                .param("id", instrument)
                .param("ts", Timestamp.from(days.get(0).atStartOfDay(MarketZones.IST).toInstant()))
                .query(Long.class)
                .single())
        .as("the refused bar is not stored")
        .isZero();
  }

  @Test
  void grantProposeApproveFillRevokeAndRefuse() throws Exception {
    // 1. The owner grants the marker over HTTP, with the CSRF token and a loopback Host.
    String owner = "trace-owner-" + System.nanoTime() % 1_000_000;
    TestSessions.createUser(users, owner, PASSWORD, Role.OWNER, false);
    var browser = new TestSessions.Browser(port);
    assertThat(browser.signIn(owner, PASSWORD).statusCode()).isEqualTo(204);
    var granted =
        browser.postJson(
            "/api/v1/owner/accounts/" + ACCOUNT + "/paper-test/grant",
            "{\"note\":\"end-to-end trace\"}");
    assertThat(granted.statusCode()).isEqualTo(200);
    assertThat(repo.paperTestEligible(ACCOUNT)).isTrue();

    var scope = guard.scope();
    // 2. The scoped service proposes an entry for the breakout session (decisions run after close).
    var proposed = scopedAt(ist(d, 20, 15), scope).process(ACCOUNT, d);
    assertThat(proposed.entriesProposed()).isPositive();
    var buy =
        repo.orders(ACCOUNT, "PROPOSED", 50).stream()
            .filter(o -> o.instrumentId() == instrument)
            .findFirst()
            .orElseThrow();

    // 3. The owner approves it before the open on the fill date.
    var approved =
        scopedAt(ist(n1, 8, 30), scope).decide(buy.id(), true, owner, "approved in trace");
    assertThat(approved.status()).isEqualTo("APPROVED");

    // 4. The fill happens at the next open, and only for the approved order.
    scopedAt(ist(n1, 20, 15), scope).process(ACCOUNT, n1);
    assertThat(repo.order(buy.id()).orElseThrow().status()).isEqualTo("FILLED");
    assertThat(repo.positions(ACCOUNT))
        .extracting(PaperRepository.Position::instrumentId)
        .contains(instrument);

    // 5. The owner revokes over HTTP: the abort. The revocation has no window check.
    var revoked =
        browser.postJson(
            "/api/v1/owner/accounts/" + ACCOUNT + "/paper-test/revoke",
            "{\"note\":\"abort after fill\"}");
    assertThat(revoked.statusCode()).isEqualTo(200);
    assertThat(repo.paperTestEligible(ACCOUNT)).isFalse();

    // 6. From here on the scope refuses the account at the service boundary.
    assertThatThrownBy(() -> scopedAt(ist(n2, 20, 15), scope).process(ACCOUNT, n2))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("eligibility marker");

    // 7. The audit log shows the grant, then the revocation, in order.
    List<String> actions =
        jdbc.sql("SELECT action FROM audit_event WHERE account_id = :a ORDER BY id")
            .param("a", ACCOUNT)
            .query(String.class)
            .list();
    assertThat(actions).containsSubsequence("PAPER_TEST_GRANTED", "PAPER_TEST_REVOKED");
  }

  private PaperTradingService scopedAt(Instant now, PaperTestScope scope) {
    Clock clock = Clock.fixed(now, java.time.ZoneOffset.UTC);
    return new PaperTradingService(
        repo,
        reader,
        provider,
        screener,
        calendar,
        new TransactionTemplate(transactions),
        jdbc,
        clock,
        CostModel.zerodhaDelivery(),
        new AuditLog(jdbc, clock),
        RadarEntries.NONE,
        new PaperScopeGuard(scope));
  }

  private static Candle bar(LocalDate date, String o, String h, String l, String c, long v) {
    return Candle.daily(
        date, new BigDecimal(o), new BigDecimal(h), new BigDecimal(l), new BigDecimal(c), v);
  }

  private static Instant ist(LocalDate date, int hour, int minute) {
    return date.atTime(LocalTime.of(hour, minute)).atZone(MarketZones.IST).toInstant();
  }
}
