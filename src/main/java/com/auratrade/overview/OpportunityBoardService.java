package com.auratrade.overview;

import com.auratrade.marketdata.CalendarNotCoveredException;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.selection.OpportunityDiscoveryService.Run;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The opportunity board (ADR 0072): today's discovery run, the previous session's run for rank
 * changes, and stored closes for the cards. Read-only; nothing here places or proposes orders.
 */
public class OpportunityBoardService {

  /** Two full discovery runs take 10 to 40 s, and the inputs change once a day. */
  static final Duration REUSE_FOR = Duration.ofMinutes(10);

  /** Runs discovery for a session (latest when empty) and returns every qualifying share. */
  @FunctionalInterface
  interface Discovery {
    Run run(Optional<LocalDate> session);
  }

  /** The last {@code lookback} daily candles per share symbol up to {@code asOf}, oldest first. */
  @FunctionalInterface
  interface Closes {
    Map<String, List<Candle>> read(List<String> symbols, LocalDate asOf, int lookback);
  }

  private final Discovery discovery;
  private final Closes closes;
  private final TradingCalendar calendar;
  private final Clock clock;
  private final TagEvidence evidence;
  private final RefreshingCache<OpportunityBoard> cache;

  OpportunityBoardService(
      Discovery discovery,
      Closes closes,
      TradingCalendar calendar,
      Clock clock,
      TagEvidence evidence) {
    this.discovery = discovery;
    this.closes = closes;
    this.calendar = calendar;
    this.clock = clock;
    this.evidence = evidence;
    this.cache =
        new RefreshingCache<>(
            "opportunity-board", clock, REUSE_FOR, this::compute, OpportunityBoard::computedAt);
  }

  public OpportunityBoard board() {
    return cache.get();
  }

  /** The board if one is cached; never waits for discovery. */
  public java.util.Optional<OpportunityBoard> cached() {
    return cache.peek();
  }

  public void warmUp() {
    cache.warmUp();
  }

  OpportunityBoard compute() {
    Run today = discovery.run(Optional.empty());
    List<String> notes = new ArrayList<>();
    Optional<Run> previous = Optional.empty();
    LocalDate previousSession = null;
    try {
      previousSession = calendar.previousTradingDay(today.asOf());
      previous = Optional.of(discovery.run(Optional.of(previousSession)));
    } catch (CalendarNotCoveredException e) {
      notes.add("Rank change unavailable: " + e.getMessage());
    } catch (IllegalStateException e) {
      notes.add("Rank change unavailable: " + e.getMessage());
    }
    if (previous.isPresent() && previous.get().evaluated() == 0) {
      notes.add("Rank change unavailable: no shares could be scored for " + previousSession);
      previous = Optional.empty();
    }
    var picked = OpportunityBoardCalculator.select(today);
    var bars =
        closes.read(
            picked.stream().map(r -> r.result().symbol()).toList(),
            today.asOf(),
            OpportunityBoardCalculator.SPARK);
    return OpportunityBoardCalculator.assemble(
        today, previous, previousSession, picked, bars, evidence, clock.instant(), notes);
  }
}
