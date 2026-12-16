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
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Ingestion against a real Postgres with a fake provider: synthetic candles over the fixture
 * calendar, never real exchange data.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class CandleIngestionServiceIT extends PostgresIntegrationTest {

  @Autowired CandleRepository candles;
  @Autowired JdbcClient jdbc;

  private final TradingCalendar calendar = TestCalendars.fixture();
  private final CandleValidator validator = new CandleValidator(calendar, QualityRules.defaults());
  private final Clock clock = Clock.fixed(Instant.parse("2026-11-26T12:00:00Z"), ZoneOffset.UTC);

  /** Returns whatever the test sets, under a given provider name. */
  static final class FakeProvider implements MarketDataProvider {
    private final String name;
    List<Candle> next = List.of();
    List<Candle> bulkNext = List.of();
    int bulkCalls;

    FakeProvider(String name) {
      this.name = name;
    }

    @Override
    public String name() {
      return name;
    }

    @Override
    public Set<Interval> supportedIntervals() {
      return EnumSet.of(Interval.DAY);
    }

    @Override
    public List<Candle> candles(
        String providerKey, Interval interval, LocalDate from, LocalDate to) {
      return next;
    }

    @Override
    public List<Candle> bulkCandles(
        String providerKey, Interval interval, LocalDate from, LocalDate to) {
      bulkCalls++;
      return bulkNext;
    }
  }

  @BeforeEach
  void setUp() {
    jdbc.sql(
            "truncate paper_review, paper_equity, paper_signal_snapshot, paper_trade, paper_position, paper_order, paper_account_settings, paper_account_event, paper_account,"
                + " candle_quality, historical_identity_extraction, historical_identity_observation, nse_bhavcopy_absence, nse_bhavcopy_import_selection, nse_bhavcopy_archive, candle, backfill_item, backfill_request, autonomy_switch_event, paper_account_autonomy, watchlist_item, watchlist, instrument_alias,"
                + " instrument_provider_key, instrument"
                + " restart identity cascade")
        .update();
    long id =
        jdbc.sql(
                """
                insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                        name, isin, tick_size, lot_size, first_seen_on,
                                        last_seen_on)
                values ('NSE', 'EQ', 'ACMECOOK', 'EQ', 'EQ', 'ACME COOKERS', :isin, 0.05, 1,
                        '2026-11-26', '2026-11-26')
                returning id
                """)
            .param("isin", InstrumentLoaderIT.isin(1))
            .query(Long.class)
            .single();
    for (String provider : List.of("ALPHA", "BETA")) {
      jdbc.sql(
              """
              insert into instrument_provider_key (provider, provider_key, instrument_id,
                                                   first_seen_on, last_seen_on)
              values (:p, :k, :id, '2026-11-26', '2026-11-26')
              """)
          .param("p", provider)
          .param("k", provider + "|ACME")
          .param("id", id)
          .update();
    }
  }

  private CandleIngestionService service(FakeProvider provider) {
    return new CandleIngestionService(provider, candles, validator, clock);
  }

  private static Candle day(String date, String close) {
    BigDecimal c = new BigDecimal(close);
    return Candle.daily(
        LocalDate.parse(date), c, c.add(BigDecimal.ONE), c.subtract(BigDecimal.ONE), c, 100);
  }

  private long storedCount() {
    return jdbc.sql("select count(*) from candle").query(Long.class).single();
  }

  @Test
  void validCandlesAreStoredUnderTheProviderAsSource() {
    var alpha = new FakeProvider("ALPHA");
    alpha.next = SyntheticCandles.daily(calendar, LocalDate.parse("2026-01-05"), 10, 7L);

    var result =
        service(alpha)
            .ingest(
                "ACMECOOK",
                Interval.DAY,
                LocalDate.parse("2026-01-05"),
                LocalDate.parse("2026-01-16"));

    assertThat(result.stored()).isEqualTo(10);
    assertThat(result.issues()).isEmpty();
    assertThat(
            service(alpha)
                .stored(
                    "ACMECOOK",
                    Interval.DAY,
                    LocalDate.parse("2026-01-05"),
                    LocalDate.parse("2026-01-16")))
        .usingRecursiveComparison()
        .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
        .isEqualTo(alpha.next); // same values; the database stores 4 decimal places
  }

  @Test
  void historyConfirmationSkipsExistingPartitionScansButChecksNewWrites() {
    assertThat(
            jdbc.sql(
                    """
                    select convalidated
                    from pg_constraint
                    where conrelid = 'candle'::regclass
                      and conname = 'candle_history_confirmation_shape'
                    """)
                .query(Boolean.class)
                .single())
        .isFalse();

    var alpha = new FakeProvider("ALPHA");
    alpha.next = List.of(day("2026-01-23", "100"));
    service(alpha)
        .ingest(
            "ACMECOOK", Interval.DAY, LocalDate.parse("2026-01-23"), LocalDate.parse("2026-01-23"));

    assertThatThrownBy(() ->
            jdbc.sql(
                    """
                    update candle
                    set history_confirmed_at = ingested_at + interval '1 second'
                    """)
                .update())
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
        .hasMessageContaining("candle_history_confirmation_shape");

    jdbc.sql("update candle set history_confirmed_at = null").update();
    assertThat(storedCount()).isEqualTo(1);

    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, ts, open, high, low, close,
                                volume, source, ingested_at)
            select instrument_id, 'MINUTE_1', '2026-01-23T04:00:00Z'::timestamptz,
                   open, high, low, close, volume, source, ingested_at
            from candle where bar_interval = 'DAY'
            """)
        .update();

    assertThatThrownBy(() ->
            jdbc.sql(
                    """
                    update candle set history_confirmed_at = ingested_at
                    where bar_interval = 'MINUTE_1'
                    """)
                .update())
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
        .hasMessageContaining("candle_history_confirmation_shape");
    assertThat(storedCount()).isEqualTo(2);
  }

  @Test
  void confirmedHistoryCannotBeDowngradedByProvisionalSnapshot() {
    var alpha = new FakeProvider("ALPHA");
    LocalDate session = LocalDate.parse("2026-01-23");
    alpha.next = List.of(day("2026-01-23", "100"));
    service(alpha).ingest("ACMECOOK", Interval.DAY, session, session);
    var target = candles.shareTarget("NSE", "ACMECOOK", "ALPHA").orElseThrow();
    candles.upsert(
        target.instrumentId(),
        Interval.DAY,
        "ALPHA",
        List.of(day("2026-01-23", "90")),
        clock.instant().plusSeconds(60));
    assertThat(service(alpha).stored("ACMECOOK", Interval.DAY, session, session).getFirst().close())
        .isEqualByComparingTo("100");
    assertThat(
            jdbc.sql("select history_confirmed_at is not null from candle")
                .query(Boolean.class)
                .single())
        .isTrue();
    alpha.next = List.of(day("2026-01-23", "101"));
    service(alpha).ingest("ACMECOOK", Interval.DAY, session, session);
    assertThat(service(alpha).stored("ACMECOOK", Interval.DAY, session, session).getFirst().close())
        .isEqualByComparingTo("101");
  }

  @Test
  void twoProvidersKeepSeparateHistoriesForTheSameDays() {
    var alpha = new FakeProvider("ALPHA");
    var beta = new FakeProvider("BETA");
    alpha.next = List.of(day("2026-01-23", "100.00"));
    beta.next = List.of(day("2026-01-23", "100.05")); // slightly different close

    service(alpha)
        .ingest(
            "ACMECOOK", Interval.DAY, LocalDate.parse("2026-01-23"), LocalDate.parse("2026-01-23"));
    service(beta)
        .ingest(
            "ACMECOOK", Interval.DAY, LocalDate.parse("2026-01-23"), LocalDate.parse("2026-01-23"));

    assertThat(storedCount()).isEqualTo(2);
    LocalDate d = LocalDate.parse("2026-01-23");
    assertThat(service(alpha).stored("ACMECOOK", Interval.DAY, d, d).get(0).close())
        .isEqualByComparingTo("100.00");
    assertThat(service(beta).stored("ACMECOOK", Interval.DAY, d, d).get(0).close())
        .isEqualByComparingTo("100.05");
  }

  @Test
  void anyValidationErrorStoresNothing() {
    var alpha = new FakeProvider("ALPHA");
    alpha.next = List.of(day("2026-01-23", "100"), day("2026-01-26", "100")); // 26th: holiday

    var result =
        service(alpha)
            .ingest(
                "ACMECOOK",
                Interval.DAY,
                LocalDate.parse("2026-01-23"),
                LocalDate.parse("2026-01-26"));

    assertThat(result.stored()).isZero();
    assertThat(result.issues()).extracting(QualityIssue::code).contains("NOT_TRADING_DAY");
    assertThat(storedCount()).isZero();
  }

  @Test
  void reingestingTheSameDaysUpdatesInPlace() {
    var alpha = new FakeProvider("ALPHA");
    alpha.next = List.of(day("2026-01-23", "100"));
    service(alpha)
        .ingest(
            "ACMECOOK", Interval.DAY, LocalDate.parse("2026-01-23"), LocalDate.parse("2026-01-23"));
    alpha.next = List.of(day("2026-01-23", "101"));

    service(alpha)
        .ingest(
            "ACMECOOK", Interval.DAY, LocalDate.parse("2026-01-23"), LocalDate.parse("2026-01-23"));

    assertThat(storedCount()).isEqualTo(1);
  }

  @Test
  void unknownSharesAndUncoveredYearsAreRefused() {
    var alpha = new FakeProvider("ALPHA");
    alpha.next = List.of(day("2027-01-04", "100"));

    assertThatThrownBy(() ->
            service(alpha)
                .ingest(
                    "NOSUCH",
                    Interval.DAY,
                    LocalDate.parse("2026-01-23"),
                    LocalDate.parse("2026-01-23")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            service(alpha)
                .ingest(
                    "ACMECOOK",
                    Interval.DAY,
                    LocalDate.parse("2027-01-04"),
                    LocalDate.parse("2027-01-04")))
        .isInstanceOf(CalendarNotCoveredException.class);
    assertThat(storedCount()).isZero();
  }

  @Test
  void exactDuplicatesAreStoredOnceWithAnAuditWarning() {
    var alpha = new FakeProvider("ALPHA");
    alpha.next =
        List.of(day("2026-01-23", "100"), day("2026-01-23", "100"), day("2026-01-27", "101"));

    var result =
        service(alpha)
            .ingest(
                "ACMECOOK",
                Interval.DAY,
                LocalDate.parse("2026-01-23"),
                LocalDate.parse("2026-01-27"));

    assertThat(result.hasErrors()).isFalse();
    assertThat(result.fetched()).isEqualTo(2);
    assertThat(result.stored()).isEqualTo(2);
    assertThat(result.issues())
        .extracting(QualityIssue::code)
        .contains("EXACT_DUPLICATE_COLLAPSED");
    assertThat(storedCount()).isEqualTo(2);
  }

  @Test
  void conflictingDuplicatesStoreNothingFromTheBatch() {
    var alpha = new FakeProvider("ALPHA");
    alpha.next =
        List.of(day("2026-01-23", "100"), day("2026-01-23", "101"), day("2026-01-27", "101"));

    var result =
        service(alpha)
            .ingest(
                "ACMECOOK",
                Interval.DAY,
                LocalDate.parse("2026-01-23"),
                LocalDate.parse("2026-01-27"));

    assertThat(result.hasErrors()).isTrue();
    assertThat(result.stored()).isZero();
    assertThat(result.issues()).extracting(QualityIssue::code).contains("DUPLICATE_TIMESTAMP");
    assertThat(storedCount()).isZero();
  }

  @Test
  void reingestingExactDuplicatesIsIdempotent() {
    var alpha = new FakeProvider("ALPHA");
    alpha.next = List.of(day("2026-01-23", "100"), day("2026-01-23", "100"));
    var from = LocalDate.parse("2026-01-23");

    service(alpha).ingest("ACMECOOK", Interval.DAY, from, from);
    service(alpha).ingest("ACMECOOK", Interval.DAY, from, from);

    assertThat(storedCount()).isEqualTo(1);
  }

  @Test
  void aZeroPriceBarIsRefusedNotHiddenAsAPlaceholder() {
    var alpha = new FakeProvider("ALPHA");
    BigDecimal zero = BigDecimal.ZERO;
    alpha.next = List.of(Candle.daily(LocalDate.parse("2026-01-24"), zero, zero, zero, zero, 0));

    var result =
        service(alpha)
            .ingest(
                "ACMECOOK",
                Interval.DAY,
                LocalDate.parse("2026-01-24"),
                LocalDate.parse("2026-01-24"));

    assertThat(result.stored()).isZero();
    assertThat(result.issues()).extracting(QualityIssue::code).contains("NON_POSITIVE_PRICE");
    assertThat(storedCount()).isZero();
  }

  @Test
  void bulkIngestionCollapsesExactDuplicatesAndReportsCounts() {
    var alpha = new FakeProvider("ALPHA");
    alpha.bulkNext =
        List.of(day("2026-01-23", "100"), day("2026-01-23", "100"), day("2026-01-27", "101"));

    var result =
        service(alpha)
            .ingestBulk(
                new CandleRepository.Target(
                    jdbc.sql("select id from instrument where trading_symbol = 'ACMECOOK'")
                        .query(Long.class)
                        .single(),
                    "ACMECOOK",
                    "ALPHA|ACME"),
                Interval.DAY,
                LocalDate.parse("2026-01-23"),
                LocalDate.parse("2026-01-27"));

    assertThat(alpha.bulkCalls).isEqualTo(1);
    assertThat(result.hasErrors()).isFalse();
    assertThat(result.received()).isEqualTo(3);
    assertThat(result.fetched()).isEqualTo(2);
    assertThat(result.removed()).isEqualTo(1);
    assertThat(result.normalized()).isTrue();
    assertThat(result.evidence())
        .contains("instrument=ACMECOOK", "source=ALPHA", "range=2026-01-23..2026-01-27")
        .contains("raw=3 normalized=true normalizedCount=2 removed=1 stored=2 refused=false")
        .contains("WARNING:EXACT_DUPLICATE_COLLAPSED x1 at [2026-01-22T18:30:00Z]");
    assertThat(result.stored()).isEqualTo(2);
    assertThat(result.issues())
        .extracting(QualityIssue::code)
        .contains("EXACT_DUPLICATE_COLLAPSED");
    assertThat(storedCount()).isEqualTo(2);
  }

  @Test
  void bulkConflictingDuplicatesStoreNothing() {
    var alpha = new FakeProvider("ALPHA");
    alpha.bulkNext = List.of(day("2026-01-23", "100"), day("2026-01-23", "101"));

    var result =
        service(alpha)
            .ingestBulk(
                new CandleRepository.Target(
                    jdbc.sql("select id from instrument where trading_symbol = 'ACMECOOK'")
                        .query(Long.class)
                        .single(),
                    "ACMECOOK",
                    "ALPHA|ACME"),
                Interval.DAY,
                LocalDate.parse("2026-01-23"),
                LocalDate.parse("2026-01-23"));

    assertThat(result.hasErrors()).isTrue();
    assertThat(result.stored()).isZero();
    assertThat(storedCount()).isZero();
  }

  @Test
  void aNullFieldRefusesTheWholeBatchWithAClearDiagnostic() {
    var alpha = new FakeProvider("ALPHA");
    alpha.next =
        List.of(
            day("2026-01-23", "100"),
            new Candle(
                day("2026-01-26", "100").ts(),
                null,
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.ONE,
                10));

    var result =
        service(alpha)
            .ingest(
                "ACMECOOK",
                Interval.DAY,
                LocalDate.parse("2026-01-23"),
                LocalDate.parse("2026-01-27"));

    assertThat(result.stored()).isZero();
    assertThat(result.issues()).extracting(QualityIssue::code).contains("MALFORMED_CANDLE");
    assertThat(storedCount()).isZero();
  }

  @Test
  void aMalformedBatchIsRefusedWithoutCountingNormalizationRemovals() {
    var alpha = new FakeProvider("ALPHA");
    alpha.next =
        List.of(
            day("2026-01-23", "100"),
            new Candle(
                day("2026-01-26", "100").ts(),
                null,
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.ONE,
                10));

    var result =
        service(alpha)
            .ingest(
                "ACMECOOK",
                Interval.DAY,
                LocalDate.parse("2026-01-23"),
                LocalDate.parse("2026-01-27"));

    assertThat(result.received()).isEqualTo(2);
    assertThat(result.normalized()).isFalse();
    assertThat(result.removed()).isZero();
    assertThat(result.fetched()).isZero();
    assertThat(result.evidence()).contains("normalized=false").contains("refused=true");
  }
}
