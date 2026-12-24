package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Backfill against a real Postgres, made-up shares and a scripted provider over the fixture
 * calendar.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class BackfillServiceIT extends PostgresIntegrationTest {

  @Autowired CandleRepository candles;
  @Autowired JdbcClient jdbc;
  @Autowired NamedParameterJdbcTemplate batch;

  private final TradingCalendar calendar = TestCalendars.fixture();
  private final Clock clock = Clock.fixed(Instant.parse("2026-02-02T00:00:00Z"), ZoneOffset.UTC);
  private static final LocalDate FROM = LocalDate.parse("2026-01-19");
  private static final LocalDate TO = LocalDate.parse("2026-01-23");

  /** Valid daily candles for every trading day asked for, unless scripted otherwise per key. */
  final class ScriptedProvider implements MarketDataProvider {
    final Map<String, RuntimeException> fail = new HashMap<>();
    final Set<String> bad = new java.util.HashSet<>();
    final Set<String> missing = new java.util.HashSet<>();
    final Map<String, LocalDate> omittedDate = new HashMap<>();
    final Set<String> outsideRange = new java.util.HashSet<>();
    final Set<String> duplicated = new java.util.HashSet<>();
    final Set<String> conflicted = new java.util.HashSet<>();
    int calls;

    @Override
    public String name() {
      return "FAKE";
    }

    @Override
    public Set<Interval> supportedIntervals() {
      return EnumSet.of(Interval.DAY, Interval.MINUTE_1);
    }

    boolean deferBulk;

    @Override
    public List<Candle> bulkCandles(String key, Interval interval, LocalDate from, LocalDate to) {
      if (deferBulk) throw new ProviderException.CapacityDeferred(name());
      return candles(key, interval, from, to);
    }

    @Override
    public List<Candle> candles(String key, Interval interval, LocalDate from, LocalDate to) {
      calls++;
      if (fail.containsKey(key)) {
        throw fail.get(key);
      }
      if (missing.contains(key)) return List.of();
      BigDecimal p = new BigDecimal("100");
      BigDecimal high = bad.contains(key) ? new BigDecimal("90") : new BigDecimal("101");
      if (interval == Interval.MINUTE_1) {
        return calendar.tradingDaysBetween(from, to).stream()
            .map(d ->
                new Candle(
                    d.atTime(9, 15).atZone(java.time.ZoneId.of("Asia/Kolkata")).toInstant(),
                    p,
                    high,
                    new BigDecimal("99"),
                    p,
                    10))
            .toList();
      }
      LocalDate start = outsideRange.contains(key) ? calendar.previousTradingDay(from) : from;
      List<Candle> out = new java.util.ArrayList<>();
      for (LocalDate d : calendar.tradingDaysBetween(start, to)) {
        if (d.equals(omittedDate.get(key))) {
          continue;
        }
        Candle c = Candle.daily(d, p, high, new BigDecimal("99"), p, 10);
        out.add(c);
        if (out.size() == 1 && duplicated.contains(key)) {
          out.add(c); // an exact copy, adjacent
        }
        if (out.size() == 1 && conflicted.contains(key)) {
          out.add(
              Candle.daily(d, p, high, new BigDecimal("99"), p, 11)); // same stamp, other volume
        }
      }
      return out;
    }
  }

  private final ScriptedProvider provider = new ScriptedProvider();
  private BackfillService service;

  @BeforeEach
  void setUp() {
    jdbc.sql(
            "truncate paper_review, paper_equity, paper_signal_snapshot, paper_trade, paper_position, paper_order, paper_account_settings, paper_account_event, paper_account,"
                + " candle_quality, historical_identity_extraction, historical_identity_observation, nse_bhavcopy_absence, nse_bhavcopy_import_selection, nse_bhavcopy_archive, candle, backfill_item, backfill_request, autonomy_switch_event, paper_account_autonomy, watchlist_item, watchlist, instrument_alias,"
                + " instrument_provider_key, instrument restart identity cascade")
        .update();
    for (int n = 1; n <= 3; n++) {
      long id =
          jdbc.sql(
                  """
                  insert into instrument (exchange, segment, trading_symbol, series,
                                          instrument_type, name, isin, tick_size, lot_size,
                                          first_seen_on, last_seen_on)
                  values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', :symbol, :isin, 0.05, 1,
                          '2026-02-01', '2026-02-01')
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
              values ('FAKE', :key, :id, '2026-02-01', '2026-02-01')
              """)
          .param("key", "K" + n)
          .param("id", id)
          .update();
    }
    var ingestion =
        new CandleIngestionService(
            provider, candles, new CandleValidator(calendar, QualityRules.defaults()), clock);
    service =
        new BackfillService(new BackfillRepository(jdbc, batch), ingestion, calendar, clock, 2);
  }

  private long storedCandles() {
    return jdbc.sql("select count(*) from candle").query(Long.class).single();
  }

  private BackfillService serviceAt(Instant instant) {
    Clock fixed = Clock.fixed(instant, ZoneOffset.UTC);
    var ingestion =
        new CandleIngestionService(
            provider, candles, new CandleValidator(calendar, QualityRules.defaults()), fixed);
    return new BackfillService(new BackfillRepository(jdbc, batch), ingestion, calendar, fixed, 2);
  }

  @Test
  void bulkPausesAtSixIstAndResumesAtMidnightWithoutConsumingAttempts() {
    var request = service.create(FROM, TO, List.of("EQ"));
    var daytime = serviceAt(Instant.parse("2026-02-02T00:30:00Z"));
    assertThat(daytime.runBatch(10).orElseThrow().pending()).isEqualTo(3);
    assertThat(provider.calls).isZero();
    assertThat(jdbc.sql("select sum(attempts) from backfill_item").query(Long.class).single())
        .isZero();
    var midnight = serviceAt(Instant.parse("2026-02-02T18:30:00Z"));
    assertThat(midnight.runBatch(10).orElseThrow().done()).isEqualTo(3);
    assertThat(midnight.status(request.id()).orElseThrow().status()).isEqualTo("DONE");
  }

  @Test
  void onlyMostRecentSessionCanRunOutsideBulkWindow() {
    var daytime = serviceAt(Instant.parse("2026-02-02T06:00:00Z"));
    var old = daytime.create(FROM, FROM, List.of("EQ"));
    assertThat(daytime.runBatch(10).orElseThrow().pending()).isEqualTo(3);
    assertThat(provider.calls).isZero();
    var recent = daytime.createCorrection(LocalDate.parse("2026-01-30"), List.of("EQ"));
    assertThat(daytime.runBatch(10).orElseThrow().pending()).isEqualTo(3);
    assertThat(provider.calls).isZero();
    var evening = serviceAt(Instant.parse("2026-02-02T12:00:00Z"));
    assertThat(evening.runBatch(10).orElseThrow().requestId()).isEqualTo(recent.id());
    assertThat(provider.calls).isEqualTo(3);
    assertThat(daytime.status(old.id()).orElseThrow().pending()).isEqualTo(3);
  }

  @Test
  void deadlineStopsBeforeSecondIngestionAndDoesNotConsumeRetries() {
    var request = service.create(FROM, TO, List.of("EQ"));
    var ingestion =
        new CandleIngestionService(
            provider, candles, new CandleValidator(calendar, QualityRules.defaults()), clock);
    var ticks = new java.util.concurrent.atomic.AtomicInteger();
    var guarded =
        new BackfillService(
            new BackfillRepository(jdbc, batch),
            ingestion,
            calendar,
            clock,
            2,
            java.time.Duration.ofMinutes(5),
            100,
            () -> ticks.getAndIncrement() < 3 ? 0L : java.time.Duration.ofMinutes(5).toNanos());
    var result = guarded.runBatch(10).orElseThrow();
    assertThat(result.done()).isEqualTo(1);
    assertThat(result.pending()).isEqualTo(2);
    assertThat(provider.calls).isEqualTo(1);
    assertThat(service.runBatch(10).orElseThrow().done()).isEqualTo(2);
    assertThat(service.status(request.id()).orElseThrow().status()).isEqualTo("DONE");
  }

  @Test
  void bulkItemCapAppliesEvenWithLargerRequestedBatch() {
    var ingestion =
        new CandleIngestionService(
            provider, candles, new CandleValidator(calendar, QualityRules.defaults()), clock);
    var guarded =
        new BackfillService(
            new BackfillRepository(jdbc, batch),
            ingestion,
            calendar,
            clock,
            2,
            java.time.Duration.ofMinutes(5),
            1,
            () -> 0L);
    var request = guarded.create(FROM, TO, List.of("EQ"));
    assertThat(guarded.runBatch(800).orElseThrow().done()).isEqualTo(1);
    assertThat(guarded.status(request.id()).orElseThrow().pending()).isEqualTo(2);
    assertThat(provider.calls).isEqualTo(1);
  }

  @Test
  void discoveryFindsEmptyAndInteriorGapsWithoutCallingProvider() {
    provider.omittedDate.put("K1", FROM.plusDays(2));
    provider.missing.add("K2");
    service.create(FROM, TO, List.of("EQ"));
    service.runBatch(10);
    int calls = provider.calls;
    long stored = storedCandles();
    int requests = service.recent(100).size();

    var coverage = service.discoverDailyGaps(FROM, TO, List.of("EQ"), 3);

    assertThat(coverage.expectedExchangeSessions()).isEqualTo(5);
    assertThat(coverage.universeBasis()).contains("HISTORICAL_ELIGIBILITY_UNVERIFIED");
    assertThat(coverage.instruments()).hasSize(3);
    assertThat(coverage.instruments().get(0).gaps())
        .containsExactly(new BackfillService.Gap(FROM.plusDays(2), FROM.plusDays(2), 1));
    assertThat(coverage.instruments().get(1).gaps())
        .containsExactly(new BackfillService.Gap(FROM, TO, 5));
    assertThat(coverage.instruments().get(2).gaps()).isEmpty();
    assertThat(provider.calls).isEqualTo(calls);
    assertThat(storedCandles()).isEqualTo(stored);
    assertThat(service.recent(100)).hasSize(requests);
  }

  @Test
  void discoveryRejectsInvalidLimitsAndReturnsBoundedUniverse() {
    assertThatThrownBy(() -> service.discoverDailyGaps(FROM, TO, List.of("EQ"), 501))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(service.discoverDailyGaps(FROM, TO, List.of("EQ"), 2).instruments()).hasSize(2);
    assertThat(provider.calls).isZero();
  }

  @Test
  void gapQueueAdvancesBeyondFirstPageAndDoesNotRepeatFailedRanges() {
    provider.missing.add("K1");
    var first = service.enqueueNextDailyGap(FROM, TO, List.of("EQ"), 1).orElseThrow();
    assertThat(first.pending()).isEqualTo(1);
    assertThat(provider.calls).isZero();
    assertThatThrownBy(() -> service.enqueueNextDailyGap(FROM, TO, List.of("EQ"), 1))
        .hasMessageContaining("still running");
    service.runBatch(10);
    assertThat(service.status(first.id()).orElseThrow().failed()).isEqualTo(1);

    var second = service.enqueueNextDailyGap(FROM, TO, List.of("EQ"), 1).orElseThrow();
    service.runBatch(10);
    assertThat(service.status(second.id()).orElseThrow().done()).isEqualTo(1);
    var third = service.enqueueNextDailyGap(FROM, TO, List.of("EQ"), 1).orElseThrow();
    service.runBatch(10);
    assertThat(service.status(third.id()).orElseThrow().done()).isEqualTo(1);

    assertThat(service.enqueueNextDailyGap(FROM, TO, List.of("EQ"), 1)).isEmpty();
    assertThat(provider.calls).isEqualTo(3);
    assertThat(storedCandles()).isEqualTo(10);
  }

  @Test
  void historicalGapJobIsOptInAndOnlyQueuesWithoutProviderCalls() {
    var disabled = new HistoricalGapJob(service, clock, FROM, TO, List.of("EQ"), 1, false);
    assertThat(disabled.plan(java.util.Optional.empty())).isEmpty();
    var enabled = new HistoricalGapJob(service, clock, FROM, TO, List.of("EQ"), 1, true);
    var window = enabled.plan(java.util.Optional.empty()).orElseThrow();
    enabled.execute(window);
    assertThat(service.hasOpenRequest()).isTrue();
    assertThat(enabled.plan(java.util.Optional.empty())).isEmpty();
    assertThat(provider.calls).isZero();
  }

  @Test
  void identicalGapsAreGroupedAcrossPagesWithinTheItemCap() {
    var first = service.enqueueNextDailyGap(FROM, TO, List.of("EQ"), 1, 2).orElseThrow();
    assertThat(first.pending()).isEqualTo(2);
    assertThat(provider.calls).isZero();
    service.runBatch(10);
    var second = service.enqueueNextDailyGap(FROM, TO, List.of("EQ"), 1, 2).orElseThrow();
    assertThat(second.pending()).isEqualTo(1);
    service.runBatch(10);
    assertThat(service.enqueueNextDailyGap(FROM, TO, List.of("EQ"), 1, 2)).isEmpty();
    assertThat(provider.calls).isEqualTo(3);
  }

  @Test
  void correctionCanQueueAheadOfBulkHistory() {
    var bulk = service.create(FROM, TO, List.of("EQ"));
    var correction = service.createCorrection(TO, List.of("EQ"));
    assertThatThrownBy(() -> service.createCorrection(TO, List.of("EQ")))
        .hasMessageContaining("still running");
    assertThat(service.runBatch(10).orElseThrow().requestId()).isEqualTo(correction.id());
    assertThat(service.status(bulk.id()).orElseThrow().pending()).isEqualTo(3);
    assertThat(service.runBatch(10).orElseThrow().requestId()).isEqualTo(bulk.id());
    assertThat(storedCandles()).isEqualTo(15);
  }

  @Test
  void requestAndItemsRollBackTogetherOnInvalidInstrument() {
    var repository = new BackfillRepository(jdbc, batch);
    assertThatThrownBy(() ->
            repository.createRequest(
                "FAKE",
                Interval.DAY,
                FROM,
                TO,
                "EQ",
                List.of(new CandleRepository.Target(-1, "INVALID", "BAD")),
                clock.instant()))
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    assertThat(service.recent(100)).isEmpty();
  }

  @Test
  void aRequestIsWorkedThroughInBatchesAndFinishes() {
    var created = service.create(FROM, TO, List.of("EQ"));
    assertThat(created.pending()).isEqualTo(3);

    var first = service.runBatch(2).orElseThrow();
    assertThat(first.done()).isEqualTo(2);
    assertThat(first.pending()).isEqualTo(1);

    var second = service.runBatch(2).orElseThrow();
    assertThat(second.pending()).isZero();
    assertThat(service.status(created.id()).orElseThrow().status()).isEqualTo("DONE");
    // 2026-01-19..23: Mon-Fri, all trading days in the fixture.
    assertThat(storedCandles()).isEqualTo(3 * 5);
    assertThat(service.runBatch(2)).isEmpty();
  }

  @Test
  void transientErrorsAreRetriedThenFailedAndValidationFailuresAreNotRetried() {
    provider.fail.put("K1", new ProviderException.BadResponse("FAKE", "timeout"));
    provider.bad.add("K2");
    var created = service.create(FROM, TO, List.of("EQ"));

    service.runBatch(10); // K1 attempt 1 (retrying), K2 failed (validation), K3 done
    service.runBatch(10); // K1 attempt 2 -> failed (max 2)

    var status = service.status(created.id()).orElseThrow();
    assertThat(status.status()).isEqualTo("DONE_WITH_FAILURES");
    assertThat(status.done()).isEqualTo(1);
    assertThat(status.failed()).isEqualTo(2);
    assertThat(status.firstFailures())
        .anyMatch(s -> s.startsWith("SHARE2: validation: OHLC_INCONSISTENT"))
        .anyMatch(s -> s.startsWith("SHARE1:"));
  }

  @Test
  void singleSessionCorrectionRetriesEmptyHistoryAndNeverClaimsFalseSuccess() {
    provider.missing.add("K1");
    var created = service.create(TO, TO, List.of("EQ"));
    var first = service.runBatch(10).orElseThrow();
    assertThat(first.done()).isEqualTo(2);
    assertThat(first.retrying()).isEqualTo(1);
    assertThat(first.pending()).isEqualTo(1);
    var second = service.runBatch(10).orElseThrow();
    assertThat(second.failed()).isEqualTo(1);
    var finished = service.status(created.id()).orElseThrow();
    assertThat(finished.status()).isEqualTo("DONE_WITH_FAILURES");
    assertThat(finished.firstFailures())
        .anyMatch(f -> f.startsWith("SHARE1: missing requested daily history | instrument=SHARE1"));
    assertThat(storedCandles()).isEqualTo(2);
    provider.missing.clear();
    var repair = service.create(TO, TO, List.of("EQ"));
    service.runBatch(10);
    assertThat(service.status(repair.id()).orElseThrow().status()).isEqualTo("DONE");
    assertThat(storedCandles()).isEqualTo(3);
  }

  @Test
  void incompleteMultiSessionHistoryIsNotReportedAsDone() {
    provider.omittedDate.put("K1", FROM.plusDays(2));
    provider.missing.add("K2");
    var created = service.create(FROM, TO, List.of("EQ"));

    var batchResult = service.runBatch(10).orElseThrow();
    assertThat(batchResult.done()).isEqualTo(1);
    assertThat(batchResult.failed()).isEqualTo(2);
    assertThat(batchResult.pending()).isZero();
    var finished = service.status(created.id()).orElseThrow();
    assertThat(finished.status()).isEqualTo("DONE_WITH_FAILURES");
    assertThat(finished.firstFailures())
        .anyMatch(s -> s.contains("SHARE1: daily coverage unverified: 4 of 5"))
        .anyMatch(s -> s.contains("SHARE2: daily coverage unverified: 0 of 5"));
    assertThat(storedCandles()).isEqualTo(9);
  }

  @Test
  void leadingAndTrailingGapsAreAlsoDetected() {
    provider.omittedDate.put("K1", FROM);
    provider.omittedDate.put("K2", TO);
    var created = service.create(FROM, TO, List.of("EQ"));

    service.runBatch(10);
    var finished = service.status(created.id()).orElseThrow();
    assertThat(finished.status()).isEqualTo("DONE_WITH_FAILURES");
    assertThat(finished.failed()).isEqualTo(2);
    assertThat(finished.firstFailures()).allMatch(s -> s.contains("4 of 5"));
  }

  @Test
  void responseOutsideRequestedRangeIsRejectedBeforeStorage() {
    provider.outsideRange.add("K1");
    var created = service.create(FROM, TO, List.of("EQ"));

    service.runBatch(10);
    var finished = service.status(created.id()).orElseThrow();
    assertThat(finished.done()).isEqualTo(2);
    assertThat(finished.failed()).isEqualTo(1);
    assertThat(finished.firstFailures())
        .anyMatch(
            f -> f.startsWith("SHARE1: validation: OUTSIDE_REQUEST_RANGE | instrument=SHARE1"));
    assertThat(storedCandles()).isEqualTo(10);
  }

  @Test
  void anAuthFailureStopsTheBatchAndLeavesItemsPendingForLater() {
    provider.fail.put("K1", new ProviderException.Auth("FAKE", "token expired"));
    var created = service.create(FROM, TO, List.of("EQ"));

    assertThatThrownBy(() -> service.runBatch(10)).isInstanceOf(ProviderException.Auth.class);
    assertThat(service.status(created.id()).orElseThrow().pending()).isEqualTo(3);

    provider.fail.clear(); // token renewed
    service.runBatch(10);
    assertThat(service.status(created.id()).orElseThrow().status()).isEqualTo("DONE");
  }

  @Test
  void refusesUncoveredYearsOpenDuplicatesAndRangesReachingToday() {
    assertThatThrownBy(() -> service.create(LocalDate.parse("2025-12-01"), TO, List.of("EQ")))
        .isInstanceOf(CalendarNotCoveredException.class);
    assertThatThrownBy(() -> service.create(FROM, LocalDate.parse("2026-02-02"), List.of("EQ")))
        .hasMessageContaining("before today");

    service.create(FROM, TO, List.of("EQ"));
    assertThatThrownBy(() -> service.create(FROM, TO, List.of("EQ")))
        .hasMessageContaining("still running");
  }

  @Test
  void aCancelledRequestIsNotWorkedOn() {
    var created = service.create(FROM, TO, List.of("EQ"));

    service.cancel(created.id());

    assertThat(service.runBatch(10)).isEmpty();
    assertThat(provider.calls).isZero();
  }

  @Test
  void anIntradayBackfillIsOneRequestPerMonthNewestFirstAndStoresMinuteBars() {
    var created =
        service.createIntraday(
            Interval.MINUTE_1,
            LocalDate.parse("2026-01-20"),
            LocalDate.parse("2026-02-01"),
            List.of("EQ"));

    assertThat(created)
        .extracting(BackfillService.Status::from, BackfillService.Status::to)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(
                LocalDate.parse("2026-02-01"), LocalDate.parse("2026-02-01")),
            org.assertj.core.groups.Tuple.tuple(
                LocalDate.parse("2026-01-20"), LocalDate.parse("2026-01-31")));
    assertThat(created).allMatch(s -> s.interval() == Interval.MINUTE_1 && s.pending() == 3);

    while (service.runBatch(10).isPresent()) {}

    // 2026-01-20..30: eight trading days (26th is a holiday), one bar each; Feb 1 is a Sunday.
    assertThat(
            jdbc.sql("select count(*) from candle where bar_interval = 'MINUTE_1'")
                .query(Long.class)
                .single())
        .isEqualTo(3 * 8);
    assertThatThrownBy(() ->
            service.createIntraday(Interval.DAY, LocalDate.parse("2026-01-20"), TO, List.of("EQ")))
        .hasMessageContaining("DAY");
    assertThatThrownBy(() ->
            service.createIntraday(
                Interval.MINUTE_5, LocalDate.parse("2026-01-20"), TO, List.of("EQ")))
        .hasMessageContaining("does not provide");
  }

  @Test
  void newMinuteSessionsAreQueuedOnceAfterTheEarlierRequestAndOnlyOvernight() {
    var night = serviceAt(Instant.parse("2026-02-01T20:00:00Z")); // Monday 2 February, 01:30 IST
    assertThat(night.queueNewMinuteSessions(List.of("EQ"))).isEmpty(); // nobody asked for minutes

    service.createIntraday(Interval.MINUTE_1, FROM, LocalDate.parse("2026-01-28"), List.of("EQ"));
    assertThat(night.queueNewMinuteSessions(List.of("EQ"))).isEmpty(); // still open
    while (service.runBatch(10).isPresent()) {}

    var evening = serviceAt(Instant.parse("2026-02-01T14:00:00Z"));
    assertThat(evening.queueNewMinuteSessions(List.of("EQ"))).isEmpty();
    assertThat(night.queueNewMinuteSessions(List.of("EQ")))
        .singleElement()
        .satisfies(s -> {
          assertThat(s.from()).isEqualTo(LocalDate.parse("2026-01-29"));
          assertThat(s.to()).isEqualTo(LocalDate.parse("2026-01-30"));
          assertThat(s.pending()).isEqualTo(3);
        });
    while (night.runBatch(10).isPresent()) {}
    assertThat(night.queueNewMinuteSessions(List.of("EQ"))).isEmpty(); // up to date
  }

  @Test
  void capacityDeferralPreservesPendingItemsAndAttempts() {
    var request = service.create(FROM, TO, List.of("EQ"));
    provider.deferBulk = true;
    var paused = service.runBatch(10).orElseThrow();
    assertThat(paused.pending()).isEqualTo(3);
    assertThat(paused.failed()).isZero();
    assertThat(paused.retrying()).isZero();
    assertThat(provider.calls).isZero();
    assertThat(jdbc.sql("select sum(attempts) from backfill_item").query(Long.class).single())
        .isZero();
    provider.deferBulk = false;
    assertThat(service.runBatch(10).orElseThrow().done()).isEqualTo(3);
    assertThat(service.status(request.id()).orElseThrow().status()).isEqualTo("DONE");
  }

  @Test
  void aDayRequestRunsBeforeOpenIntradayRequests() {
    service.createIntraday(Interval.MINUTE_1, FROM, TO, List.of("EQ"));
    var day = service.create(FROM, TO, List.of("EQ"));

    assertThat(service.runBatch(10).orElseThrow().requestId()).isEqualTo(day.id());
  }

  @Test
  void backfillItemsCarryTheIngestionEvidenceOnSuccessAndFailure() {
    provider.duplicated.add("K1");
    provider.conflicted.add("K2");
    var created = service.create(FROM, TO, List.of("EQ"));

    service.runBatch(10);

    var rows =
        jdbc.sql("select status, last_error from backfill_item where request_id = :id")
            .param("id", created.id())
            .query()
            .listOfRows();
    assertThat(rows)
        .anySatisfy(row -> {
          assertThat(row.get("status")).isEqualTo("DONE");
          assertThat(String.valueOf(row.get("last_error")))
              .contains("EXACT_DUPLICATE_COLLAPSED")
              .contains("raw=")
              .contains("normalized=true")
              .contains("removed=1")
              .contains("stored=");
        })
        .anySatisfy(row -> {
          assertThat(row.get("status")).isEqualTo("FAILED");
          assertThat(String.valueOf(row.get("last_error")))
              .startsWith("validation: DUPLICATE_TIMESTAMP")
              .contains("refused=true");
        });
  }
}
