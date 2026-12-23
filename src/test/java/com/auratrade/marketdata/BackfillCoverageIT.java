package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.BackfillCoverage.Scope;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.externalfetch.ExternalFetchGate;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;

/** ADR 0090: only missing candles are added, and a gap the provider cannot fill is reported. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class BackfillCoverageIT extends PostgresIntegrationTest {

  private static final LocalDate FROM = LocalDate.parse("2026-01-12");
  private static final LocalDate TO = LocalDate.parse("2026-01-23");
  private static final LocalDate GAP = LocalDate.parse("2026-01-20");

  @Autowired CandleRepository candles;
  @Autowired JdbcClient jdbc;
  @Autowired NamedParameterJdbcTemplate batch;

  private final TradingCalendar calendar = TestCalendars.fixture();
  private final Clock clock = Clock.fixed(Instant.parse("2026-02-02T00:00:00Z"), ZoneOffset.UTC);
  private final Set<LocalDate> absent = new HashSet<>();
  private BigDecimal price = new BigDecimal("100");
  private RuntimeException failure;
  private boolean configured = true;
  private int calls;

  private final MarketDataProvider provider =
      new MarketDataProvider() {
        @Override
        public String name() {
          return "FAKE";
        }

        @Override
        public boolean configured() {
          return configured;
        }

        @Override
        public Set<Interval> supportedIntervals() {
          return EnumSet.of(Interval.DAY, Interval.MINUTE_1);
        }

        @Override
        public List<Candle> bulkCandles(String k, Interval i, LocalDate from, LocalDate to) {
          return candles(k, i, from, to);
        }

        @Override
        public List<Candle> candles(String key, Interval i, LocalDate from, LocalDate to) {
          calls++;
          if (failure != null) {
            throw failure;
          }
          List<Candle> out = new ArrayList<>();
          for (LocalDate d : calendar.tradingDaysBetween(from, to)) {
            if (!absent.contains(d)) {
              out.add(
                  i == Interval.DAY
                      ? bar(d, price)
                      : new Candle(
                          d.atTime(9, 15).atZone(java.time.ZoneId.of("Asia/Kolkata")).toInstant(),
                          price,
                          price,
                          price,
                          price,
                          10));
            }
          }
          return out;
        }
      };

  private static boolean cleared;
  private long share;

  private static Candle bar(LocalDate d, BigDecimal p) {
    return Candle.daily(d, p, p.add(BigDecimal.ONE), p.subtract(BigDecimal.ONE), p, 10);
  }

  @BeforeEach
  void setUp() {
    if (!cleared) {
      // Slow: the cascade reaches every monthly candle partition. Later tests delete their few
      // rows.
      jdbc.sql(
              "truncate candle, backfill_item, backfill_request, paper_account, instrument_alias,"
                  + " instrument_provider_key, instrument restart identity cascade")
          .update();
      cleared = true;
    }
    for (String table :
        List.of(
            "candle",
            "backfill_item",
            "backfill_request",
            "instrument_provider_key",
            "instrument")) {
      jdbc.sql("delete from " + table).update();
    }
    share =
        jdbc.sql(
                """
                insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
                values ('NSE', 'EQ', 'ACME', 'EQ', 'EQ', 'ACME', 'INE000A01004', 0.05, 1,
                    '2026-02-01', '2026-02-01') returning id
                """)
            .query(Long.class)
            .single();
    jdbc.sql(
            "insert into instrument_provider_key (provider, provider_key, instrument_id,"
                + " first_seen_on, last_seen_on) values ('FAKE', 'K', :id, '2026-02-01', '2026-02-01')")
        .param("id", share)
        .update();
  }

  private void store(LocalDate from, LocalDate to, LocalDate... except) {
    List<Candle> bars =
        calendar.tradingDaysBetween(from, to).stream()
            .filter(d -> !List.of(except).contains(d))
            .map(d -> bar(d, new BigDecimal("100")))
            .toList();
    candles.upsert(share, Interval.DAY, "FAKE", bars, clock.instant(), true);
  }

  private BackfillService service() {
    return new BackfillService(
        new BackfillRepository(jdbc, batch), ingestion(), calendar, clock, 2);
  }

  private CandleIngestionService ingestion() {
    return new CandleIngestionService(
        provider, candles, new CandleValidator(calendar, QualityRules.defaults()), clock);
  }

  private BackfillCoverage coverage(boolean fetch, boolean jobs) {
    return new BackfillCoverage(
        jdbc,
        new BackfillRepository(jdbc, batch),
        service(),
        ingestion(),
        calendar,
        new ExternalFetchGate(fetch),
        new AuditLog(jdbc, clock),
        clock,
        jobs,
        50,
        100);
  }

  private BackfillCoverage coverage() {
    return coverage(true, true);
  }

  private static Scope days() {
    return new Scope(Interval.DAY, FROM, TO, null, null, false, false, false);
  }

  private BackfillService.Status fill(Scope scope) {
    var plan = coverage().plan(scope);
    var started = coverage().start(scope, plan.digest(), "owner").getFirst();
    service().runBatch(10);
    return service().status(started.id()).orElseThrow();
  }

  @Test
  void findsTheGapAndLeavesHolidaysOut() {
    store(FROM, TO, GAP);
    var c = coverage().coverage(days());
    assertThat(c.totals().sessions()).isEqualTo(calendar.tradingDaysBetween(FROM, TO).size());
    assertThat(c.totals().missing()).isEqualTo(1);
    assertThat(c.shares().getFirst().missingRanges())
        .containsExactly(new BackfillCoverage.Range(GAP, GAP, 1));
    assertThat(c.days()).allSatisfy(d -> assertThat(calendar.isTradingDay(d.date())).isTrue());
    assertThat(calls).isZero();
  }

  @Test
  void addsOnlyTheMissingBarAndKeepsStoredOnes() {
    store(FROM, TO, GAP);
    price = new BigDecimal("101"); // within 2%: another reading of the same scale
    var done = fill(days());
    assertThat(done.status()).isEqualTo("DONE");
    assertThat(done.candlesStored()).isEqualTo(1);
    var stored = candles.find(share, Interval.DAY, "FAKE", FROM, TO);
    assertThat(stored)
        .allSatisfy(b ->
            assertThat(b.close())
                .isEqualByComparingTo(b.tradingDate().equals(GAP) ? "101" : "100"));
    var r = coverage().reconcile(done.id());
    assertThat(List.of(r.wanted(), r.nowStored(), r.unrecovered(), r.outstanding()))
        .containsExactly(1L, 1L, 0L, 0L);
    assertThat(coverage().plan(days()).blockers()).contains("Nothing is missing in this scope.");
  }

  @Test
  void aSplitSinceTheStoredBarsRefusesTheFill() {
    store(FROM, TO, GAP);
    price = new BigDecimal("50");
    var done = fill(days());
    assertThat(done.status()).isEqualTo("DONE_WITH_FAILURES");
    assertThat(done.firstFailures().getFirst()).contains("SCALE_MISMATCH");
    assertThat(candles.find(share, Interval.DAY, "FAKE", GAP, GAP)).isEmpty();
  }

  @Test
  void aBarTheProviderDoesNotHaveIsReportedAndNotAskedForAgain() {
    store(FROM, TO, GAP);
    absent.add(GAP);
    var done = fill(days());
    assertThat(done.status()).isEqualTo("DONE_WITH_FAILURES");
    assertThat(candles.find(share, Interval.DAY, "FAKE", GAP, GAP)).isEmpty();
    var after = coverage().plan(days());
    assertThat(after.coverage().totals().unrecovered()).isEqualTo(1);
    assertThat(after.coverage().totals().missing()).isZero();
    assertThat(after.providerCalls()).isZero();
    assertThat(coverage().reconcile(done.id()).unrecovered()).isEqualTo(1);
    var again = new Scope(Interval.DAY, FROM, TO, null, null, false, true, false);
    assertThat(coverage().plan(again).providerCalls()).isEqualTo(1);
  }

  @Test
  void sessionsBeforeTheFirstBarAreCountedApart() {
    store(GAP, TO);
    var c = coverage().coverage(days());
    assertThat(c.totals().missing()).isZero();
    assertThat(c.totals().leading()).isPositive();
    assertThat(coverage().plan(days()).blockers())
        .anySatisfy(b -> assertThat(b).contains("earlier days have none"));
    var with = new Scope(Interval.DAY, FROM, TO, null, null, true, false, false);
    assertThat(coverage().plan(with).requests().getFirst().from()).isEqualTo(FROM);
  }

  @Test
  void aStalePlanIsRefused() {
    store(FROM, TO, GAP);
    String digest = coverage().plan(days()).digest();
    store(GAP, GAP);
    assertThatThrownBy(() -> coverage().start(days(), digest, "owner"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("changed after this preview");
  }

  @Test
  void refusedWithoutTokenFetchingOrJobs() {
    store(FROM, TO, GAP);
    configured = false;
    var plan = coverage(false, false).plan(days());
    assertThat(plan.blockers()).hasSize(3);
    assertThatThrownBy(() -> coverage(false, false).start(days(), plan.digest(), "owner"))
        .isInstanceOf(IllegalStateException.class);
    assertThat(jdbc.sql("select count(*) from backfill_request").query(Long.class).single())
        .isZero();
  }

  @Test
  void aRateLimitLeavesTheItemPendingWithoutAnAttempt() {
    store(FROM, TO, GAP);
    var plan = coverage().plan(days());
    long id = coverage().start(days(), plan.digest(), "owner").getFirst().id();
    failure = new ProviderException.RateLimited("FAKE", "slow down");
    assertThatThrownBy(() -> service().runBatch(10))
        .isInstanceOf(ProviderException.RateLimited.class);
    assertThat(service().status(id).orElseThrow().pending()).isEqualTo(1);
    failure = null;
    service().runBatch(10);
    assertThat(service().status(id).orElseThrow().status()).isEqualTo("DONE");
  }

  @Test
  void cancelledWorkCanBeRetriedAndTwoOpenRequestsCannotExist() {
    store(FROM, TO, GAP);
    var plan = coverage().plan(days());
    long id = coverage().start(days(), plan.digest(), "owner").getFirst().id();
    assertThat(coverage().plan(days()).blockers()).anyMatch(b -> b.contains("still open"));
    coverage().cancel(id, "owner");
    assertThat(coverage().retry(id, "owner").status()).isEqualTo("PENDING");
    service().runBatch(10);
    assertThat(service().status(id).orElseThrow().status()).isEqualTo("DONE");
    assertThatThrownBy(() -> coverage().retry(id, "owner"))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void minutesArePlannedPerCalendarMonth() {
    var scope =
        new Scope(
            Interval.MINUTE_1,
            LocalDate.parse("2026-01-05"),
            LocalDate.parse("2026-02-01"),
            null,
            List.of("acme"),
            true,
            false,
            false);
    var done = fill(scope);
    assertThat(done.status()).isEqualTo("DONE");
    var c = coverage().coverage(scope);
    assertThat(c.totals().stored()).isEqualTo(c.totals().sessions());
    assertThat(c.totals().partial()).isPositive(); // one bar is not a full session
    assertThat(c.barsPerSession()).isEqualTo(375);
  }

  @Test
  void rangesThatCannotBeCheckedAreRefused() {
    var today = LocalDate.parse("2026-02-02");
    assertThatThrownBy(() ->
            coverage()
                .coverage(new Scope(Interval.DAY, FROM, today, null, null, false, false, false)))
        .hasMessageContaining("before today");
    assertThatThrownBy(() ->
            coverage()
                .coverage(
                    new Scope(
                        Interval.DAY,
                        LocalDate.parse("2016-01-01"),
                        LocalDate.parse("2016-02-01"),
                        null,
                        null,
                        false,
                        false,
                        false)))
        .isInstanceOf(CalendarNotCoveredException.class);
    assertThatThrownBy(() ->
            coverage()
                .coverage(
                    new Scope(Interval.DAY, FROM, TO, null, List.of("NOPE"), false, false, false)))
        .hasMessageContaining("NOPE");
  }
}
