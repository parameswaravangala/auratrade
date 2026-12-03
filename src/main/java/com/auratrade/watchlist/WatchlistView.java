package com.auratrade.watchlist;

import com.auratrade.marketdata.Candle;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Pure arithmetic for one watchlist row: no I/O, so it is unit tested directly. */
public final class WatchlistView {

  private WatchlistView() {}

  /** The radar's view of a share in its latest stored session; null fields when not scored. */
  public record Radar(
      LocalDate session, BigDecimal score, List<String> tags, Integer rank, boolean onRadar) {
    public static final Radar NONE = new Radar(null, null, List.of(), null, false);
  }

  /** A live quote as the feed reported it: LIVE, STALE or UNAVAILABLE. */
  public record Live(BigDecimal price, String freshness, Instant at) {
    public static final Live UNAVAILABLE = new Live(null, "UNAVAILABLE", null);
  }

  public record Row(
      long instrumentId,
      String symbol,
      String name,
      Instant addedAt,
      String addedBy,
      String addedFrom,
      String note,
      LocalDate addedSession,
      BigDecimal addedClose,
      BigDecimal scoreAtAdd,
      List<String> tagsAtAdd,
      LocalDate lastSession,
      BigDecimal lastClose,
      BigDecimal dayChangePct,
      BigDecimal sinceAddedPct,
      Radar radar,
      Live live,
      BigDecimal liveChangePct) {}

  /**
   * One row. {@code bars} are the share's daily bars, oldest first, adjusted for splits and bonuses
   * up to the latest session; "since added" uses the bar of the session the share was added in,
   * from the same adjusted series, so a later split does not show as a loss.
   */
  public static Row row(
      WatchlistRepository.Item item, String name, List<Candle> bars, Radar radar, Live live) {
    Candle last = bars.isEmpty() ? null : bars.get(bars.size() - 1);
    Candle previous = bars.size() < 2 ? null : bars.get(bars.size() - 2);
    Candle atAdd =
        item.addedSession() == null
            ? null
            : bars.stream()
                .filter(c -> item.addedSession().equals(date(c)))
                .findFirst()
                .orElse(null);
    BigDecimal lastClose = last == null ? null : last.close();
    BigDecimal livePrice = "LIVE".equals(live.freshness()) ? live.price() : null;
    return new Row(
        item.instrumentId(),
        item.symbol(),
        name,
        item.addedAt(),
        item.addedBy(),
        item.addedFrom(),
        item.note(),
        item.addedSession(),
        item.addedClose(),
        item.scoreAtAdd(),
        item.tagsAtAdd(),
        last == null ? null : date(last),
        lastClose,
        previous == null ? null : changePct(previous.close(), lastClose),
        atAdd == null ? null : changePct(atAdd.close(), lastClose),
        radar,
        live,
        livePrice == null ? null : changePct(lastClose, livePrice));
  }

  /** Percent change from {@code from} to {@code to}, two decimals; null when undefined. */
  static BigDecimal changePct(BigDecimal from, BigDecimal to) {
    if (from == null || to == null || from.signum() <= 0) {
      return null;
    }
    return to.subtract(from)
        .multiply(BigDecimal.valueOf(100))
        .divide(from, 2, RoundingMode.HALF_UP);
  }

  static LocalDate date(Candle c) {
    return c.ts().atZone(MarketZones.IST).toLocalDate();
  }
}
