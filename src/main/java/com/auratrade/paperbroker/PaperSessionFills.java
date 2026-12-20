package com.auratrade.paperbroker;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.LiveMarketTick;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.SessionBarProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.paperbroker.PaperPlanSelection.WatchedPosition;
import com.auratrade.paperbroker.PaperRepository.SessionOrder;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Captures qualifying live trades without blocking the quote stream on database or HTTP work. */
@Component
@ConditionalOnProperty(name = "auratrade.jobs.enabled", havingValue = "true")
final class PaperSessionFills {
  private static final Logger log = LoggerFactory.getLogger(PaperSessionFills.class);

  private final PaperRepository orders;
  private final PaperTradingService paper;
  private final MarketDataProvider provider;
  private final TradingCalendar calendar;
  private final Clock clock;
  private final PaperTestScope scope;
  private final Map<Long, LiveMarketTick> triggers = new ConcurrentHashMap<>();
  private final Map<QuoteKey, Instant> newest = new ConcurrentHashMap<>();
  private volatile Map<QuoteKey, List<SessionOrder>> limitOrders = Map.of();

  private record QuoteKey(long instrumentId, String providerKey) {}

  private record ExitTrigger(long entry, boolean stop) {}

  private final Map<ExitTrigger, LiveMarketTick> exitTriggers = new ConcurrentHashMap<>();
  private final Map<Long, Instant> newestExit = new ConcurrentHashMap<>();
  private volatile Map<Long, List<WatchedPosition>> planPositions = Map.of();

  // Only the scheduled worker accesses these snapshots.
  private final Map<String, Candle> openings = new HashMap<>();
  private Instant retryOpeningAt = Instant.MIN;
  private LocalDate openingDate;

  PaperSessionFills(
      PaperRepository orders,
      PaperTradingService paper,
      MarketDataProvider provider,
      TradingCalendar calendar,
      Clock clock,
      PaperTestScope scope) {
    this.orders = orders;
    this.paper = paper;
    this.provider = provider;
    this.calendar = calendar;
    this.clock = clock;
    this.scope = scope;
  }

  @EventListener
  public void onTick(LiveMarketTick tick) {
    Instant now = clock.instant();
    // OM-27: a tick outside the window, or for a scoped account that is no longer eligible,
    // triggers nothing, whatever state is still held.
    if (!admitted()
        || !PaperTradingService.freshPaperTick(tick, now)
        || !calendar.covers(tick.eventTime().atZone(MarketZones.IST).getYear())
        || !calendar.isWithinSession(tick.eventTime())) {
      return;
    }
    List<WatchedPosition> held = planPositions.get(tick.instrumentId());
    if (held != null) {
      newestExit.compute(tick.instrumentId(), (id, previous) -> captureExit(tick, held, previous));
    }
    QuoteKey quote = new QuoteKey(tick.instrumentId(), tick.providerKey());
    List<SessionOrder> waiting = limitOrders.get(quote);
    if (waiting == null) {
      return;
    }
    newest.compute(
        quote,
        (id, previous) -> {
          if (previous != null && !tick.eventTime().isAfter(previous)) {
            return previous;
          }
          for (SessionOrder order : waiting) {
            if (!tick.eventTime().isAfter(order.approvedAt())) {
              continue;
            }
            int bps = order.buy() ? order.slippageBps() : -order.slippageBps();
            BigDecimal price =
                PaperPlanTriggers.executionPrice(BigDecimal.valueOf(tick.lastPrice()), bps);
            boolean meetsRule =
                order.strategyManaged()
                    ? BigDecimal.valueOf(tick.lastPrice()).compareTo(order.buyTrigger()) >= 0
                        && price.compareTo(order.limit()) <= 0
                    : order.buy()
                        ? price.compareTo(order.limit()) <= 0
                        : price.compareTo(order.limit()) >= 0;
            if (meetsRule) {
              triggers.compute(
                  order.id(),
                  (key, existing) ->
                      existing == null
                              || !existing.providerKey().equals(tick.providerKey())
                              || !PaperTradingService.freshPaperTick(existing, clock.instant())
                          ? tick
                          : existing);
            }
          }
          return tick.eventTime();
        });
  }

