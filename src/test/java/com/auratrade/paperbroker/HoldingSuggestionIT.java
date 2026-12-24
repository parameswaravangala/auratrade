package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.backtest.CostModel;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.LiveMarketTick;
import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.paperbroker.HoldingSuggestionService.Suggestion;
import com.auratrade.platform.notifications.NotificationKind;
import com.auratrade.platform.notifications.Notifications;
import com.auratrade.platform.time.MarketZones;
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

/** Made-up shares; Monday 7 December 2026, 11:30 IST. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class HoldingSuggestionIT extends PostgresIntegrationTest {
  private static final Instant NOW = Instant.parse("2026-12-07T06:00:00Z");

  @Autowired JdbcClient jdbc;
  @Autowired PaperRepository repo;
  @Autowired PaperTradingService trading;
  @Autowired CandleSeriesReader reader;
  @Autowired MarketDataProvider provider;
  @Autowired PlatformTransactionManager transactions;

  private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
  private final LiveQuoteCache quotes = new LiveQuoteCache(clock);
  private HoldingSuggestionService suggestions;
  private Notifications notifications;
  private long owner;
  private long account;
  private long share;
  private int messages;
  private int ticks;

  @BeforeEach
  void setUp() {
    messages = 0;
    jdbc.sql(
            "truncate holding_suggestion, omega_share_news, omega_link_inbox, paper_stop_alert,"
                + " user_notification, paper_review, paper_equity, paper_signal_snapshot,"
                + " paper_trade, paper_position, paper_order, paper_account_settings,"
                + " paper_account_event, paper_account, candle_quality, candle, backfill_item,"
                + " backfill_request, instrument_provider_key, instrument restart identity cascade")
        .update();
    owner =
        jdbc.sql(
                """
                insert into app_user (username, display_name, password_hash, role, status,
                    created_at, created_by)
                values ('advice_owner', 'x', 'x', 'OWNER', 'ACTIVE', now(), 'test')
                returning id
                """)
            .query(Long.class)
            .single();
    account =
        jdbc.sql(
                """
                insert into paper_account (name, screen, initial_capital, cash, max_positions,
                    risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                    slippage_bps, go_live_criteria, started_on, created_at)
                values ('swing', '52w-high-breakout', 100000, 90000, 10, 0.01, 0.2, 3, 15, false,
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
    jdbc.sql(
            """
            insert into paper_position (account_id, instrument_id, symbol, quantity, entry_price,
                entry_date, entry_costs, stop_price, sessions_held)
            values (:a, :i, 'ACME', 50, 100, '2026-12-03', 5, 90, 1)
            """)
        .param("a", account)
        .param("i", share)
        .update();
    LocalDate day = LocalDate.parse("2026-12-04");
    for (int i = 0; i < 21; day = day.minusDays(1)) {
      if (day.getDayOfWeek().getValue() < 6) {
        bar(day, i % 2 == 0 ? "100" : "101");
        i++;
      }
    }
    TradingCalendar calendar = new TradingCalendar(Set.of(), Set.of(), Set.of(2026));
    notifications = new Notifications(jdbc, clock);
    suggestions =
        new HoldingSuggestionService(
            jdbc,
            repo,
            new PaperLiveValuationService(repo, quotes, clock, reader, provider, calendar),
            trading,
            quotes,
            reader,
            provider,
            calendar,
            CostModel.zerodhaDelivery(),
            notifications,
            new TransactionTemplate(transactions),
            clock);
  }

  @AfterEach
  void removeUser() {
    jdbc.sql("truncate user_notification").update();
    jdbc.sql("delete from app_user where username = 'advice_owner'").update();
  }

  @Test
  void theSuggestionFollowsTheNewsAndThePriceAndEveryChangeIsKept() {
    tick("101");
    assertThat(only().action()).isEqualTo("HOLD");
    assertThat(only().dayChange()).isEqualByComparingTo("0.01");
    assertThat(suggestions.record()).isEqualTo(1);
    assertThat(suggestions.record()).as("unchanged").isZero();

    news("good", false, "2026-12-07T04:30:00Z");
    Suggestion add = only();
    assertThat(add.action()).as(add.reason()).isEqualTo("ADD");
    // Risk 1% of about 95,050 over 11 a share: 86 in all, 50 are held.
    assertThat(add.quantity()).isEqualTo(36);
    assertThat(add.headline()).isEqualTo("Synthetic good");
    assertThat(suggestions.record()).isEqualTo(1);
    assertThat(notifications.list(owner, 10)).as("good news is no warning").isEmpty();

    news("bad", true, "2026-12-07T05:30:00Z");
    assertThat(only().action()).isEqualTo("EXIT");
    assertThat(suggestions.record()).isEqualTo(1);
    assertThat(suggestions.record()).isZero();
    assertThat(notifications.list(owner, 10))
        .singleElement()
        .satisfies(n -> {
          assertThat(n.kind()).isEqualTo(NotificationKind.HOLDING_AT_RISK);
          assertThat(n.message()).startsWith("ACME in swing: Serious").contains("Synthetic bad");
        });

    assertThat(
            jdbc.sql("select action from holding_suggestion order by id")
                .query(String.class)
                .list())
        .containsExactly("HOLD", "ADD", "EXIT");
    assertThatThrownBy(() -> jdbc.sql("delete from holding_suggestion").update())
        .hasMessageContaining("never changed");
    assertThat(jdbc.sql("select count(*) from paper_order").query(Long.class).single()).isZero();
  }

  @Test
  void aStopIsLeftToItsOwnAlertAndOldNewsNoLongerCounts() {
    news("bad", false, "2026-12-03T05:59:00Z"); // more than four days old
    tick("101");
    assertThat(only().action()).isEqualTo("HOLD");
    tick("89");
    assertThat(only().action()).isEqualTo("EXIT");
    assertThat(only().reason()).contains("at or below its stop");
    suggestions.record();
    assertThat(notifications.list(owner, 10)).isEmpty();
  }

  @Test
  void aCorrectedStoryNoLongerCounts() {
    tick("101");
    news("bad", true, "2026-12-07T05:30:00Z");
    assertThat(only().action()).isEqualTo("EXIT");
    jdbc.sql(
            """
            insert into omega_share_news (message_id, place, made_at, received_at, symbol, at,
                headline, link, source, reason, effect, grave)
            select message_id, '02', made_at + interval '1 second', received_at, symbol, at,
                'Correction, too small to matter: ' || headline, link, source, reason, 'unclear',
                false
            from omega_share_news
            """)
        .update();
    assertThat(only().action()).isEqualTo("REVIEW");
    assertThat(only().headline()).startsWith("Correction, too small to matter: Synthetic bad");
    news("bad", false, "2026-12-07T05:31:00Z");
    assertThat(only().action()).as("another story is not corrected by it").isEqualTo("REDUCE");
  }

  @Test
  void anAccountWithoutHoldingsHasNoSuggestions() {
    jdbc.sql("delete from paper_position").update();
    HoldingSuggestionService.View view = suggestions.view(account);
    assertThat(view.suggestions()).isEmpty();
    assertThat(view.newsReceivedAt()).isNull();
    assertThat(suggestions.record()).isZero();
    assertThatThrownBy(() -> suggestions.view(999_999))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private Suggestion only() {
    return suggestions.view(account).suggestions().getFirst();
  }

  private void news(String effect, boolean grave, String at) {
    String id = String.format("%064x", ++messages);
    jdbc.sql(
            """
            insert into omega_link_inbox (seq, message_id, type, correlation_id, causation_id,
                payload, created_at, received_at, request_nonce, status)
            values (:seq, :id, 'SHARE_NEWS', 'c', 'none', '{}', :t, :t, 'n', 'APPLIED')
            """)
        .param("seq", messages)
        .param("id", id)
        .param("t", Timestamp.from(NOW))
        .update();
    jdbc.sql(
            """
            insert into omega_share_news (message_id, place, made_at, received_at, symbol, at,
                headline, link, source, reason, effect, grave)
            values (:id, '01', :t, :t, 'ACME', :at, :headline, null, 'NSE', 'its own filing',
                :effect, :grave)
            """)
        .param("id", id)
        .param("t", Timestamp.from(NOW))
        .param("at", Timestamp.from(Instant.parse(at)))
        .param("headline", "Synthetic " + effect)
        .param("effect", effect)
        .param("grave", grave)
        .update();
  }

  private void tick(String price) {
    Instant at = NOW.minusSeconds(20 - ++ticks);
    quotes.onTick(new LiveMarketTick(share, "K", at, at, at, Double.parseDouble(price), null));
  }

  private void bar(LocalDate day, String close) {
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                volume, ingested_at)
            values (:i, 'DAY', :s, :ts, :c, :c, :c, :c, 1000000, :t)
            """)
        .param("i", share)
        .param("s", provider.name())
        .param("ts", Timestamp.from(day.atStartOfDay(MarketZones.IST).toInstant()))
        .param("c", new BigDecimal(close))
        .param("t", Timestamp.from(NOW))
        .update();
  }
}
