package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Guards the real calendar file (not the test fixture). The dates below were reconciled on
 * 2026-11-26 against NSE's daily bhavcopy archive and the NSE circulars named in the file, so a
 * later edit cannot silently undo them.
 */
class NseCalendarFileTest {

  private static TradingCalendar calendar;

  @BeforeAll
  static void load() throws Exception {
    try (var reader =
        new InputStreamReader(
            NseCalendarFileTest.class.getResourceAsStream("/calendar/nse-calendar.csv"),
            StandardCharsets.UTF_8)) {
      calendar = TradingCalendar.fromCsv(reader);
    }
  }

  private static boolean trades(String date) {
    return calendar.isTradingDay(LocalDate.parse(date));
  }

  @Test
  void coversTheReconciledYears() {
    for (int year = 2014; year <= 2026; year++) {
      assertThat(calendar.covers(year)).as("covers %d", year).isTrue();
    }
    assertThat(calendar.covers(2013)).isFalse();
  }

  @Test
  void tradingDayCountsForTheCandidateYearsMatchIndexHistory() {
    // Days with a NIFTY 50 daily value (2014-2017) per the OM-27 10610 date-level comparison.
    int[][] expected = {{2014, 244}, {2015, 248}, {2016, 247}, {2017, 248}};
    for (int[] e : expected) {
      LocalDate from = LocalDate.of(e[0], 1, 1);
      assertThat(calendar.tradingDaysBetween(from, from.withDayOfYear(from.lengthOfYear())))
          .as("trading days in %d", e[0])
          .hasSize(e[1]);
    }
  }

  @Test
  void candidateExceptionsAreIncluded() {
    assertThat(trades("2014-03-22")).as("Saturday live session").isTrue();
    assertThat(trades("2014-04-24")).as("Parliamentary election closure").isFalse();
    assertThat(trades("2014-10-15")).as("Assembly election closure").isFalse();
    assertThat(trades("2015-02-28")).as("Saturday Budget session").isTrue();
    assertThat(trades("2016-10-30")).as("Sunday Muhurat").isTrue();
    assertThat(trades("2017-10-19")).as("Muhurat trading").isTrue();
  }

  @Test
  void dateDigestsMatchTheReviewedEvidence() throws Exception {
    // Canonical date-only digests from OM-27 comment 10615 (ascending YYYY-MM-DD, LF after each).
    assertThat(digest(2014))
        .isEqualTo("ec386871ef1da1e463704006775ab3755743903505fe99c6c261c04b9c9e3799");
    assertThat(digest(2015))
        .isEqualTo("421b92d72335bf436eee9ba81809b4c6f89982d856fdd0d1601b8307dd82e035");
    assertThat(digest(2016))
        .isEqualTo("68c29ef4e3d0c0c8fd25dc847d28cc1cb3d9ad1a535df82cd6bcc14d1b367f66");
    assertThat(digest(2017))
        .isEqualTo("234f8c80dbba3358adadc9db36adb6e3998d600a2a27ac39bc014e7d90dc18cf");
  }

  private static String digest(int year) throws Exception {
    LocalDate from = LocalDate.of(year, 1, 1);
    var sb = new StringBuilder();
    for (LocalDate d : calendar.tradingDaysBetween(from, from.withDayOfYear(from.lengthOfYear()))) {
      sb.append(d).append('\n');
    }
    var bytes =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(sb.toString().getBytes(StandardCharsets.UTF_8));
    var hex = new StringBuilder();
    for (byte b : bytes) {
      hex.append(String.format("%02x", b));
    }
    return hex.toString();
  }

  @Test
  void amendmentsFoundThroughIndexHistoryAreIncluded() {
    assertThat(trades("2019-04-29")).as("Mumbai Lok Sabha election").isFalse();
    assertThat(trades("2019-10-21")).as("Maharashtra assembly election").isFalse();
    assertThat(trades("2019-10-27")).as("Sunday Muhurat").isTrue();
    assertThat(trades("2020-02-01")).as("Budget Saturday").isTrue();
    assertThat(trades("2020-11-14")).as("Saturday Muhurat").isTrue();
    assertThat(trades("2023-06-28")).as("Bakri Id moved away").isTrue();
    assertThat(trades("2023-06-29")).as("Bakri Id moved here").isFalse();
    assertThat(trades("2023-11-12")).as("Sunday Muhurat").isTrue();
  }

  @Test
  void tradingDayCountsMatchIndexHistory() {
    // Days with a Nifty 50 daily value, counted on 2026-11-26 (Upstox history).
    int[][] expected = {
      {2018, 246}, {2019, 245}, {2020, 252}, {2021, 248}, {2022, 248}, {2023, 246}
    };
    for (int[] e : expected) {
      LocalDate from = LocalDate.of(e[0], 1, 1);
      assertThat(calendar.tradingDaysBetween(from, from.withDayOfYear(from.lengthOfYear())))
          .as("trading days in %d", e[0])
          .hasSize(e[1]);
    }
  }

  @Test
  void amendmentsMissingFromTheAnnualCircularsAreIncluded() {
    assertThat(trades("2024-01-20")).as("Saturday session").isTrue();
    assertThat(trades("2024-01-22")).as("declared public holiday").isFalse();
    assertThat(trades("2024-03-02")).as("DR live session").isTrue();
    assertThat(trades("2024-05-18")).as("DR live session").isTrue();
    assertThat(trades("2024-05-20")).as("election holiday").isFalse();
    assertThat(trades("2024-11-20")).as("assembly election holiday").isFalse();
    assertThat(trades("2025-02-01")).as("Budget Saturday").isTrue();
    assertThat(trades("2026-01-15")).as("municipal election holiday").isFalse();
    assertThat(trades("2026-02-01")).as("Budget Sunday").isTrue();
  }

  @Test
  void muhuratSessionsTradeEvenOnAHoliday() {
    assertThat(trades("2024-11-01")).isTrue();
    assertThat(trades("2025-10-21")).isTrue();
    assertThat(trades("2026-11-08")).as("Sunday Muhurat").isTrue();
    assertThat(trades("2025-10-22")).as("Balipratipada").isFalse();
  }

  @Test
  void tradingDayCountsMatchTheArchive() {
    // Days with an NSE CM bhavcopy file, counted from the archive on 2026-11-26.
    assertThat(
            calendar
                .tradingDaysBetween(LocalDate.parse("2024-01-01"), LocalDate.parse("2024-12-31"))
                .size())
        .isEqualTo(ARCHIVE_DAYS_2024);
    assertThat(
            calendar
                .tradingDaysBetween(LocalDate.parse("2025-01-01"), LocalDate.parse("2025-12-31"))
                .size())
        .isEqualTo(ARCHIVE_DAYS_2025);
  }

  private static final int ARCHIVE_DAYS_2024 = 249;
  private static final int ARCHIVE_DAYS_2025 = 249;
}