  private Instant captureExit(LiveMarketTick tick, List<WatchedPosition> held, Instant previous) {
    if (previous != null && !tick.eventTime().isAfter(previous)) {
      return previous;
    }
    BigDecimal price = BigDecimal.valueOf(tick.lastPrice());
    for (WatchedPosition position : held) {
      if (!position.providerKey().equals(tick.providerKey())) {
        continue;
      }
      boolean stop = price.compareTo(position.stop()) <= 0;
      if (stop
          || (position.target() != null
              && PaperPlanTriggers.executionPrice(price, -position.slippageBps())
                      .compareTo(position.target())
                  >= 0)) {
        exitTriggers.compute(
            new ExitTrigger(position.entryOrderId(), stop),
            (key, existing) ->
                existing != null && PaperTradingService.freshPaperTick(existing, clock.instant())
                    ? existing
                    : tick);
      }
    }
    return tick.eventTime();
  }

  /**
   * Test support: forgets the worker's in-memory state (opening bars, retry timers, watched orders
   * and positions). The worker is a singleton, so one test's retry timer would otherwise hold back
   * another test that runs at the same instant. Production never calls it: each run rebuilds this
   * state from the database.
   */
  void resetSessionState() {
    triggers.clear();
    newest.clear();
    limitOrders = Map.of();
    exitTriggers.clear();
    newestExit.clear();
    planPositions = Map.of();
    openings.clear();
    openingDate = null;
    retryOpeningAt = Instant.MIN;
  }

  @Scheduled(fixedDelayString = "${auratrade.jobs.paper-trading.live-delay-ms:2000}")
  public void fillApproved() {
    Instant now = clock.instant();
    LocalDate today = now.atZone(MarketZones.IST).toLocalDate();
    // OM-27: outside the scope's window (exact instants) the worker makes no provider call and
    // touches no order. Checked here, before the first provider call of the run.
    boolean inScope = scope.containsInstant(now);
    // OM-27: no provider call for a scoped account that lacks the eligibility marker.
    if (inScope && scope.enabled() && !paper.paperTestEligible(scope.accountId())) {
      inScope = false;
    }
    if (!inScope
        || !(provider instanceof SessionBarProvider snapshots)
        || !calendar.covers(today.getYear())
        || !calendar.isWithinSession(now)
        || calendar.isSpecialSession(today)) {
      limitOrders = Map.of();
      triggers.clear();
      newest.clear();
      planPositions = Map.of();
      exitTriggers.clear();
      newestExit.clear();
      return;
    }
    if (!today.equals(openingDate)) {
      openings.clear();
      openingDate = today;
      retryOpeningAt = Instant.MIN;
    }
    // OM-27: only the scoped account's orders are ever watched or filled while the scope is on.
    List<SessionOrder> pending =
        orders.sessionOrders(today, provider.name()).stream()
            .filter(order -> scope.includes(order.accountId()))
            // OM-27: an order approved by the autonomy switch is never filled under the scope; only
            // a
            // human decision made for the test is.
            .filter(order ->
                !scope.enabled() || !PaperTradingService.AUTONOMOUS.equals(order.decidedBy()))
            .toList();
    limitOrders =
        pending.stream()
            .filter(order ->
                order.strategyManaged() ? order.buyTrigger() != null : order.limit() != null)
            .collect(
                Collectors.groupingBy(
                    order -> new QuoteKey(order.instrumentId(), order.providerKey())));
    newest.keySet().retainAll(limitOrders.keySet());
    triggers.keySet().retainAll(pending.stream().map(SessionOrder::id).collect(Collectors.toSet()));
    // OM-27: while the scope is on, plan positions are not watched at all (no strategy exits from
    // this worker); the scoped job handles that account's exits on its own run.
    List<WatchedPosition> positions =
        scope.enabled() ? List.of() : paper.watchedPlanPositions(today);
    planPositions =
        positions.stream().collect(Collectors.groupingBy(WatchedPosition::instrumentId));
    newestExit.keySet().retainAll(planPositions.keySet());
    var activeEntries =
        positions.stream().map(WatchedPosition::entryOrderId).collect(Collectors.toSet());
    exitTriggers.keySet().removeIf(key -> !activeEntries.contains(key.entry()));
    if (!now.isBefore(retryOpeningAt)) {
      retryOpeningAt = now.plusSeconds(15);
      fetchOpenings(
          snapshots,
          today,
          Stream.concat(
              pending.stream().map(SessionOrder::providerKey),
              positions.stream().map(WatchedPosition::providerKey)));
    }
    for (WatchedPosition position : positions) {
      // OM-27: the window and eligibility are checked before each exit, as before each fill.
      if (!admitted()) {
        break;
      }
      fillExits(position, today);
    }
    for (SessionOrder order : pending) {
      // OM-27: the window and eligibility are checked before each fill, not once per run.
      if (!admitted()) {
        break;
      }
      Candle open = openings.get(order.providerKey());
      if (open == null) {
        continue;
      }
      LiveMarketTick tick = triggers.remove(order.id());
      // OM-27: a trigger captured under an earlier key is discarded, never filled under this one.
      if (tick != null && !order.providerKey().equals(tick.providerKey())) {
        tick = null;
      }
      try {
        if (order.strategyManaged()) {
          if (!paper.fillDuringSession(order.id(), today, order.providerKey(), open, null)
              && tick != null) {
            paper.fillDuringSession(order.id(), today, order.providerKey(), open, tick);
          }
        } else if (order.limit() == null || tick != null) {
          paper.fillDuringSession(order.id(), today, order.providerKey(), open, tick);
        }
      } catch (RuntimeException error) {
        log.warn("Could not record paper fill for order {}", order.id(), error);
      }
    }
  }

