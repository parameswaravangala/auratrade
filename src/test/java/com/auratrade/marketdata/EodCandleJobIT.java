package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.platform.jobs.ScheduledJob.JobWindow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The EOD job over a real Postgres, made-up shares and a scripted fake provider. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class EodCandleJobIT extends PostgresIntegrationTest {

  @Autowired CandleRepository candles;
  @Autowired JdbcClient jdbc;

  private final TradingCalendar calendar = TestCalendars.fixture();
  private final Clock clock = Clock.fixed(Instant.parse("2026-01-23T14:30:00Z"), ZoneOffset.UTC);
  private static final JobWindow FRIDAY =
      new JobWindow(LocalDate.parse("2026-01-23"), LocalDate.parse("2026-01-23"));

  /** Behaviour per provider key: a candle for the day, nothing, a bad candle, or an exception. */
  static final class ScriptedProvider implements MarketDataProvider {
    final java.util.Map<String, Object> script = new java.util.HashMap<>();

    @Override
    public String name() {
      return "FAKE";
    }

    @Override
    public Set<Interval> supportedIntervals() {
      return EnumSet.of(Interval.DAY);
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<Candle> candles(String key, Interval interval, LocalDate from, LocalDate to) {
      Object s = script.getOrDefault(key, "ok");
      if (s instanceof RuntimeException e) {
        throw e;
      }
      if ("none".equals(s)) {
        return List.of();
      }
      BigDecimal p = new BigDecimal("100");
      BigDecimal high = "bad".equals(s) ? new BigDecimal("90") : new BigDecimal("101");
      return List.of(Candle.daily(to, p, high, new BigDecimal("99"), p, 10));
    }
  }

  private final ScriptedProvider provider = new ScriptedProvider();

  /**
   * Adds quote snapshots, three keys per call. Script per key: "ok" (a bar for {@code session}),
   * "none" (left out), "old" (a bar for the session before), "bad" (fails validation).
   */
  static final class SnapshotProvider implements MarketDataProvider, SessionBarProvider {
    final ScriptedProvider history = new ScriptedProvider();
    final java.util.Map<String, String> snapshot = new java.util.HashMap<>();
    final List<List<String>> snapshotCalls = new java.util.ArrayList<>();
    final List<String> historyCalls = new java.util.ArrayList<>();
    LocalDate session;
    LocalDate before;
    LocalDate after;

    @Override
    public String name() {
      return "FAKE";
    }

    @Override
    public Set<Interval> supportedIntervals() {
      return EnumSet.of(Interval.DAY);
    }

    @Override
    public List<Candle> candles(String key, Interval interval, LocalDate from, LocalDate to) {
      historyCalls.add(key + " " + from + ".." + to);
      return history.candles(key, interval, from, to);
    }

    @Override
    public int maxKeysPerCall() {
      return 3;
    }

    @Override
    public java.util.Map<String, Candle> latestSessionBars(List<String> keys) {
      snapshotCalls.add(List.copyOf(keys));
      java.util.Map<String, Candle> out = new java.util.HashMap<>();
      BigDecimal p = new BigDecimal("100");
      for (String k : keys) {
        switch (snapshot.getOrDefault(k, "ok")) {
          case "none" -> {}
          case "old" -> out.put(k, Candle.daily(before, p, p, p, p, 10));
          case "next" -> out.put(k, Candle.daily(after, p, p, p, p, 10));
          case "bad" ->
              out.put(
                  k, Candle.daily(session, p, new BigDecimal("90"), new BigDecimal("99"), p, 10));
          default ->
              out.put(
                  k, Candle.daily(session, p, new BigDecimal("101"), new BigDecimal("99"), p, 10));
        }
      }
      return out;
    }
  }

  private SnapshotProvider snapshots(LocalDate session) {
    var s = new SnapshotProvider();
    s.session = session;
    s.before = calendar.previousTradingDay(session);
    s.after = calendar.nextTradingDay(session);
    return s;
  }

  @Test
  void withSnapshotsTheLastSessionTakesAFewCallsAndThePreviousIsCorrectedLater() {
    addNiftyIndex();
    var s = snapshots(FRIDAY.to());

    var outcome = job(s, 0.9, List.of("NIFTY")).execute(FRIDAY);

    LocalDate thursday = calendar.previousTradingDay(FRIDAY.to());
    // Only NIFTY's previous session is re-read from history; shares get a correction backfill.
    assertThat(s.historyCalls).containsExactly("KN " + thursday + ".." + thursday);
    assertThat(s.snapshotCalls).hasSize(3); // NIFTY, then 4 shares in calls of 3 and 1
    assertThat(stored()).isEqualTo(6); // NIFTY Thursday (history) and Friday, 4 shares Friday
    assertThat(outcome.ok()).isEqualTo(4);
    assertThat(outcome.detail()).contains("4 with a candle for 2026-01-23 (quotes)");
    assertThat(corrected).containsExactly(calendar.previousTradingDay(FRIDAY.to()));
  }

  @Test
  void aSnapshotBarForAnotherSessionIsNotStored() {
    var s = snapshots(FRIDAY.to());
    s.snapshot.put("K1", "old"); // did not trade on Friday
    s.snapshot.put("K2", "none");
    s.snapshot.put("K3", "bad");

    var outcome = job(s, 0.25, List.of()).execute(FRIDAY);

    assertThat(stored()).isEqualTo(1);
    assertThat(outcome.ok()).isEqualTo(1);
    assertThat(outcome.failed()).isEqualTo(3);
    assertThat(outcome.detail())
        .contains(
            "SHARE3 (validation)",
            "SHARE1 (missing last-session snapshot)",
            "SHARE2 (missing last-session snapshot)");
  }

  @Test
  void aCatchUpTakesEarlierDaysFromHistoryAndTheLastFromSnapshots() {
    LocalDate thursday = calendar.previousTradingDay(FRIDAY.to());
    var s = snapshots(FRIDAY.to());

    job(s, 0.9, List.of()).execute(new JobWindow(thursday, FRIDAY.to()));

    assertThat(corrected).isEmpty(); // history has just read Thursday

    assertThat(s.historyCalls)
        .hasSize(4)
        .allMatch(c -> c.endsWith(calendar.previousTradingDay(thursday) + ".." + thursday));
    assertThat(s.snapshotCalls)
        .hasSize(4); // a probe of the 4 shares, then the 4 shares (3 + 1 each)
    assertThat(stored()).isEqualTo(8);
  }

  @Test
  void tooFewSnapshotBarsFailTheRunAndNothingIsCorrected() {
    var s = snapshots(FRIDAY.to());
    s.snapshot.put("K1", "old");
    s.snapshot.put("K2", "old");

    assertThatThrownBy(() -> job(s, 0.9, List.of()).execute(FRIDAY))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("only 2 of 4");
    assertThat(corrected).isEmpty();
  }

  @Test
  void afterTheNextOpenTheRunFallsBackToHistory() {
    addNiftyIndex();
    var s = snapshots(FRIDAY.to());
    s.snapshot.put("KN", "next"); // the snapshot already holds Monday's unfinished session

    var outcome = job(s, 0.9, List.of("NIFTY")).execute(FRIDAY);

    assertThat(s.snapshotCalls).hasSize(1); // only the probe
    assertThat(s.historyCalls)
        .hasSize(5)
        .allMatch(c -> c.endsWith(calendar.previousTradingDay(FRIDAY.to()) + ".." + FRIDAY.to()));
    assertThat(stored()).isEqualTo(5);
    assertThat(outcome.detail()).doesNotContain("quotes");
    assertThat(corrected).isEmpty();
  }

  @Test
  void withoutBenchmarksAFewSharesDetectTheNextOpen() {
    var s = snapshots(FRIDAY.to());
    for (int n = 1; n <= 4; n++) {
      s.snapshot.put("K" + n, "next");
    }

    job(s, 0.9, List.of()).execute(FRIDAY);

    assertThat(s.snapshotCalls).hasSize(2); // only the probe, 4 shares in calls of 3 and 1
    assertThat(s.historyCalls).hasSize(4);
    assertThat(stored()).isEqualTo(4);
  }

  @Test
  void aBenchmarkMissingFromTheSnapshotFailsTheRun() {
    addNiftyIndex();
    var s = snapshots(FRIDAY.to());
    s.snapshot.put("KN", "none");

    assertThatThrownBy(() -> job(s, 0.5, List.of("NIFTY")).execute(FRIDAY))
        .hasMessageContaining("benchmark NIFTY has no candle for 2026-01-23");
    assertThat(stored()).isZero();
  }

  @Test
  void aHeldShareThatMovedToAnotherSeriesIsLoadedFromItsOwnLastCandle() {
    jdbc.sql("update instrument set series = 'BE' where trading_symbol in ('SHARE1', 'SHARE2')")
        .update();
    long held =
        jdbc.sql("select id from instrument where trading_symbol = 'SHARE1'")
            .query(Long.class)
            .single();
    BigDecimal p = new BigDecimal("100");
    LocalDate lastSeen = LocalDate.parse("2026-01-13");
    candles.upsert(
        held,
        Interval.DAY,
        "FAKE",
        List.of(Candle.daily(lastSeen, p, p, p, p, 10)),
        clock.instant());
    jdbc.sql(
            """
            with a as (
              insert into paper_account (name, screen, initial_capital, cash, max_positions,
                  risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                  slippage_bps, go_live_criteria, started_on, created_at)
              values ('held', '52w-high-breakout', 100000, 100000, 10, 0.01, 0.2, 3, 15, false, 5,
                  'test', '2026-01-05', now())
              returning id)
            insert into paper_position (account_id, instrument_id, symbol, quantity, entry_price,
                entry_date, entry_costs, stop_price, sessions_held)
            select id, :i, 'SHARE1', 1, 100, '2026-01-06', 1, 90, 2 from a
            """)
        .param("i", held)
        .update();
    var s = snapshots(FRIDAY.to());

    // the gap cannot be read: no bar for today either, or the gap would be forgotten
    s.history.script.put("K1", new ProviderException.BadResponse("FAKE", "boom"));
    assertThat(job(s, 0.9, List.of()).execute(FRIDAY).detail()).contains("SHARE1 (BadResponse)");
    assertThat(candles.newestDate(held, Interval.DAY, "FAKE")).contains(lastSeen);

    s.history.script.clear();
    s.historyCalls.clear();
    s.snapshotCalls.clear();
    var outcome = job(s, 0.9, List.of()).execute(FRIDAY);

    // SHARE2 is in BE too, but nobody holds or watches it
    assertThat(s.snapshotCalls.stream().flatMap(List::stream).toList())
        .contains("K1")
        .doesNotContain("K2");
    assertThat(s.historyCalls)
        .containsExactly("K1 " + lastSeen + ".." + calendar.previousTradingDay(FRIDAY.to()));
    assertThat(outcome.ok()).isEqualTo(3);
    assertThat(candles.newestDate(held, Interval.DAY, "FAKE")).contains(FRIDAY.to());
  }

  @BeforeEach
  void setUp() {
    jdbc.sql(
            "truncate paper_review, paper_equity, paper_signal_snapshot, paper_trade, paper_position, paper_order, paper_account_settings, paper_account_event, paper_account,"
                + " candle_quality, historical_identity_extraction, historical_identity_observation, nse_bhavcopy_absence, nse_bhavcopy_import_selection, nse_bhavcopy_archive, candle, backfill_item, backfill_request, autonomy_switch_event, paper_account_autonomy, watchlist_item, watchlist, instrument_alias,"
                + " instrument_provider_key, instrument"
                + " restart identity cascade")
        .update();
    for (int n = 1; n <= 4; n++) {
      long id =
          jdbc.sql(
                  """
                  insert into instrument (exchange, segment, trading_symbol, series,
                                          instrument_type, name, isin, tick_size, lot_size,
                                          first_seen_on, last_seen_on)
                  values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', :symbol, :isin, 0.05, 1,
                          '2026-01-23', '2026-01-23')
                  returning id
                  """)
              .param("symbol", "SHARE" + n)
              .param("isin", InstrumentLoaderIT.isin(n))
              .query(Long.class)
              .single();
      jdbc.sql(
              """
              insert into instrument_provider_key (provider, provider_key, instrument_id,
                                                   first_seen_on, last_seen_on)
              values ('FAKE', :key, :id, '2026-01-23', '2026-01-23')
              """)
          .param("key", "K" + n)
          .param("id", id)
          .update();
    }
  }

  private EodCandleJob job(double minCoverage) {
    return job(minCoverage, List.of());
  }

  private void addNiftyIndex() {
    long id =
        jdbc.sql(
                """
                insert into instrument (exchange, segment, trading_symbol, series,
                                        instrument_type, name, isin, tick_size, lot_size,
                                        first_seen_on, last_seen_on)
                values ('NSE', 'INDEX', 'NIFTY', 'INDEX', 'INDEX', 'Nifty 50', null, 0.05, 1,
                        '2026-01-23', '2026-01-23')
                returning id
                """)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into instrument_provider_key (provider, provider_key, instrument_id,
                                                 first_seen_on, last_seen_on)
            values ('FAKE', 'KN', :id, '2026-01-23', '2026-01-23')
            """)
        .param("id", id)
        .update();
  }

  @Test
  void theBenchmarkIsLoadedWithTheShares() {
    addNiftyIndex();

    job(0.5, List.of("NIFTY")).execute(FRIDAY);

    assertThat(stored()).isEqualTo(5);
  }

  @Test
  void aBenchmarkWithoutTheDayFailsTheRunBeforeAnyShareIsFetched() {
    addNiftyIndex();
    provider.script.put("KN", "none");

    assertThatThrownBy(() -> job(0.5, List.of("NIFTY")).execute(FRIDAY))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("benchmark NIFTY has no candle for 2026-01-23");
    assertThat(stored()).isZero();
  }

  private EodCandleJob job(double minCoverage, List<String> benchmarks) {
    return job(provider, minCoverage, benchmarks);
  }

  private final List<LocalDate> corrected = new java.util.ArrayList<>();

  private EodCandleJob job(MarketDataProvider active, double minCoverage, List<String> benchmarks) {
    var ingestion =
        new CandleIngestionService(
            active, candles, new CandleValidator(calendar, QualityRules.defaults()), clock);
    return new EodCandleJob(
        ingestion,
        calendar,
        clock,
        new EodCandleJob.Settings(
            LocalTime.of(19, 0), 30, List.of("EQ"), 0, minCoverage, benchmarks),
        session -> {
          corrected.add(session);
          return "correction for " + session;
        });
  }

  private long stored() {
    return jdbc.sql("select count(*) from candle where source = 'FAKE'").query(Long.class).single();
  }

  @Test
  void loadsEveryShareInTheUniverse() {
    var outcome = job(0.5).execute(FRIDAY);

    assertThat(outcome.ok()).isEqualTo(4);
    assertThat(outcome.failed()).isZero();
    assertThat(stored()).isEqualTo(4);
  }

  @Test
  void badSharesMakeThePartListAndTheRestIsStored() {
    provider.script.put("K2", "bad"); // fails validation
    provider.script.put("K3", new ProviderException.BadResponse("FAKE", "boom"));

    var outcome = job(0.5).execute(FRIDAY);

    assertThat(outcome.ok()).isEqualTo(2);
    assertThat(outcome.failed()).isEqualTo(2);
    assertThat(outcome.detail()).contains("SHARE2 (validation)", "SHARE3 (BadResponse)");
    assertThat(stored()).isEqualTo(2);
  }

  @Test
  void missingLastSessionHistoryIsPartialEvenAboveCoverageThreshold() {
    provider.script.put("K1", "none");
    var outcome = job(0.5).execute(FRIDAY);
    assertThat(outcome.ok()).isEqualTo(3);
    assertThat(outcome.failed()).isEqualTo(1);
    assertThat(outcome.detail()).contains("SHARE1 (missing last-session history)");
  }

  @Test
  void anAuthFailureFailsTheWholeRun() {
    provider.script.put("K1", new ProviderException.Auth("FAKE", "token expired"));

    assertThatThrownBy(() -> job(0.5).execute(FRIDAY)).isInstanceOf(ProviderException.Auth.class);
  }

  @Test
  void ifMostSharesHaveNoCandleYetTheRunFailsSoItIsRetried() {
    provider.script.put("K1", "none");
    provider.script.put("K2", "none");
    provider.script.put("K3", "none");

    assertThatThrownBy(() -> job(0.5).execute(FRIDAY))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("not published yet");
  }

  @Test
  void plansFromTheCalendarAndTheCutoff() {
    // 14:30 UTC is 20:00 IST on Friday 2026-01-23, after the cutoff.
    assertThat(job(0.5).plan(java.util.Optional.of(LocalDate.parse("2026-01-22"))))
        .contains(FRIDAY);
  }

  private void addIndex(String symbol, String key) {
    long id =
        jdbc.sql(
                """
                insert into instrument (exchange, segment, trading_symbol, series,
                                        instrument_type, name, isin, tick_size, lot_size,
                                        first_seen_on, last_seen_on)
                values ('NSE', 'INDEX', :symbol, 'INDEX', 'INDEX', :symbol, null, 0.05, 1,
                        '2026-01-23', '2026-01-23')
                returning id
                """)
            .param("symbol", symbol)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into instrument_provider_key (provider, provider_key, instrument_id,
                                                 first_seen_on, last_seen_on)
            values ('FAKE', :key, :id, '2026-01-23', '2026-01-23')
            """)
        .param("key", key)
        .param("id", id)
        .update();
  }

  private EodCandleJob jobWithContext(MarketDataProvider active, List<String> context) {
    var ingestion =
        new CandleIngestionService(
            active, candles, new CandleValidator(calendar, QualityRules.defaults()), clock);
    return new EodCandleJob(
        ingestion,
        calendar,
        clock,
        new EodCandleJob.Settings(
            LocalTime.of(19, 0),
            30,
            List.of("EQ"),
            0,
            0.5,
            List.of(),
            context,
            LocalDate.parse("2025-01-01")),
        session -> "correction for " + session);
  }

  @Test
  void aNewContextIndexGetsItsHistoryAndAMissingOneDoesNotFailTheRun() {
    addIndex("VOLX", "KV");
    var s = snapshots(FRIDAY.to());
    LocalDate thursday = calendar.previousTradingDay(FRIDAY.to());

    var outcome = jobWithContext(s, List.of("VOLX", "NOPE")).execute(FRIDAY);

    assertThat(s.historyCalls).contains("KV 2025-01-01.." + thursday);
    assertThat(outcome.ok()).isEqualTo(4);
    assertThat(outcome.detail())
        .contains("context indices 1 of 2 (NOPE (IllegalArgumentException))");
    assertThat(
            jdbc.sql(
                    "select count(*) from candle c join instrument i on i.id = c.instrument_id"
                        + " where i.trading_symbol = 'VOLX'")
                .query(Long.class)
                .single())
        .isEqualTo(2); // Thursday from history, Friday from the snapshot
  }

  @Test
  void aContextIndexWithHistoryReadsOnlyTheWindow() {
    addIndex("VOLX", "KV");
    var s = snapshots(FRIDAY.to());
    LocalDate thursday = calendar.previousTradingDay(FRIDAY.to());
    jobWithContext(s, List.of("VOLX")).execute(FRIDAY);
    s.historyCalls.clear();

    var outcome = jobWithContext(s, List.of("VOLX")).execute(FRIDAY);

    assertThat(s.historyCalls).contains("KV " + thursday + ".." + thursday);
    assertThat(outcome.detail()).contains("context indices 1 of 1");
  }

  @Test
  void aFailingContextIndexIsReportedNotFatal() {
    addIndex("VOLX", "KV");
    var s = snapshots(FRIDAY.to());
    s.history.script.put("KV", new ProviderException.BadResponse("FAKE", "boom"));

    var outcome = jobWithContext(s, List.of("VOLX")).execute(FRIDAY);

    assertThat(outcome.ok()).isEqualTo(4);
    assertThat(outcome.detail()).contains("context indices 0 of 1 (VOLX (BadResponse))");
  }
}
