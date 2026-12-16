package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.backtest.CostModel;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.LegacyHistoricalState;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import com.auratrade.screener.ScreenerService;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Paper session and position queries must not return a HISTORICAL_ONLY instrument, even when a
 * corrupt provider-key row points at it (review of PR #248, items 2 and 3). The database has no
 * rule that stops a provider key on a historical identity, so the corrupt reference is created
 * directly. Each refusal has a live control. The live controls also check that live SELL orders
 * (including on CLOSING accounts) and live protective stop and target levels still reach the paper
 * service. Synthetic rows only; each test rolls back.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class HistoricalPaperGuardIT extends PostgresIntegrationTest {

  /** Rows as they existed before V84: the historical guards are off for this transaction only. */
  @BeforeEach
  void legacyHistoricalState() {
    LegacyHistoricalState.disableV84Guards(jdbc);
  }

  private static final LocalDate DAY = LocalDate.parse("2026-12-15");
  private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

  /** Entry 100 with stop 95 gives one-R of 5, so a 2R target is 110. */
  private static final String PLAN_WITH_TARGET =
      """
      {"entry":{"type":"BUY_STOP","trigger":100,"maxPrice":101},
       "stop":95,"targets":[{"rMultiple":2,"fraction":1}]}
      """;

  private static final LocalDate PRIOR = LocalDate.parse("2026-12-14");

  @Autowired JdbcClient jdbc;
  @Autowired PaperRepository paper;
  @Autowired CandleSeriesReader reader;
  @Autowired MarketDataProvider provider;
  @Autowired ScreenerService screener;
  @Autowired TradingCalendar calendar;
  @Autowired PlatformTransactionManager transactions;

  /** The end-of-day session, run on DAY at 20:15 IST as the paper job does. */
  private PaperTradingService session() {
    return sessionAt(ist(DAY, 20, 15));
  }

  private PaperTradingService sessionAt(Instant now) {
    Clock clock = Clock.fixed(now, ZoneOffset.UTC);
    return new PaperTradingService(
        paper,
        reader,
        provider,
        screener,
        calendar,
        new TransactionTemplate(transactions),
        jdbc,
        clock,
        CostModel.zerodhaDelivery(),
        new com.auratrade.platform.audit.AuditLog(jdbc, clock));
  }

  private static Instant ist(LocalDate date, int hour, int minute) {
    return date.atTime(LocalTime.of(hour, minute)).atZone(MarketZones.IST).toInstant();
  }

  private void bar(long instrument, LocalDate date, String o, String h, String l, String c) {
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                                volume, ingested_at)
            values (:id, 'DAY', :source, :ts, :o, :h, :l, :c, 400000, :now)
            """)
        .param("id", instrument)
        .param("source", provider.name())
        .param("ts", Timestamp.from(date.atStartOfDay(MarketZones.IST).toInstant()))
        .param("o", new BigDecimal(o))
        .param("h", new BigDecimal(h))
        .param("l", new BigDecimal(l))
        .param("c", new BigDecimal(c))
        .param("now", Timestamp.from(NOW))
        .update();
  }

  private long positions(long account, long instrument) {
    return jdbc.sql(
            "select count(*) from paper_position where account_id = :account"
                + " and instrument_id = :instrument")
        .param("account", account)
        .param("instrument", instrument)
        .query(Long.class)
        .single();
  }

  private long proposedSells(long account, long instrument) {
    return jdbc.sql(
            "select count(*) from paper_order where account_id = :account"
                + " and instrument_id = :instrument and side = 'SELL' and status = 'PROPOSED'")
        .param("account", account)
        .param("instrument", instrument)
        .query(Long.class)
        .single();
  }

  private String status(long order) {
    return jdbc.sql("select status from paper_order where id = :id")
        .param("id", order)
        .query(String.class)
        .single();
  }

  /** A position with no strategy entry: the kind an owner or manual buy leaves behind. */
  private void manualPosition(long account, long instrument) {
    jdbc.sql(
            """
            insert into paper_position
              (account_id, instrument_id, symbol, quantity, entry_price, entry_date,
               entry_costs, stop_price, sessions_held)
            values (:account, :instrument, 'SYNMAN', 10, 100, '2026-12-01', 5, 90, 1)
            """)
        .param("account", account)
        .param("instrument", instrument)
        .update();
  }

  private long manualSell(long account, long instrument) {
    return jdbc.sql(
            """
            insert into paper_order (account_id, instrument_id, symbol, side, quantity, reason,
              signal_date, fill_date, status, decided_at, created_at)
            values (:account, :instrument, 'SYNSELL', 'SELL', 10, 'MANUAL', '2026-12-14',
              :day, 'APPROVED', :now, :now)
            returning id
            """)
        .param("account", account)
        .param("instrument", instrument)
        .param("day", DAY)
        .param("now", Timestamp.from(NOW))
        .query(Long.class)
        .single();
  }

  /** Not a bean: PaperTradingService constructs it, so the test does the same. */
  private PaperPlanSelection selection() {
    return new PaperPlanSelection(jdbc, tools.jackson.databind.json.JsonMapper.builder().build());
  }

  @Test
  void sessionOrdersOmitAHistoricalInstrumentWithACorruptProviderKey() {
    long account = account("hist-orders");
    long historical = historicalInstrument();
    providerKey(historical, "HISTKEY" + unique());
    long order = approvedOrder(account, historical, "BUY");

    assertThat(paper.sessionOrders(DAY, "UPSTOX"))
        .extracting(PaperRepository.SessionOrder::id)
        .doesNotContain(order);
  }

  @Test
  void sessionOrdersKeepALiveInstrumentControl() {
    long account = account("live-orders");
    long live = liveInstrument();
    String key = "LIVEKEY" + unique();
    providerKey(live, key);
    long order = approvedOrder(account, live, "BUY");

    assertThat(paper.sessionOrders(DAY, "UPSTOX"))
        .filteredOn(o -> o.id() == order)
        .singleElement()
        .satisfies(o -> assertThat(o.providerKey()).isEqualTo(key));
  }

  @Test
  void sessionOrdersKeepALiveSellOnAnActiveAccount() {
    long account = accountWithStatus("live-sell-active", "ACTIVE");
    long live = liveInstrument();
    providerKey(live, "LIVEKEY" + unique());
    long order = approvedOrder(account, live, "SELL");

    assertThat(paper.sessionOrders(DAY, "UPSTOX"))
        .filteredOn(o -> o.id() == order)
        .singleElement()
        .satisfies(o -> assertThat(o.buy()).isFalse());
  }

  @Test
  void sessionOrdersKeepALiveSellOnAClosingAccount() {
    long account = accountWithStatus("live-sell-closing", "CLOSING");
    long live = liveInstrument();
    providerKey(live, "LIVEKEY" + unique());
    long order = approvedOrder(account, live, "SELL");

    assertThat(paper.sessionOrders(DAY, "UPSTOX"))
        .filteredOn(o -> o.id() == order)
        .singleElement()
        .satisfies(o -> assertThat(o.buy()).isFalse());
  }

  @Test
  void sessionOrdersOmitALiveBuyOnAClosingAccount() {
    long account = accountWithStatus("live-buy-closing", "CLOSING");
    long live = liveInstrument();
    providerKey(live, "LIVEKEY" + unique());
    long order = approvedOrder(account, live, "BUY");

    assertThat(paper.sessionOrders(DAY, "UPSTOX"))
        .extracting(PaperRepository.SessionOrder::id)
        .doesNotContain(order);
  }

  @Test
  void sessionOrdersOmitAHistoricalSellOnAClosingAccount() {
    long account = accountWithStatus("hist-sell-closing", "CLOSING");
    long historical = historicalInstrument();
    providerKey(historical, "HISTKEY" + unique());
    long order = approvedOrder(account, historical, "SELL");

    assertThat(paper.sessionOrders(DAY, "UPSTOX"))
        .extracting(PaperRepository.SessionOrder::id)
        .doesNotContain(order);
  }

  @Test
  void watchOmitsAHistoricalPositionWithACorruptProviderKey() {
    long account = account("hist-watch");
    long historical = historicalInstrument();
    providerKey(historical, "HISTKEY" + unique());
    long run = strategyRun("UPSTOX");
    evaluation(run, historical, PLAN_WITH_TARGET);
    long order = filledEntry(account, historical);
    authorization(order, run, historical);
    position(account, historical, order);

    assertThat(selection().watch("UPSTOX", DAY))
        .extracting(PaperPlanSelection.WatchedPosition::entryOrderId)
        .doesNotContain(order);
  }

  @Test
  void watchKeepsALivePositionStopAndTargetControl() {
    long account = account("live-watch");
    long live = liveInstrument();
    String key = "LIVEKEY" + unique();
    providerKey(live, key);
    long run = strategyRun("UPSTOX");
    evaluation(run, live, PLAN_WITH_TARGET);
    long order = filledEntry(account, live);
    authorization(order, run, live);
    position(account, live, order);

    assertThat(selection().watch("UPSTOX", DAY))
        .filteredOn(w -> w.entryOrderId() == order)
        .singleElement()
        .satisfies(w -> {
          assertThat(w.providerKey()).isEqualTo(key);
          assertThat(w.stop()).isEqualByComparingTo("90");
          assertThat(w.target()).isEqualByComparingTo("110");
        });
  }

  @Test
  void historicalExposureReportsAHistoricalPositionAndAnOpenOrder() {
    long account = account("exposure-hist");
    long historical = historicalInstrument();
    long entry = filledEntry(account, historical);
    long run = strategyRun("UPSTOX");
    evaluation(run, historical, PLAN_WITH_TARGET);
    authorization(entry, run, historical);
    position(account, historical, entry);
    long sell = approvedOrder(account, historical, "SELL");

    assertThat(paper.historicalExposure(account))
        .extracting(
            PaperRepository.HistoricalExposure::kind, PaperRepository.HistoricalExposure::orderId)
        .contains(
            org.assertj.core.groups.Tuple.tuple("POSITION", entry),
            org.assertj.core.groups.Tuple.tuple("ORDER", sell));
  }

  @Test
  void historicalExposureIsEmptyForLiveExposureControl() {
    long account = account("exposure-live");
    long live = liveInstrument();
    providerKey(live, "LIVEKEY" + unique());
    long entry = filledEntry(account, live);
    long run = strategyRun("UPSTOX");
    evaluation(run, live, PLAN_WITH_TARGET);
    authorization(entry, run, live);
    position(account, live, entry);
    approvedOrder(account, live, "SELL");

    assertThat(paper.historicalExposure(account)).isEmpty();
  }

  @Test
  void entrySelectionOmitsAHistoricalInstrument() {
    long historical = historicalInstrument();
    long run = strategyRun("UPSTOX");
    evaluation(run, historical, PLAN_WITH_TARGET);

    assertThat(selection().recentRuns(historical, DAY, "UPSTOX", NOW.plusSeconds(3600)))
        .doesNotContain(run);
  }

  @Test
  void entrySelectionKeepsALiveInstrumentControl() {
    long live = liveInstrument();
    long run = strategyRun("UPSTOX");
    evaluation(run, live, PLAN_WITH_TARGET);

    assertThat(selection().recentRuns(live, DAY, "UPSTOX", NOW.plusSeconds(3600))).contains(run);
  }

  @Test
  void sessionNeverFillsAnApprovedBuyOnAHistoricalInstrument() {
    long account = account("session-hist-buy");
    long historical = historicalInstrument();
    bar(historical, PRIOR, "99", "101", "98", "100");
    bar(historical, DAY, "100", "102", "99", "101");
    long order = approvedOrder(account, historical, "BUY");

    session().process(account, DAY);

    assertThat(status(order)).isEqualTo("APPROVED");
    assertThat(positions(account, historical)).isZero();
  }

  @Test
  void sessionFillsAnApprovedBuyOnALiveInstrumentControl() {
    long account = account("session-live-buy");
    long live = liveInstrument();
    providerKey(live, "LIVEKEY" + unique());
    bar(live, PRIOR, "99", "101", "98", "100");
    bar(live, DAY, "100", "102", "99", "101");
    long order = approvedOrder(account, live, "BUY");

    session().process(account, DAY);

    assertThat(status(order)).isEqualTo("FILLED");
    assertThat(positions(account, live)).isEqualTo(1);
  }

  @Test
  void sessionProposesNoStopExitForAHistoricalPosition() {
    long account = account("session-hist-stop");
    long historical = historicalInstrument();
    bar(historical, PRIOR, "99", "101", "98", "100");
    bar(historical, DAY, "95", "96", "80", "85");
    manualPosition(account, historical);

    session().process(account, DAY);

    assertThat(proposedSells(account, historical)).isZero();
  }

  @Test
  void sessionProposesAStopExitForALiveManualPositionControl() {
    long account = account("session-live-stop");
    long live = liveInstrument();
    providerKey(live, "LIVEKEY" + unique());
    bar(live, PRIOR, "99", "101", "98", "100");
    bar(live, DAY, "95", "96", "80", "85");
    manualPosition(account, live);

    session().process(account, DAY);

    assertThat(proposedSells(account, live)).isEqualTo(1);
  }

  @Test
  void sessionOrdersKeepALiveManualSell() {
    long account = account("manual-sell-live");
    long live = liveInstrument();
    providerKey(live, "LIVEKEY" + unique());
    long order = manualSell(account, live);

    assertThat(paper.sessionOrders(DAY, "UPSTOX"))
        .extracting(PaperRepository.SessionOrder::id)
        .contains(order);
  }

  @Test
  void sessionOrdersOmitAHistoricalManualSell() {
    long account = account("manual-sell-hist");
    long historical = historicalInstrument();
    providerKey(historical, "HISTKEY" + unique());
    long order = manualSell(account, historical);

    assertThat(paper.sessionOrders(DAY, "UPSTOX"))
        .extracting(PaperRepository.SessionOrder::id)
        .doesNotContain(order);
  }

  @Test
  void mixedExposureBlocksNewEntriesButKeepsLiveExits() {
    long account = account("mixed-exposure-exit");
    long historical = historicalInstrument();
    long live = liveInstrument();
    providerKey(live, "LIVEKEY" + unique());
    manualPosition(account, historical);
    manualPosition(account, live);
    bar(live, PRIOR, "99", "101", "98", "100");
    bar(live, DAY, "95", "96", "80", "85");

    var r = session().process(account, DAY);

    assertThat(proposedSells(account, live)).isEqualTo(1);
    assertThat(proposedSells(account, historical)).isZero();
    assertThat(r.note()).contains("open exposure outside the live master");
    assertThat(auditCount(account, "PAPER_HISTORICAL_EXPOSURE")).isEqualTo(1);
  }

  @Test
  void mixedExposureUnfillsALiveApprovedBuy() {
    long account = account("mixed-exposure-buy");
    long historical = historicalInstrument();
    long live = liveInstrument();
    providerKey(live, "LIVEKEY" + unique());
    manualPosition(account, historical);
    bar(live, PRIOR, "99", "101", "98", "100");
    bar(live, DAY, "100", "102", "99", "101");
    long order = approvedOrder(account, live, "BUY");

    session().process(account, DAY);

    assertThat(status(order)).isEqualTo("UNFILLED");
    assertThat(positions(account, live)).isZero();
  }

  @Test
  void manualBuyIsRefusedWhileTheAccountHoldsHistoricalExposure() {
    long account = account("manual-buy-exposure");
    long historical = historicalInstrument();
    long live = liveInstrument();
    providerKey(live, "LIVEKEY" + unique());
    manualPosition(account, historical);
    bar(live, PRIOR, "99", "101", "98", "100");
    bar(live, DAY, "100", "102", "99", "101");
    String symbol =
        jdbc.sql("select trading_symbol from instrument where id = :id")
            .param("id", live)
            .query(String.class)
            .single();

    var preview = session().previewManualBuy(account, symbol);

    assertThat(preview.blockers())
        .anyMatch(b -> b.contains("open exposure outside the live master"));
    assertThat(preview.allowed()).isFalse();
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> session().placeManualBuy(account, symbol, 1, null, "owner", null))
        .hasMessageContaining("open exposure outside the live master");
    assertThat(positions(account, live)).isZero();
  }

  @Test
  void manualBuyPreviewHasNoExposureBlockerForAnAccountWithoutHistoricalExposure() {
    long account = account("manual-buy-clean");
    long live = liveInstrument();
    providerKey(live, "LIVEKEY" + unique());
    bar(live, PRIOR, "99", "101", "98", "100");
    bar(live, DAY, "100", "102", "99", "101");
    String symbol =
        jdbc.sql("select trading_symbol from instrument where id = :id")
            .param("id", live)
            .query(String.class)
            .single();

    var preview = session().previewManualBuy(account, symbol);

    assertThat(preview.blockers())
        .noneMatch(b -> b.contains("open exposure outside the live master"));
  }

  /** A live share with the prior and session-day candles the intraday fill path needs. */
  private long liveWithBars() {
    long live = liveInstrument();
    providerKey(live, "LIVEKEY" + unique());
    bar(live, PRIOR, "99", "101", "98", "100");
    bar(live, DAY, "105", "106", "104", "105");
    return live;
  }

  private void priorEquity(long account) {
    jdbc.sql(
            """
            insert into paper_equity (account_id, session_date, cash, equity, positions)
            values (:account, :prior, 1000000, 1000000, 0)
            """)
        .param("account", account)
        .param("prior", PRIOR)
        .update();
  }

  /** An APPROVED order decided before the open, so the session-open fill may take it. */
  private long approvedBeforeOpen(long account, long instrument, String side) {
    return jdbc.sql(
            """
            insert into paper_order (account_id, instrument_id, symbol, side, quantity, reason,
              signal_date, fill_date, status, decided_at, created_at, stop_price)
            values (:account, :instrument, 'SYNORD', :side, 10, :reason, :prior, :day,
              'APPROVED', :decided, :now, 95)
            returning id
            """)
        .param("account", account)
        .param("instrument", instrument)
        .param("side", side)
        .param("reason", side.equals("BUY") ? "ENTRY" : "STOP")
        .param("prior", PRIOR)
        .param("day", DAY)
        .param("decided", Timestamp.from(ist(DAY, 8, 0)))
        .param("now", Timestamp.from(NOW))
        .query(Long.class)
        .single();
  }

  private long proposedBuy(long account, long instrument) {
    return jdbc.sql(
            """
            insert into paper_order (account_id, instrument_id, symbol, side, quantity, reason,
              signal_date, fill_date, status, created_at, stop_price)
            values (:account, :instrument, 'SYNORD', 'BUY', 10, 'ENTRY', :prior, :day,
              'PROPOSED', :now, 95)
            returning id
            """)
        .param("account", account)
        .param("instrument", instrument)
        .param("prior", PRIOR)
        .param("day", DAY)
        .param("now", Timestamp.from(NOW))
        .query(Long.class)
        .single();
  }

  private static final Candle OPEN =
      Candle.daily(
          DAY,
          new BigDecimal("105"),
          new BigDecimal("106"),
          new BigDecimal("104"),
          new BigDecimal("105"),
          100_000L);

  @Test
  void intradayBuyFillIsRefusedWhileTheAccountHoldsHistoricalExposure() {
    long account = account("intraday-buy-exposure");
    manualPosition(account, historicalInstrument());
    priorEquity(account);
    long live = liveWithBars();
    long buy = approvedBeforeOpen(account, live, "BUY");

    assertThat(sessionAt(ist(DAY, 9, 16)).fillDuringSession(buy, DAY, OPEN, null)).isFalse();

    assertThat(status(buy)).isEqualTo("APPROVED");
    assertThat(positions(account, live)).isZero();
  }

  @Test
  void intradayBuyFillIsAllowedWithoutHistoricalExposure() {
    long account = account("intraday-buy-clean");
    priorEquity(account);
    long live = liveWithBars();
    long buy = approvedBeforeOpen(account, live, "BUY");

    assertThat(sessionAt(ist(DAY, 9, 16)).fillDuringSession(buy, DAY, OPEN, null)).isTrue();

    assertThat(positions(account, live)).isEqualTo(1);
  }

  @Test
  void intradaySellFillIsKeptWhileTheAccountHoldsHistoricalExposure() {
    long account = account("intraday-sell-exposure");
    manualPosition(account, historicalInstrument());
    priorEquity(account);
    long live = liveWithBars();
    manualPosition(account, live);
    long sell = approvedBeforeOpen(account, live, "SELL");

    assertThat(sessionAt(ist(DAY, 9, 16)).fillDuringSession(sell, DAY, OPEN, null)).isTrue();

    assertThat(status(sell)).isEqualTo("FILLED");
    assertThat(positions(account, live)).isZero();
  }

  @Test
  void approvingABuyIsRefusedWhileTheAccountHoldsHistoricalExposure() {
    long account = account("approve-buy-exposure");
    manualPosition(account, historicalInstrument());
    priorEquity(account);
    long live = liveWithBars();
    long buy = proposedBuy(account, live);

    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> sessionAt(ist(DAY, 8, 0)).decide(buy, true, "owner", null))
        .hasMessageContaining("open exposure outside the live master");
    assertThat(status(buy)).isEqualTo("PROPOSED");

    // Rejection still works, so an owner can clear a buy that should not proceed.
    sessionAt(ist(DAY, 8, 0)).decide(buy, false, "owner", null);
    assertThat(status(buy)).isEqualTo("REJECTED");
  }

  @Test
  void approvingABuyIsAllowedWithoutHistoricalExposure() {
    long account = account("approve-buy-clean");
    priorEquity(account);
    long live = liveWithBars();
    long buy = proposedBuy(account, live);

    sessionAt(ist(DAY, 8, 0)).decide(buy, true, "owner", null);

    assertThat(status(buy)).isEqualTo("APPROVED");
  }

  private long auditCount(long account, String action) {
    return jdbc.sql(
            "select count(*) from audit_event where account_id = :account and action = :action")
        .param("account", account)
        .param("action", action)
        .query(Long.class)
        .single();
  }

  private static String unique() {
    return UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
  }

  private long historicalInstrument() {
    return jdbc.sql(
            """
            insert into instrument (exchange, isin, identity_scope)
            values ('NSE', :isin, 'HISTORICAL_ONLY')
            returning id
            """)
        .param("isin", "IN" + unique().substring(0, 9) + "7")
        .query(Long.class)
        .single();
  }

  private long liveInstrument() {
    String isin = "IN" + unique().substring(0, 9) + "7";
    return jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', 'SYNTHETIC', :isin, 0.05, 1,
                    '2014-01-01', '2026-12-13')
            returning id
            """)
        .param("symbol", "SYN" + unique().substring(0, 6))
        .param("isin", isin)
        .query(Long.class)
        .single();
  }

  private void providerKey(long instrumentId, String key) {
    jdbc.sql(
            """
            insert into instrument_provider_key
              (provider, provider_key, instrument_id, first_seen_on, last_seen_on)
            values ('UPSTOX', :key, :id, '2026-01-01', '2026-12-31')
            """)
        .param("key", key)
        .param("id", instrumentId)
        .update();
  }

  private long account(String name) {
    return accountWithStatus(name, "ACTIVE");
  }

  private long accountWithStatus(String name, String status) {
    return jdbc.sql(
            """
            insert into paper_account (name, screen, initial_capital, cash, max_positions,
              risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
              slippage_bps, go_live_criteria, started_on, created_at, status)
            values (:name, 'screen-x', 1000000, 1000000, 10, 0.01, 0.2, 3, 120, true, 5,
                    'synthetic criteria', '2026-12-01', :now, :status)
            returning id
            """)
        .param("name", name + unique())
        .param("now", Timestamp.from(NOW))
        .param("status", status)
        .query(Long.class)
        .single();
  }

  private long approvedOrder(long account, long instrument, String side) {
    return jdbc.sql(
            """
            insert into paper_order (account_id, instrument_id, symbol, side, quantity, reason,
              signal_date, fill_date, status, decided_at, created_at, stop_price)
            values (:account, :instrument, 'SYNORD', :side, 10, 'ENTRY', '2026-12-14',
              :day, 'APPROVED', :now, :now, 95)
            returning id
            """)
        .param("account", account)
        .param("instrument", instrument)
        .param("side", side)
        .param("day", DAY)
        .param("now", Timestamp.from(NOW))
        .query(Long.class)
        .single();
  }

  private long filledEntry(long account, long instrument) {
    return jdbc.sql(
            """
            insert into paper_order (account_id, instrument_id, symbol, side, quantity, reason,
              signal_date, fill_date, status, fill_price, filled_at, created_at)
            values (:account, :instrument, 'SYNFILL', 'BUY', 10, 'ENTRY', '2026-12-14',
              '2026-12-15', 'FILLED', 100, :now, :now)
            returning id
            """)
        .param("account", account)
        .param("instrument", instrument)
        .param("now", Timestamp.from(NOW))
        .query(Long.class)
        .single();
  }

  private long strategyRun(String provider) {
    jdbc.sql(
            """
            insert into strategy_version
              (strategy_id, version, name, description, descriptor, parameters, registered_at)
            values ('paper-fixture', '1.0.0', 'Fixture', 'Tests', '{"style":"SWING"}', '{}', :now)
            on conflict do nothing
            """)
        .param("now", Timestamp.from(NOW))
        .update();
    String hash = unique() + unique() + unique() + unique() + unique() + unique();
    return jdbc.sql(
            """
            insert into strategy_run
              (strategy_id, strategy_version, session_date, status, provider, universe_scope,
               universe_count, universe_hash, data_as_of, regime_read_seq, canonical_inputs,
               input_hash, idempotency_key, evaluation_count, covered_count, passed_count,
               partial_count, failed_count, not_evaluated_count, skipped_count, error_count,
               coverage_pct, app_version, started_at, completed_at)
            values ('paper-fixture', '1.0.0', :day, 'COMPLETED', :provider, 'ALL_EQ',
              1, :hash, :day, 0, '{}', :hash, :key, 1, 1, 1, 0, 0, 0, 0, 0, 100, 'fixture',
              :now, :now)
            returning id
            """)
        .param("day", DAY)
        .param("provider", provider)
        .param("hash", hash.substring(0, 64).toLowerCase())
        .param(
            "key",
            (unique() + unique() + unique() + unique() + unique() + unique())
                .substring(0, 64)
                .toLowerCase())
        .param("now", Timestamp.from(NOW))
        .query(Long.class)
        .single();
  }

  private void evaluation(long run, long instrument, String plan) {
    jdbc.sql(
            """
            insert into strategy_evaluation
              (run_id, instrument_id, symbol, evaluation_status, score, explanation, trade_plan)
            values (:run, :instrument, 'SYNEVAL', 'PASSED', 85, 'fixture', cast(:plan as jsonb))
            """)
        .param("run", run)
        .param("instrument", instrument)
        .param("plan", plan)
        .update();
  }

  private void authorization(long order, long run, long instrument) {
    jdbc.sql(
            """
            insert into paper_strategy_authorization
              (entry_order_id, run_id, instrument_id, first_session, last_session)
            values (:order, :run, :instrument, '2026-12-15', '2026-12-15')
            """)
        .param("order", order)
        .param("run", run)
        .param("instrument", instrument)
        .update();
  }

  private void position(long account, long instrument, long entryOrder) {
    jdbc.sql(
            """
            insert into paper_position
              (account_id, instrument_id, symbol, quantity, entry_price, entry_date,
               entry_costs, stop_price, sessions_held, strategy_entry_order_id,
               strategy_entry_quantity)
            values (:account, :instrument, 'SYNPOS', 10, 100, '2026-12-15',
               5, 90, 1, :order, 10)
            """)
        .param("account", account)
        .param("instrument", instrument)
        .param("order", entryOrder)
        .update();
  }
}
