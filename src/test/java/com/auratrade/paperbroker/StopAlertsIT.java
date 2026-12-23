package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.LiveMarketTick;
import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.notifications.NotificationKind;
import com.auratrade.platform.notifications.Notifications;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Made-up shares; Monday 7 December 2026 is the session, Friday the 4th the one before. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class StopAlertsIT extends PostgresIntegrationTest {

  private static final Instant NOW = Instant.parse("2026-12-07T06:00:00Z");
  private static final LocalDate MONDAY = LocalDate.parse("2026-12-07");
  private static final LocalDate FRIDAY = LocalDate.parse("2026-12-04");
  private static final LocalDate THURSDAY = LocalDate.parse("2026-12-03");

  @Autowired JdbcClient jdbc;
  @Autowired PaperRepository repo;
  @Autowired CandleSeriesReader reader;
  @Autowired MarketDataProvider provider;
  @Autowired PlatformTransactionManager transactions;

  private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
  private final LiveQuoteCache quotes = new LiveQuoteCache(clock);
  private StopAlerts alerts;
  private Notifications notifications;
  private long owner;
  private long account;
  private long share;

  @BeforeEach
  void setUp() {
    jdbc.sql(
            "truncate paper_stop_alert, user_notification, paper_review, paper_equity,"
                + " paper_signal_snapshot, paper_trade, paper_position, paper_order,"
                + " paper_account_settings, paper_account_event, paper_account, candle_quality,"
                + " candle, backfill_item, backfill_request, instrument_provider_key, instrument"
                + " restart identity cascade")
        .update();
    owner = user("stop_owner", "OWNER");
    account =
        jdbc.sql(
                """
                insert into paper_account (name, screen, initial_capital, cash, max_positions,
                    risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                    slippage_bps, go_live_criteria, started_on, created_at)
                values ('swing', '52w-high-breakout', 100000, 100000, 10, 0.01, 0.2, 3, 15, false,
                    5, 'test', '2026-12-01', now())
                returning id
                """)
            .query(Long.class)
            .single();
    share =
        jdbc.sql(
                """
                insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
                values ('NSE', 'EQ', 'ACME', 'BE', 'BE', 'Acme', 'INE000A01017', 0.05, 1,
                    '2026-12-01', '2026-12-07')
                returning id
                """)
            .query(Long.class)
            .single();
    hold(THURSDAY);
    notifications = new Notifications(jdbc, clock);
    alerts =
        new StopAlerts(
            jdbc,
            repo,
            quotes,
            reader,
            provider,
            new TradingCalendar(Set.of(), Set.of(), Set.of(2026)),
            notifications,
            new TransactionTemplate(transactions),
            clock);
  }

  @Test
  void aLivePriceAtOrBelowTheStopAlertsTheOwnerOncePerSession() {
    tick("90.05");
    assertThat(alerts.check()).isZero();

    tick("90");
    assertThat(alerts.check()).isEqualTo(1);
    tick("85");
    assertThat(alerts.check()).isZero();

    assertThat(notifications.list(owner, 10))
        .singleElement()
        .satisfies(n -> {
          assertThat(n.kind()).isEqualTo(NotificationKind.HOLDING_BELOW_STOP);
          assertThat(n.severity()).isEqualTo(Notifications.Severity.CRITICAL);
          assertThat(n.message())
              .startsWith("ACME in swing is at \u20b990.00 (7 Dec 11:")
              .contains("Its stop is \u20b990.00.");
          assertThat(n.link()).isEqualTo("/v2/decision-desk?account=" + account);
        });
  }

  @Test
  void theHolderIsToldInsteadOfTheOwners() {
    long holder = user("stop_holder", "ACCOUNT_USER");
    jdbc.sql("update paper_account set holder_user_id = :h").param("h", holder).update();
    tick("80");

    assertThat(alerts.check()).isEqualTo(1);

    assertThat(notifications.list(holder, 10)).hasSize(1);
    assertThat(notifications.list(owner, 10)).isEmpty();
  }

  @Test
  void theDailyLowCountsWhenThereIsNoLivePriceAndTheNextSessionAlertsAgain() {
    candle(FRIDAY, "95", "89.5", "94");
    assertThat(alerts.check()).isEqualTo(1);
    assertThat(alerts.check()).isZero();
    assertThat(notifications.list(owner, 10).getFirst().message())
        .contains("fell to \u20b989.50 on 4 Dec");

    tick("88"); // Monday
    assertThat(alerts.check()).isEqualTo(1);
  }

  @Test
  void aPriceAboveTheStopTodayOverrulesYesterdaysLow() {
    candle(FRIDAY, "95", "89.5", "94");
    tick("96");
    assertThat(alerts.check()).isZero();
  }

  @Test
  void theEntrySessionAndAPossibleSplitAreHandledAsThePaperJobDoes() {
    jdbc.sql("delete from paper_position").update();
    hold(MONDAY);
    tick("80");
    assertThat(alerts.check()).isZero(); // bought today: the job does not sell it today either

    jdbc.sql("delete from paper_position").update();
    hold(THURSDAY);
    jdbc.sql(
            """
            insert into paper_review (account_id, instrument_id, symbol, kind, session_date,
                previous_close, open_price, gap, detail, status, created_at)
            values (:a, :i, 'ACME', 'POSSIBLE_CORPORATE_ACTION', '2026-12-07', 160, 80, -0.5,
                'gap', 'OPEN', :t)
            """)
        .param("a", account)
        .param("i", share)
        .param("t", Timestamp.from(NOW))
        .update();
    assertThat(alerts.check()).isEqualTo(1);
    assertThat(notifications.list(owner, 10).getFirst().message()).contains("split or bonus");
  }

  private long user(String name, String role) {
    jdbc.sql("delete from app_user where username = :n").param("n", name).update();
    return jdbc.sql(
            """
            insert into app_user (username, display_name, password_hash, role, status, created_at,
                created_by)
            values (:n, :n, 'x', :r, 'ACTIVE', now(), 'test')
            returning id
            """)
        .param("n", name)
        .param("r", role)
        .query(Long.class)
        .single();
  }

  private void hold(LocalDate entered) {
    jdbc.sql(
            """
            insert into paper_position (account_id, instrument_id, symbol, quantity, entry_price,
                entry_date, entry_costs, stop_price, sessions_held)
            values (:a, :i, 'ACME', 10, 100, :d, 1, 90, 1)
            """)
        .param("a", account)
        .param("i", share)
        .param("d", entered)
        .update();
  }

  private void candle(LocalDate day, String high, String low, String close) {
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                volume, ingested_at)
            values (:i, 'DAY', :s, :ts, :c, :h, :l, :c, 10, :t)
            """)
        .param("i", share)
        .param("s", provider.name())
        .param(
            "ts",
            Timestamp.from(
                day.atStartOfDay(com.auratrade.platform.time.MarketZones.IST).toInstant()))
        .param("h", new BigDecimal(high))
        .param("l", new BigDecimal(low))
        .param("c", new BigDecimal(close))
        .param("t", Timestamp.from(NOW))
        .update();
  }

  @AfterEach
  void removeUsers() {
    jdbc.sql("truncate paper_stop_alert, user_notification").update();
    jdbc.sql("update paper_account set holder_user_id = null").update();
    jdbc.sql("delete from app_user where username in ('stop_owner', 'stop_holder')").update();
  }

  private int ticks;

  private void tick(String price) {
    Instant at = NOW.minusSeconds(60 - ++ticks);
    quotes.onTick(new LiveMarketTick(share, "K", at, at, at, Double.parseDouble(price), null));
  }
}
