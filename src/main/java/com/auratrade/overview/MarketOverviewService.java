package com.auratrade.overview;

import com.auratrade.marketdata.CalendarNotCoveredException;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.overview.MarketOverview.MarketStatus;
import com.auratrade.overview.MarketOverviewCalculator.Settings;
import com.auratrade.platform.time.MarketZones;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The market overview from stored end-of-day candles (ADR 0070). Read-only. */
public class MarketOverviewService {

  private static final Logger log = LoggerFactory.getLogger(MarketOverviewService.class);

  /** Calendar days of index history read: enough for EMA200 and a one-year VIX median. */
  static final int HISTORY_DAYS = 420;

  private final MarketOverviewRepository repository;
  private final TradingCalendar calendar;
  private final Clock clock;
  private final Settings settings;
  private final String source;
  private final List<String> series;

  MarketOverviewService(
      MarketOverviewRepository repository,
      TradingCalendar calendar,
      Clock clock,
      Settings settings,
      String source,
      List<String> series) {
    this.repository = repository;
    this.calendar = calendar;
    this.clock = clock;
    this.settings = settings;
    this.source = source;
    this.series = series;
  }

  /**
   * End-of-day data changes once a day, and the breadth query reads every share's last few months
   * (2 s on a quiet database, over 30 s on a busy one), so a result is reused for this long. After
   * that the previous result is still served while one background refresh runs; only the very first
   * request (before {@link #warmUp()} finishes) waits. The market status is always current.
   */
  static final Duration REUSE_FOR = Duration.ofMinutes(10);

  private final AtomicReference<MarketOverview> last = new AtomicReference<>();
  private final AtomicBoolean refreshing = new AtomicBoolean();

  public MarketOverview overview() {
    Instant now = clock.instant();
    MarketOverview cached = last.get();
    if (cached == null) {
      return refresh();
    }
    if (!now.isBefore(cached.computedAt().plus(REUSE_FOR))) {
      refreshInBackground();
    }
    return withStatus(cached, status(now));
  }

  /** Computes the overview once in the background, for example at startup. */
  public void warmUp() {
    refreshInBackground();
  }

  private void refreshInBackground() {
    if (refreshing.compareAndSet(false, true)) {
      Thread.ofVirtual()
          .name("market-overview-refresh")
          .start(() -> {
            try {
              refresh();
            } catch (RuntimeException e) {
              log.warn("Market overview refresh failed: {}", e.getMessage());
            } finally {
              refreshing.set(false);
            }
          });
    }
  }

  private MarketOverview refresh() {
    MarketOverview fresh = compute(clock.instant());
    last.set(fresh);
    return fresh;
  }

  private static MarketOverview withStatus(MarketOverview o, MarketStatus status) {
    return new MarketOverview(
        o.session(),
        status,
        o.computedAt(),
        o.source(),
        o.indices(),
        o.volatility(),
        o.breadth(),
        o.sectors(),
        o.regime(),
        o.story(),
        o.caveats());
  }

  private MarketOverview compute(Instant now) {
    LocalDate today = now.atZone(MarketZones.IST).toLocalDate();
    Set<String> symbols = new LinkedHashSet<>();
    symbols.add(settings.regimeIndex());
    symbols.addAll(settings.keyIndices());
    if (settings.volatilityIndex() != null) symbols.add(settings.volatilityIndex());
    settings.sectors().forEach(s -> symbols.add(s.symbol()));

    var bars = repository.indexBars(List.copyOf(symbols), source, today.minusDays(HISTORY_DAYS));
    var regimeBars = bars.get(settings.regimeIndex());
    var breadth =
        regimeBars == null || regimeBars.isEmpty()
            ? null
            : repository.breadth(
                regimeBars.get(regimeBars.size() - 1).tradingDate(), source, series);
    return MarketOverviewCalculator.compute(settings, bars, breadth, status(now), now, source);
  }

  MarketStatus status(Instant now) {
    ZonedDateTime ist = now.atZone(MarketZones.IST);
    try {
      if (!calendar.isTradingDay(ist.toLocalDate())) return MarketStatus.NON_TRADING_DAY;
    } catch (CalendarNotCoveredException e) {
      return MarketStatus.UNKNOWN;
    }
    if (ist.toLocalTime().isBefore(TradingCalendar.SESSION_OPEN)) return MarketStatus.PRE_OPEN;
    return ist.toLocalTime().isBefore(TradingCalendar.SESSION_CLOSE)
        ? MarketStatus.OPEN
        : MarketStatus.CLOSED;
  }
}