  private void fillExits(WatchedPosition position, LocalDate date) {
    Candle open = openings.get(position.providerKey());
    if (open == null) {
      return;
    }
    long entry = position.entryOrderId();
    String key = position.providerKey();
    try {
      paper.fillStrategyExits(entry, date, key, open, null);
      Stream.of(
              exitTriggers.remove(new ExitTrigger(entry, true)),
              exitTriggers.remove(new ExitTrigger(entry, false)))
          .filter(java.util.Objects::nonNull)
          .sorted(Comparator.comparing(LiveMarketTick::eventTime))
          .forEach(tick -> paper.fillStrategyExits(entry, date, key, open, tick));
    } catch (RuntimeException error) {
      log.warn("Could not record a strategy paper exit for entry {}", entry, error);
    }
  }

  /**
   * OM-27: the window and, while the scope is on, the account's eligibility marker, checked now.
   * Used before each provider call, after each reply and before each fill, so a revoke that commits
   * during a fetch stops the next call and discards the reply. The marker read is a database read,
   * not a provider call.
   */
  private boolean admitted() {
    if (!scope.containsInstant(clock.instant())) {
      return false;
    }
    return !scope.enabled() || paper.paperTestEligible(scope.accountId());
  }

  private void fetchOpenings(SessionBarProvider snapshots, LocalDate today, Stream<String> keys) {
    List<String> missing = keys.filter(key -> !openings.containsKey(key)).distinct().toList();
    int size = snapshots.maxKeysPerCall();
    for (int from = 0; from < missing.size(); from += size) {
      // OM-27: each batch is a new provider call, so the window and eligibility are checked again.
      if (!admitted()) {
        return;
      }
      try {
        var fetched =
            snapshots.latestSessionBars(
                missing.subList(from, Math.min(from + size, missing.size())));
        // OM-27: a reply that arrives after the window has closed, or after a revoke, is discarded.
        if (!admitted()) {
          return;
        }
        fetched.forEach((key, bar) -> {
          if (bar.tradingDate().equals(today) && bar.open().signum() > 0 && bar.volume() > 0) {
            openings.put(key, bar);
          }
        });
      } catch (RuntimeException error) {
        log.warn("Could not obtain paper opening prices for {}", today, error);
        return;
      }
    }
  }
}
