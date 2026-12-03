package com.auratrade.watchlist;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.Candle;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class WatchlistViewTest {

  private static final LocalDate D1 = LocalDate.parse("2026-12-01");
  private static final LocalDate D2 = LocalDate.parse("2026-12-02");
  private static final LocalDate D3 = LocalDate.parse("2026-12-03");

  private static Candle bar(LocalDate d, String close) {
    BigDecimal c = new BigDecimal(close);
    return Candle.daily(d, c, c, c, c, 1000);
  }

  private static WatchlistRepository.Item item(LocalDate addedSession) {
    return new WatchlistRepository.Item(
        7L,
        "ACME",
        Instant.parse("2026-12-01T12:00:00Z"),
        "OWNER",
        "RADAR",
        addedSession,
        new BigDecimal("100.0000"),
        new BigDecimal("72.50"),
        List.of("pullback-continuation"),
        null);
  }

  @Test
  void sinceAddedAndDayChangeComeFromTheSameAdjustedSeries() {
    WatchlistView.Row row =
        WatchlistView.row(
            item(D1),
            "ACME LTD",
            List.of(bar(D1, "100"), bar(D2, "104"), bar(D3, "110")),
            WatchlistView.Radar.NONE,
            WatchlistView.Live.UNAVAILABLE);

    assertThat(row.lastSession()).isEqualTo(D3);
    assertThat(row.sinceAddedPct()).isEqualByComparingTo("10.00");
    assertThat(row.dayChangePct()).isEqualByComparingTo("5.77");
    assertThat(row.liveChangePct()).isNull();
  }

  @Test
  void aSplitAfterAddingIsNotALoss() {
    // Stored added_close was 100 before a 1:2 split; the adjusted series shows 50 for that day.
    WatchlistView.Row row =
        WatchlistView.row(
            item(D1),
            "ACME LTD",
            List.of(bar(D1, "50"), bar(D2, "51")),
            WatchlistView.Radar.NONE,
            WatchlistView.Live.UNAVAILABLE);

    assertThat(row.sinceAddedPct()).isEqualByComparingTo("2.00");
  }

  @Test
  void liveChangeOnlyFromAFreshQuote() {
    List<Candle> bars = List.of(bar(D1, "100"), bar(D2, "100"));
    WatchlistView.Row live =
        WatchlistView.row(
            item(D1),
            "ACME LTD",
            bars,
            WatchlistView.Radar.NONE,
            new WatchlistView.Live(new BigDecimal("103"), "LIVE", Instant.now()));
    WatchlistView.Row stale =
        WatchlistView.row(
            item(D1),
            "ACME LTD",
            bars,
            WatchlistView.Radar.NONE,
            new WatchlistView.Live(new BigDecimal("103"), "STALE", Instant.now()));

    assertThat(live.liveChangePct()).isEqualByComparingTo("3.00");
    assertThat(stale.liveChangePct()).isNull();
  }

  @Test
  void noBarsMeansNothingComputedRatherThanZero() {
    WatchlistView.Row row =
        WatchlistView.row(
            item(null), null, List.of(), WatchlistView.Radar.NONE, WatchlistView.Live.UNAVAILABLE);

    assertThat(row.lastClose()).isNull();
    assertThat(row.sinceAddedPct()).isNull();
    assertThat(row.dayChangePct()).isNull();
  }
}
