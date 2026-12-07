package com.auratrade.paperbroker;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.LiveMarketTick;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.SessionBarProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.paperbroker.PaperRepository.SessionOrder;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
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
  private final Map<Long, LiveMarketTick> triggers = new ConcurrentHashMap<>();
  private final Map<Long, Instant> newest = new ConcurrentHashMap<>();
  private volatile Map<Long, List<SessionOrder>> limitOrders = Map.of();

  // Only the scheduled worker accesses these snapshots.
  private final Map<String, Candle> openings = new HashMap<>();
  private Instant retryOpeningAt = Instant.MIN;
  private LocalDate openingDate;

  PaperSessionFills(
      PaperRepository orders,
      PaperTradingService paper,
      MarketDataProvider provider,
      TradingCalendar calendar,
      Clock clock) {
    this.orders = orders;
    this.paper = paper;
    this.provider = provider;
    this.calendar = calendar;
    this.clock = clock;
  }

  @EventListener
  public void onTick(LiveMarketTick tick) {
    List<SessionOrder> waiting = limitOrders.get(tick.instrumentId());
    if (waiting == null || !PaperTradingService.freshPaperTick(tick, clock.instant())) {
      return;
    }
    newest.compute(
        tick.instrumentId(),
        (id, previous) -> {
          if (previous != null && !tick.eventTime().isAfter(previous)) {
            return previous;
          }
          for (SessionOrder order : waiting) {
            if (!order.providerKey().equals(tick.providerKey())
                || !tick.eventTime().isAfter(order.approvedAt())) {
              continue;
            }
            int bps = order.buy() ? order.slippageBps() : -order.slippageBps();
            BigDecimal price =
                BigDecimal.valueOf(tick.lastPrice())
                    .multiply(BigDecimal.ONE.add(BigDecimal.valueOf(bps).movePointLeft(4)))
                    .setScale(4, RoundingMode.HALF_UP);
            if (order.buy()
                ? price.compareTo(order.limit()) <= 0
                : price.compareTo(order.limit()) >= 0) {
              triggers.compute(
                  order.id(),
                  (key, existing) ->
                      existing == null
                              || !PaperTradingService.freshPaperTick(existing, clock.instant())
                          ? tick
                          : existing);
            }
          }
          return tick.eventTime();
        });
  }

  @Scheduled(fixedDelayString = "${auratrade.jobs.paper-trading.live-delay-ms:2000}")
  public void fillApproved() {
    Instant now = clock.instant();
    LocalDate today = now.atZone(MarketZones.IST).toLocalDate();
    if (!(provider instanceof SessionBarProvider snapshots)
        || !calendar.covers(today.getYear())
        || !calendar.isWithinSession(now)
        || calendar.isSpecialSession(today)) {
      limitOrders = Map.of();
      triggers.clear();
      newest.clear();
      return;
    }
    if (!today.equals(openingDate)) {
      openings.clear();
      openingDate = today;
      retryOpeningAt = Instant.MIN;
    }
    List<SessionOrder> pending = orders.sessionOrders(today, provider.name());
    limitOrders =
        pending.stream()
            .filter(order -> order.limit() != null)
            .collect(Collectors.groupingBy(SessionOrder::instrumentId));
    newest.keySet().retainAll(limitOrders.keySet());
    triggers.keySet().retainAll(pending.stream().map(SessionOrder::id).collect(Collectors.toSet()));
    if (!now.isBefore(retryOpeningAt)) {
      retryOpeningAt = now.plusSeconds(15);
      fetchOpenings(snapshots, today, pending);
    }
    for (SessionOrder order : pending) {
      Candle open = openings.get(order.providerKey());
      if (open == null) {
        continue;
      }
      LiveMarketTick tick = order.limit() == null ? null : triggers.remove(order.id());
      if (order.limit() == null || tick != null) {
        try {
          paper.fillDuringSession(order.id(), today, open, tick);
        } catch (RuntimeException error) {
          log.warn("Could not record paper fill for order {}", order.id(), error);
        }
      }
    }
  }

  private void fetchOpenings(
      SessionBarProvider snapshots, LocalDate today, List<SessionOrder> pending) {
    List<String> missing =
        pending.stream()
            .map(SessionOrder::providerKey)
            .filter(key -> !openings.containsKey(key))
            .distinct()
            .toList();
    int size = snapshots.maxKeysPerCall();
    for (int from = 0; from < missing.size(); from += size) {
      try {
        snapshots
            .latestSessionBars(missing.subList(from, Math.min(from + size, missing.size())))
            .forEach((key, bar) -> {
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
