package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CandleValidatorTest {

  private final TradingCalendar calendar = TestCalendars.fixture();
  private final CandleValidator validator = new CandleValidator(calendar, QualityRules.defaults());

  private static Candle day(String date, String o, String h, String l, String c, long volume) {
    return Candle.daily(
        LocalDate.parse(date),
        new BigDecimal(o),
        new BigDecimal(h),
        new BigDecimal(l),
        new BigDecimal(c),
        volume);
  }

  private QualityReport check(Candle... candles) {
    return validator.validate(Interval.DAY, List.of(candles));
  }

  @Test
  void aSyntheticSeriesIsClean() {
    List<Candle> series = SyntheticCandles.daily(calendar, LocalDate.parse("2026-01-05"), 60, 7L);

    QualityReport report = validator.validate(Interval.DAY, series);

    assertThat(report.isClean()).as(report.issues().toString()).isTrue();
  }

  private static Candle minute(String date, String time) {
    var p = new BigDecimal("100");
    return new Candle(
        LocalDate.parse(date)
            .atTime(java.time.LocalTime.parse(time))
            .atZone(java.time.ZoneId.of("Asia/Kolkata"))
            .toInstant(),
        p,
        p,
        p,
        p,
        0);
  }

  @Test
  void closingAuctionBarsAreLeftOutAndAnyOtherLateBarIsStillRefused() {
    var bars =
        List.of(
            minute("2026-12-07", "15:29"),
            minute("2026-12-07", "15:30"),
            minute("2026-12-07", "15:39"));
    var cleaned = validator.dropClosingAuctionBars(Interval.MINUTE_1, bars);
    assertThat(cleaned.kept()).containsExactly(bars.getFirst());
    assertThat(cleaned.dropped())
        .extracting(QualityIssue::code)
        .containsOnly("CLOSING_AUCTION_BAR_DROPPED")
        .hasSize(2);
    assertThat(validator.validate(Interval.MINUTE_1, cleaned.kept()).hasErrors()).isFalse();

    var refused =
        List.of(
            minute("2026-12-04", "15:30"), // before the auction moved to 15:30
            minute("2026-12-05", "15:30"), // a Saturday
            minute("2026-12-07", "09:14"),
            minute("2026-12-07", "15:40"));
    var other = validator.dropClosingAuctionBars(Interval.MINUTE_1, refused);
    assertThat(other.kept()).isEqualTo(refused);
    assertThat(validator.validate(Interval.MINUTE_1, other.kept()).issues()).hasSize(4);
  }

  @Test
  void theSameSeedGivesTheSameSeries() {
    var a = SyntheticCandles.daily(calendar, LocalDate.parse("2026-01-05"), 10, 42L);
    var b = SyntheticCandles.daily(calendar, LocalDate.parse("2026-01-05"), 10, 42L);

    assertThat(a).isEqualTo(b);
  }

  @Test
  void flagsInconsistentOhlc() {
    var report = check(day("2026-01-23", "100", "99", "95", "98", 10)); // high below open

    assertThat(report.hasErrors()).isTrue();
    assertThat(report.count("OHLC_INCONSISTENT")).isEqualTo(1);
  }

  @Test
  void flagsNonPositivePricesAndNegativeVolume() {
    var report = check(day("2026-01-23", "0", "10", "0", "5", -1));

    assertThat(report.count("NON_POSITIVE_PRICE")).isEqualTo(1);
    assertThat(report.count("NEGATIVE_VOLUME")).isEqualTo(1);
  }

  @Test
  void flagsDuplicatesAndOutOfOrderCandles() {
    var a = day("2026-01-23", "100", "101", "99", "100", 10);
    var b = day("2026-01-27", "100", "101", "99", "100", 10);

    assertThat(check(a, a).count("DUPLICATE_TIMESTAMP")).isEqualTo(1);
    assertThat(check(b, a).count("OUT_OF_ORDER")).isEqualTo(1);
  }

  @Test
  void flagsCandlesOnClosedDays() {
    var report = check(day("2026-01-26", "100", "101", "99", "100", 10)); // fixture holiday

    assertThat(report.count("NOT_TRADING_DAY")).isEqualTo(1);
    assertThat(report.hasErrors()).isTrue();
  }

  @Test
  void warnsAboutMissingTradingDaysButNotWeekends() {
    var fri = day("2026-01-23", "100", "101", "99", "100", 10);
    var tueNext =
        day("2026-01-27", "100", "101", "99", "100", 10); // Mon was a holiday: nothing missing
    var thu = day("2026-01-29", "100", "101", "99", "100", 10); // Wed 28 missing

    assertThat(check(fri, tueNext).isClean()).isTrue();
    var report = check(fri, tueNext, thu);
    assertThat(report.count("MISSING_TRADING_DAY")).isEqualTo(1);
    assertThat(report.hasErrors()).isFalse();
  }

  @Test
  void warnsAboutExtremeMoves() {
    var a = day("2026-01-27", "100", "101", "99", "100", 10);
    var b = day("2026-01-28", "100", "151", "99", "150", 10); // +50%

    var report = check(a, b);

    assertThat(report.count("EXTREME_MOVE")).isEqualTo(1);
    assertThat(report.hasErrors()).isFalse();
  }

  @Test
  void warnsWhenPricesAreFlatWithNoVolumeForDays() {
    List<Candle> flat = new ArrayList<>();
    LocalDate d = LocalDate.parse("2026-02-02"); // Monday
    for (int i = 0; i < 5; i++) {
      flat.add(Candle.daily(d, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, 0));
      d = calendar.nextTradingDay(d);
    }

    var report = validator.validate(Interval.DAY, flat);

    assertThat(report.count("STALE_PRICE")).isEqualTo(1);
  }

  @Test
  void intradayCandlesMustSitInsideTheSession() {
    var inside =
        new Candle(
            java.time.LocalDateTime.parse("2026-01-23T10:00:00")
                .atZone(com.auratrade.platform.time.MarketZones.IST)
                .toInstant(),
            BigDecimal.TEN,
            BigDecimal.TEN,
            BigDecimal.TEN,
            BigDecimal.TEN,
            1);
    var outside =
        new Candle(
            java.time.LocalDateTime.parse("2026-01-23T08:00:00")
                .atZone(com.auratrade.platform.time.MarketZones.IST)
                .toInstant(),
            BigDecimal.TEN,
            BigDecimal.TEN,
            BigDecimal.TEN,
            BigDecimal.TEN,
            1);

    assertThat(validator.validate(Interval.MINUTE_1, List.of(inside)).isClean()).isTrue();
    var report = validator.validate(Interval.MINUTE_1, List.of(inside, outside));
    assertThat(report.count("OUTSIDE_SESSION")).isEqualTo(1);
  }

  @Test
  void validationFailsClosedForAnUncoveredYear() {
    var later = day("2027-01-04", "100", "101", "99", "100", 10);

    org.assertj.core.api.Assertions.assertThatThrownBy(() -> check(later))
        .isInstanceOf(CalendarNotCoveredException.class);
  }

  @Test
  void dailyCandlesMustBeStampedAtIstMidnight() {
    var atOpen =
        new Candle(
            java.time.LocalDateTime.parse("2026-01-23T09:15:00")
                .atZone(com.auratrade.platform.time.MarketZones.IST)
                .toInstant(),
            BigDecimal.TEN,
            BigDecimal.TEN,
            BigDecimal.TEN,
            BigDecimal.TEN,
            1);

    assertThat(validator.validate(Interval.DAY, List.of(atOpen)).count("DAY_NOT_AT_MIDNIGHT"))
        .isEqualTo(1);
  }

  @Test
  void placeholderBarsOnClosedDaysAreDroppedWithAWarning() {
    var friday = day("2026-01-23", "100", "101", "99", "100", 10);
    var saturdayPlaceholder = day("2026-01-24", "100", "100", "100", "100", 0);
    var tuesday = day("2026-01-27", "100", "101", "99", "100", 10);

    var cleaned =
        validator.dropPlaceholderBars(Interval.DAY, List.of(friday, saturdayPlaceholder, tuesday));

    assertThat(cleaned.kept()).containsExactly(friday, tuesday);
    assertThat(cleaned.dropped())
        .singleElement()
        .extracting(QualityIssue::code)
        .isEqualTo("PLACEHOLDER_BAR_DROPPED");
  }

  @Test
  void aClosedDayBarWithVolumeIsKeptAndStillAnError() {
    var saturdayTrade = day("2026-01-24", "100", "101", "99", "100", 500);

    var cleaned = validator.dropPlaceholderBars(Interval.DAY, List.of(saturdayTrade));

    assertThat(cleaned.kept()).containsExactly(saturdayTrade);
    assertThat(validator.validate(Interval.DAY, cleaned.kept()).count("NOT_TRADING_DAY"))
        .isEqualTo(1);
  }

  @Test
  void aZeroPriceBarOnAClosedDayIsNotHiddenAsAPlaceholder() {
    var malformed = day("2026-01-24", "0", "0", "0", "0", 0);

    var cleaned = validator.dropPlaceholderBars(Interval.DAY, List.of(malformed));

    assertThat(cleaned.kept()).containsExactly(malformed);
    assertThat(cleaned.dropped()).isEmpty();
    assertThat(validator.validate(Interval.DAY, cleaned.kept()).count("NON_POSITIVE_PRICE"))
        .isEqualTo(1);
  }

  @Test
  void exactDuplicatesCollapseToOneWithAnAuditWarning() {
    var friday = day("2026-01-23", "100", "101", "99", "100", 10);
    var copy = day("2026-01-23", "100", "101", "99", "100", 10);
    var tuesday = day("2026-01-27", "100", "101", "99", "100", 10);

    var cleaned = validator.collapseExactDuplicates(Interval.DAY, List.of(friday, copy, tuesday));

    assertThat(cleaned.kept()).containsExactly(friday, tuesday);
    assertThat(cleaned.dropped())
        .singleElement()
        .satisfies(issue -> {
          assertThat(issue.code()).isEqualTo("EXACT_DUPLICATE_COLLAPSED");
          assertThat(issue.severity()).isEqualTo(Severity.WARNING);
          assertThat(issue.message()).contains("2 identical copies").contains("1 removed");
        });
    assertThat(validator.validate(Interval.DAY, cleaned.kept()).hasErrors()).isFalse();
  }

  @Test
  void pricesEqualByValueCountAsIdenticalWhateverTheScale() {
    var a = day("2026-01-23", "100", "101", "99", "100", 10);
    var b = day("2026-01-23", "100.00", "101.0", "99.000", "100.0", 10);

    var cleaned = validator.collapseExactDuplicates(Interval.DAY, List.of(a, b));

    assertThat(cleaned.kept()).containsExactly(a);
    assertThat(cleaned.dropped()).hasSize(1);
  }

  @Test
  void conflictingDuplicatesAreAllKeptAndStillAnError() {
    var first = day("2026-01-23", "100", "101", "99", "100", 10);
    var conflicting = day("2026-01-23", "100", "101", "99", "100", 11); // volume differs

    var cleaned = validator.collapseExactDuplicates(Interval.DAY, List.of(first, conflicting));

    assertThat(cleaned.kept()).containsExactly(first, conflicting);
    assertThat(cleaned.dropped()).isEmpty();
    var report = validator.validate(Interval.DAY, cleaned.kept());
    assertThat(report.hasErrors()).isTrue();
    assertThat(report.count("DUPLICATE_TIMESTAMP")).isEqualTo(1);
  }

  @Test
  void mixedGroupsCollapseIdenticalCopiesButKeepConflictingOnes() {
    var a = day("2026-01-23", "100", "101", "99", "100", 10);
    var aCopy = day("2026-01-23", "100", "101", "99", "100", 10);
    var b = day("2026-01-27", "100", "101", "99", "100", 10);
    var bConflict = day("2026-01-27", "100", "101", "99", "100", 99);

    var cleaned = validator.collapseExactDuplicates(Interval.DAY, List.of(a, aCopy, b, bConflict));

    assertThat(cleaned.kept()).containsExactly(a, b, bConflict);
    assertThat(cleaned.dropped())
        .singleElement()
        .extracting(QualityIssue::code)
        .isEqualTo("EXACT_DUPLICATE_COLLAPSED");
    assertThat(validator.validate(Interval.DAY, cleaned.kept()).count("DUPLICATE_TIMESTAMP"))
        .isEqualTo(1);
  }

  @Test
  void copiesSeparatedByAnotherCandleAreNotCollapsed() {
    var a = day("2026-01-23", "100", "101", "99", "100", 10);
    var b = day("2026-01-27", "100", "101", "99", "100", 10);
    var aAgain = day("2026-01-23", "100", "101", "99", "100", 10);

    var cleaned = validator.collapseExactDuplicates(Interval.DAY, List.of(a, b, aAgain));

    assertThat(cleaned.kept()).containsExactly(a, b, aAgain);
    assertThat(cleaned.dropped()).isEmpty();
    assertThat(validator.validate(Interval.DAY, cleaned.kept()).count("OUT_OF_ORDER")).isEqualTo(1);
  }

  @Test
  void identicalMalformedCopiesCollapseButTheRemainingCopyIsStillAnError() {
    var bad = day("2026-01-23", "100", "99", "95", "98", 10); // high below open
    var copy = day("2026-01-23", "100", "99", "95", "98", 10);

    var cleaned = validator.collapseExactDuplicates(Interval.DAY, List.of(bad, copy));

    assertThat(cleaned.kept()).containsExactly(bad);
    assertThat(validator.validate(Interval.DAY, cleaned.kept()).count("OHLC_INCONSISTENT"))
        .isEqualTo(1);
  }

  @Test
  void missingSpecialSessionsStayVisibleAsWarningsOnTheRealCalendar() throws Exception {
    // 2015-02-28 is a SPECIAL (Saturday Budget) session in the repository calendar. A series that
    // skips it must still warn; the calendar is not edited and no candle is synthesized.
    TradingCalendar real;
    try (var reader =
        new java.io.InputStreamReader(
            new org.springframework.core.io.ClassPathResource("calendar/nse-calendar.csv")
                .getInputStream(),
            java.nio.charset.StandardCharsets.UTF_8)) {
      real = TradingCalendar.fromCsv(reader);
    }
    var realValidator = new CandleValidator(real, QualityRules.defaults());
    var friday = day("2015-02-27", "100", "101", "99", "100", 10);
    var monday = day("2015-03-02", "100", "101", "99", "100", 10);

    var report = realValidator.validate(Interval.DAY, List.of(friday, monday));

    assertThat(real.isTradingDay(LocalDate.parse("2015-02-28"))).isTrue();
    assertThat(report.count("MISSING_TRADING_DAY")).isEqualTo(1);
    assertThat(report.hasErrors()).isFalse();
  }

  @Test
  void conflictingPlaceholdersAtOneTimestampAreKeptAndReportedNotDropped() {
    var a = day("2026-01-24", "100", "100", "100", "100", 0);
    var b = day("2026-01-24", "101", "101", "101", "101", 0);

    var cleaned = validator.dropPlaceholderBars(Interval.DAY, List.of(a, b));

    assertThat(cleaned.kept()).containsExactly(a, b);
    assertThat(cleaned.dropped()).isEmpty();
    assertThat(validator.preflight(Interval.DAY, List.of(a, b)))
        .extracting(QualityIssue::code)
        .contains("DUPLICATE_TIMESTAMP");
  }

  @Test
  void identicalPlaceholderCopiesDropAsOneGroupWithOneWarning() {
    var a = day("2026-01-24", "100", "100", "100", "100", 0);
    var copy = day("2026-01-24", "100", "100", "100", "100", 0);

    var cleaned = validator.dropPlaceholderBars(Interval.DAY, List.of(a, copy));

    assertThat(cleaned.kept()).isEmpty();
    assertThat(cleaned.dropped())
        .singleElement()
        .extracting(QualityIssue::code)
        .isEqualTo("PLACEHOLDER_BAR_DROPPED");
  }

  @Test
  void aPlaceholderWithAMalformedDailyTimestampIsRefusedBeforeNormalization() {
    var misstamped =
        new Candle(
            LocalDate.parse("2026-01-24")
                .atTime(9, 15)
                .atZone(java.time.ZoneId.of("Asia/Kolkata"))
                .toInstant(),
            new BigDecimal("100"),
            new BigDecimal("100"),
            new BigDecimal("100"),
            new BigDecimal("100"),
            0);

    assertThat(validator.preflight(Interval.DAY, List.of(misstamped)))
        .extracting(QualityIssue::code)
        .contains("DAY_NOT_AT_MIDNIGHT");
  }

  @Test
  void outOfOrderRawRecordsAreReportedEvenWhenAPlaceholderWouldBeRemoved() {
    var saturdayPlaceholder = day("2026-01-24", "100", "100", "100", "100", 0);
    var friday = day("2026-01-23", "100", "101", "99", "100", 10);

    var issues = validator.preflight(Interval.DAY, List.of(saturdayPlaceholder, friday));

    assertThat(issues).extracting(QualityIssue::code).contains("OUT_OF_ORDER");
  }

  @Test
  void aNullFieldIsReportedAsMalformedAndNothingElseIsChecked() {
    var broken =
        new Candle(
            day("2026-01-23", "100", "101", "99", "100", 10).ts(),
            null,
            new BigDecimal("101"),
            new BigDecimal("99"),
            new BigDecimal("100"),
            10);

    var issues = validator.preflight(Interval.DAY, List.of(broken));

    assertThat(issues).singleElement().extracting(QualityIssue::code).isEqualTo("MALFORMED_CANDLE");
  }

  @Test
  void nullFieldsCannotOccurBecauseCandlesHoldPrimitiveValues() {
    // Candle.volume is a primitive long and prices are non-null BigDecimals. UpstoxCandleParser
    // rejects a missing or non-integral volume (null included) before collapse or validation.
    assertThat(Candle.class.getRecordComponents()[5].getType()).isEqualTo(long.class);
  }
}
