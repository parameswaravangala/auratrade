package com.auratrade.intelligence;

import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.paperbroker.AccountAccess;
import com.auratrade.paperbroker.PaperLiveValuationService;
import com.auratrade.platform.security.AppUserRepository;
import java.time.Clock;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** One bounded cache read per cycle. Explicitly invoked; no scheduler or trading side effects. */
final class RealtimePriceBroadcaster {
  private final RealtimeConnectionRegistry connections;
  private final RealtimeQuoteSnapshot quotes;
  private final AppUserRepository users;
  private final RealtimeDeliveryPool delivery;
  private final AccountAccess access;
  private final PaperLiveValuationService valuation;
  private final Map<UUID, Long> lastValuations = new ConcurrentHashMap<>();
  private final Map<UUID, Map<Long, RealtimeQuoteSnapshot.Price>> previous = new HashMap<>();
  private final Map<UUID, Long> recommendationVersions = new ConcurrentHashMap<>();

  RealtimePriceBroadcaster(
      RealtimeConnectionRegistry connections,
      LiveQuoteCache cache,
      Clock clock,
      AppUserRepository users,
      RealtimeDeliveryPool delivery) {
    this(connections, cache, clock, users, delivery, null, null);
  }

  RealtimePriceBroadcaster(
      RealtimeConnectionRegistry connections,
      LiveQuoteCache cache,
      Clock clock,
      AppUserRepository users,
      RealtimeDeliveryPool delivery,
      AccountAccess access,
      PaperLiveValuationService valuation) {
    this.connections = connections;
    this.quotes = new RealtimeQuoteSnapshot(cache, clock);
    this.users = users;
    this.delivery = delivery;
    this.access = access;
    this.valuation = valuation;
  }

  synchronized void broadcast() {
    broadcast(-1L);
  }

  synchronized void broadcast(long recommendationVersion) {
    broadcast(recommendationVersion, List.of());
  }

  synchronized void broadcast(
      long recommendationVersion, List<RecommendationActivityController.Activity> activity) {
    var targets = connections.targets();
    Set<Long> union = new HashSet<>();
    Set<UUID> active = new HashSet<>();
    for (var target : targets) {
      union.addAll(target.instruments());
      active.add(target.id());
    }
    previous.keySet().retainAll(active);
    recommendationVersions.keySet().retainAll(active);
    lastValuations.keySet().retainAll(active);
    Map<Long, RealtimeQuoteSnapshot.Price> current =
        quotes.read(union).stream()
            .collect(
                Collectors.toMap(RealtimeQuoteSnapshot.Price::instrumentId, Function.identity()));
    for (var target : targets) {
      var old = previous.getOrDefault(target.id(), Map.of());
      Map<Long, RealtimeQuoteSnapshot.Price> next = new HashMap<>();
      for (long id : target.instruments()) {
        var price = current.get(id);
        if (price != null && price.lastPrice() != null) {
          next.put(id, price);
        }
      }
      List<RealtimeQuoteSnapshot.Price> changed =
          next.values().stream().filter(p -> !p.equals(old.get(p.instrumentId()))).toList();
      boolean lost = old.keySet().stream().anyMatch(id -> !next.containsKey(id));
      boolean accepted =
          delivery.submit(
              target.id(),
              () -> {
                if (valuation != null && access != null) {
                  long now = System.nanoTime();
                  Long last = lastValuations.get(target.id());
                  if (last == null || now - last >= 2_000_000_000L) {
                    lastValuations.put(target.id(), now);
                    for (long accountId : connections.accounts(target)) {
                      connections.sendValuation(target, users, access, valuation, accountId);
                    }
                  }
                }
                if (recommendationVersion >= 0
                    && recommendationVersions.getOrDefault(target.id(), -1L)
                        != recommendationVersion
                    && connections.send(
                        target,
                        users,
                        SseEmitter.event().name("recommendations.changed").data(activity))) {
                  recommendationVersions.put(target.id(), recommendationVersion);
                }
                if (lost) {
                  connections.send(
                      target, users, SseEmitter.event().name("snapshot.required").data("{}"));
                }
                if (!changed.isEmpty()) {
                  connections.send(
                      target,
                      users,
                      SseEmitter.event().name("market.quotes.updated").data(changed));
                } else if (!lost) {
                  connections.send(target, users, SseEmitter.event().comment("heartbeat"));
                }
              });
      if (accepted) {
        previous.put(target.id(), Map.copyOf(next));
      }
    }
  }
}
