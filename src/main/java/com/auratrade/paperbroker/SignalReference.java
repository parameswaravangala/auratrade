package com.auratrade.paperbroker;

import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.screener.Screen;
import com.auratrade.screener.ScreenerService;
import com.auratrade.selection.DiscoveryRankingRepository;
import com.auratrade.selection.OpportunityDiscoveryService;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Read-only signal reference for a completed session (OM-27 Friday references). It names what the
 * stored signals said on the signal session, and the next trading session that would execute them.
 *
 * <p>It writes nothing and reads no account. It is built without the paper repository, so it cannot
 * touch an account, order, position, equity or watermark, and it never reports the signal session
 * as processed. A signal is validated only when its discovery run is stored (the end-of-day job
 * completed and ranked that session). Whether anything executes is decided by the paper account's
 * window and grant, not by this reference.
 */
public final class SignalReference {

  /** The discovery top names returned with the reference. */
  public static final int TOP = 10;

  public record Reference(
      String screen,
      LocalDate signalSession,
      LocalDate executionSession,
      List<String> screenShortlist,
      List<String> discoveryTop,
      int discoveryQualified,
      boolean processed,
      String note) {}

  private final ScreenerService screener;
  private final DiscoveryRankingRepository rankings;
  private final TradingCalendar calendar;
  private final String source;

  public SignalReference(
      ScreenerService screener,
      DiscoveryRankingRepository rankings,
      TradingCalendar calendar,
      String source) {
    this.screener = screener;
    this.rankings = rankings;
    this.calendar = calendar;
    this.source = source;
  }

  /**
   * @throws IllegalArgumentException for an unknown screen or a day that is not a trading session
   * @throws IllegalStateException when the calendar does not cover the year or the signal session
   *     has no stored discovery run (not validated)
   */
  public Reference of(String screen, LocalDate signal) {
    if (screen == null || screener.definitions().stream().noneMatch(s -> s.name().equals(screen))) {
      throw new IllegalArgumentException("unknown screen '" + screen + "'");
    }
    if (!calendar.covers(signal.getYear())) {
      throw new IllegalStateException("the calendar does not cover " + signal.getYear());
    }
    if (!calendar.isTradingDay(signal)) {
      throw new IllegalArgumentException(signal + " is not a trading session");
    }
    if (rankings.run(signal, source).isEmpty()) {
      throw new IllegalStateException(
          "no stored discovery run for " + signal + ": the signal session is not validated");
    }
    LocalDate execution = calendar.nextTradingDay(signal);
    List<String> shortlist =
        screener
            .run(screen, Optional.of(signal), ScreenerService.MAX_SHORTLIST)
            .shortlist()
            .stream()
            .map(Screen.Hit::symbol)
            .toList();
    List<String> top =
        rankings
            .qualified(signal, source, OpportunityDiscoveryService.DEFAULT_MIN_SCORE, TOP)
            .stream()
            .map(r -> r.symbol())
            .toList();
    int qualified =
        rankings.countQualified(signal, source, OpportunityDiscoveryService.DEFAULT_MIN_SCORE);
    return new Reference(
        screen,
        signal,
        execution,
        shortlist,
        top,
        qualified,
        false,
        "Reference only: the signal session is not processed, no account or watermark is changed,"
            + " and execution on "
            + execution
            + " depends on the account's window and grant.");
  }
}
