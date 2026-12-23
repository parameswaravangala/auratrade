package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.ExchangeCalendars.Draft;
import com.auratrade.marketdata.ExchangeCalendars.Entry;
import com.auratrade.marketdata.ExchangeCalendars.Kind;
import com.auratrade.platform.audit.AuditLog;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** ADR 0090: circular imports. All 2027 dates here are made up; none is a real NSE holiday. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ExchangeCalendarsIT extends PostgresIntegrationTest {

  private static final LocalDate MADE_UP = LocalDate.of(2027, 5, 12); // a Wednesday
  private static final LocalDate SUNDAY = LocalDate.of(2027, 10, 31);

  @Autowired JdbcClient jdbc;
  @Autowired PlatformTransactionManager transactions;

  private TradingCalendar calendar = TestCalendars.fixture();
  private Instant now = Instant.parse("2026-12-23T06:00:00Z");

  @BeforeEach
  @AfterEach
  void clear() {
    jdbc.sql("truncate exchange_calendar_day, exchange_calendar_version restart identity").update();
  }

  private ExchangeCalendars at(TradingCalendar c) {
    Clock clock = Clock.fixed(now, ZoneOffset.UTC);
    return new ExchangeCalendars(
        jdbc, c, new AuditLog(jdbc, clock), new TransactionTemplate(transactions), clock);
  }

  private ExchangeCalendars calendars() {
    return at(calendar);
  }

  private static Entry holiday(LocalDate d) {
    return new Entry(d, Kind.HOLIDAY, "Made-up holiday", null, null);
  }

  private static Draft draft(int year, String url, String circular, Entry... entries) {
    return new Draft(
        year,
        "CM",
        "Asia/Kolkata",
        url,
        circular,
        LocalDate.of(2026, 12, 10),
        "circular.pdf",
        "%PDF-1.7 test".getBytes(StandardCharsets.US_ASCII),
        "test import",
        List.of(entries));
  }

  private static Draft good(Entry... entries) {
    return draft(2027, "https://nsearchives.nseindia.com/content/x.pdf", "NSE/CMTR/99999", entries);
  }

  private ExchangeCalendars.Version run(Draft d) {
    return calendars().importVersion(d, calendars().preview(d).digest(), true, "owner");
  }

  @Test
  void importsAYearForEveryHolderOfTheCalendarAndAfterARestart() {
    assertThat(calendar.covers(2027)).isFalse();
    var v =
        run(
            good(
                holiday(MADE_UP),
                new Entry(
                    SUNDAY,
                    Kind.SPECIAL,
                    "Made-up session",
                    LocalTime.of(18, 0),
                    LocalTime.of(19, 0))));
    assertThat(v.version()).isEqualTo(1);
    assertThat(v.documentSha256()).hasSize(64);
    assertThat(calendar.isTradingDay(MADE_UP)).isFalse();
    assertThat(calendar.isTradingDay(SUNDAY)).isTrue();
    assertThat(calendar.isWithinSession(Instant.parse("2027-10-31T12:45:00Z"))).isTrue(); // 18:15
    assertThat(calendar.isWithinSession(Instant.parse("2027-10-31T06:00:00Z"))).isFalse();

    TradingCalendar restarted = TestCalendars.fixture();
    at(restarted).load();
    assertThat(restarted.isTradingDay(MADE_UP)).isFalse();
    assertThat(restarted.specialHours(SUNDAY)).isPresent();
    assertThat(restarted.holidaysIn(2026)).isEqualTo(TestCalendars.fixture().holidaysIn(2026));
  }

  @Test
  void previewChangesNothing() {
    var p = calendars().preview(good(holiday(MADE_UP)));
    assertThat(p.errors()).isEmpty();
    assertThat(p.changes()).hasSize(1);
    assertThat(p.tradingDaysAfter()).isEqualTo(260); // 261 weekdays in 2027, less one
    assertThat(calendar.covers(2027)).isFalse();
    assertThat(calendars().versions()).isEmpty();
  }

  @Test
  void repeatingAnImportAddsNothing() {
    long first = run(good(holiday(MADE_UP))).id();
    assertThat(run(good(holiday(MADE_UP))).id()).isEqualTo(first);
    assertThat(calendars().versions()).hasSize(1);
  }

  @Test
  void anAmendmentIsANewVersionAndShowsTheDifference() {
    run(good(holiday(MADE_UP)));
    Draft amended =
        good(holiday(MADE_UP), new Entry(SUNDAY, Kind.SPECIAL, "Made-up session", null, null));
    var p = calendars().preview(amended);
    assertThat(p.changes())
        .containsExactly(
            new ExchangeCalendars.Change(SUNDAY, "ADDED", null, "SPECIAL Made-up session"));
    assertThat(p.warnings()).anyMatch(w -> w.contains("no hours"));
    assertThat(run(amended).version()).isEqualTo(2);
    assertThat(calendars().versions()).hasSize(2);
    assertThat(calendar.isTradingDay(SUNDAY)).isTrue();
  }

  @Test
  void aPastDayCannotChange() {
    run(good(holiday(MADE_UP)));
    now = Instant.parse("2027-06-01T06:00:00Z");
    var p = calendars().preview(good(holiday(LocalDate.of(2027, 8, 4))));
    assertThat(p.errors()).anyMatch(e -> e.contains("2027-05-12 is not in the future"));
    assertThatThrownBy(() -> run(good(holiday(LocalDate.of(2027, 8, 4)))))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(calendar.isTradingDay(MADE_UP)).isFalse();
  }

  @Test
  void verifiedHistoryCannotBeImportedOver() {
    var p =
        calendars()
            .preview(
                draft(
                    2025,
                    "https://www.nseindia.com/x",
                    "NSE/CMTR/1234",
                    holiday(LocalDate.of(2025, 5, 14))));
    assertThat(p.errors()).anyMatch(e -> e.contains("verified history"));
  }

  @Test
  void onlyTheOfficialSourceIsAccepted() {
    for (String url :
        List.of(
            "http://www.nseindia.com/x",
            "https://nseindia.com.example.com/x",
            "https://evilnseindia.com/x",
            "https://user@www.nseindia.com/x",
            "https://www.nseindia.com:8443/x",
            "https://example.com/?u=nseindia.com")) {
      assertThat(ExchangeCalendars.official(url)).as(url).isFalse();
    }
    assertThat(ExchangeCalendars.official("https://www.nseindia.com/resources/x")).isTrue();
    var bad = draft(2027, "https://example.com/", "circular 5", holiday(MADE_UP));
    assertThat(calendars().preview(bad).errors()).hasSize(2);
  }

  @Test
  void badRowsAreNamed() {
    var p =
        calendars()
            .preview(
                good(
                    holiday(MADE_UP),
                    holiday(MADE_UP),
                    holiday(LocalDate.of(2026, 5, 13)),
                    new Entry(SUNDAY, Kind.SPECIAL, "x", LocalTime.of(19, 0), LocalTime.of(18, 0)),
                    holiday(LocalDate.of(2027, 5, 15))));
    assertThat(p.errors()).hasSize(3);
    assertThat(p.warnings()).anyMatch(w -> w.contains("weekend"));
  }

  @Test
  void anotherDocumentOrAMissingConfirmationIsRefused() {
    Draft d = good(holiday(MADE_UP));
    String digest = calendars().preview(d).digest();
    assertThatThrownBy(() -> calendars().importVersion(d, digest, false, "owner"))
        .isInstanceOf(IllegalArgumentException.class);
    List<Entry> more = new ArrayList<>(d.entries());
    more.add(holiday(LocalDate.of(2027, 8, 4)));
    assertThatThrownBy(() ->
            calendars().importVersion(good(more.toArray(Entry[]::new)), digest, true, "owner"))
        .isInstanceOf(IllegalStateException.class);
    assertThat(calendar.covers(2027)).isFalse();
  }

  @Test
  void storedVersionsCannotBeChanged() {
    run(good(holiday(MADE_UP)));
    assertThatThrownBy(() -> jdbc.sql("update exchange_calendar_day set name = 'x'").update())
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(() -> jdbc.sql("delete from exchange_calendar_version").update())
        .isInstanceOf(DataAccessException.class);
  }
}
