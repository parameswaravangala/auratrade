package com.auratrade.intelligence;

import com.auratrade.paperbroker.AccountAccess;
import com.auratrade.paperbroker.PaperLiveValuationService;
import com.auratrade.platform.security.AppUserRepository;
import com.auratrade.platform.security.CurrentUser;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Bounded session-scoped stream registry. Private account subscriptions are explicitly authorized.
 */
@Component
@ConditionalOnProperty(name = "auratrade.realtime.enabled", havingValue = "true")
final class RealtimeConnectionRegistry {
  private static final int MAX_CONNECTIONS = 32;
  private static final int MAX_PER_USER = 4;
  private static final long TIMEOUT_MS = 60_000L;

  private final Map<UUID, Connection> connections = new HashMap<>();
  private final Map<UUID, Set<Long>> accounts = new HashMap<>();
  private final RealtimeInstrumentSubscriptions subscriptions =
      new RealtimeInstrumentSubscriptions();

  private record Connection(long userId, HttpSession session, SseEmitter emitter) {}

  record Target(UUID id, long userId, Set<Long> instruments) {}

  SseEmitter open(HttpSession session) {
    if (session == null) {
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }
    long userId = CurrentUser.require().id();
    UUID id = UUID.randomUUID();
    SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
    synchronized (this) {
      long count = connections.values().stream().filter(c -> c.userId() == userId).count();
      if (connections.size() >= MAX_CONNECTIONS || count >= MAX_PER_USER) {
        throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "stream limit reached");
      }
      subscriptions.open(id, userId);
      connections.put(id, new Connection(userId, session, emitter));
    }
    emitter.onCompletion(() -> remove(id));
    emitter.onTimeout(() -> {
      remove(id);
      emitter.complete();
    });
    emitter.onError(failure -> remove(id));
    try {
      emitter.send(
          SseEmitter.event().name("connection.ready").data(Map.of("connectionId", id.toString())));
      emitter.send(SseEmitter.event().name("snapshot.required").data("{}"));
    } catch (IOException | RuntimeException failure) {
      remove(id);
      emitter.completeWithError(failure);
    }
    return emitter;
  }

  private synchronized void remove(UUID id) {
    accounts.remove(id);
    Connection connection = connections.remove(id);
    if (connection != null) {
      subscriptions.close(id, connection.userId());
    }
  }

  synchronized void replace(UUID id, long userId, Set<Long> instruments) {
    subscriptions.replace(id, userId, instruments);
  }

  synchronized Set<Long> instruments(UUID id, long userId) {
    return subscriptions.instruments(id, userId);
  }

  synchronized void replaceAccounts(UUID id, long userId, Set<Long> ids) {
    subscriptions.instruments(id, userId);
    if (ids == null || ids.size() > 4 || ids.stream().anyMatch(a -> a == null || a <= 0)) {
      throw new IllegalArgumentException("invalid account subscriptions");
    }
    accounts.put(id, Set.copyOf(ids));
  }

  synchronized Set<Long> accounts(Target target) {
    Connection connection = connections.get(target.id());
    if (connection == null || connection.userId() != target.userId()) {
      return Set.of();
    }
    return accounts.getOrDefault(target.id(), Set.of());
  }

  boolean sendValuation(
      Target target,
      AppUserRepository users,
      AccountAccess access,
      PaperLiveValuationService valuation,
      long accountId) {
    if (!accounts(target).contains(accountId)) {
      return false;
    }
    var actor = users.find(target.userId()).filter(u -> u.active() && !u.mustChangePassword());
    if (actor.isEmpty() || !access.allowedFor(accountId, target.userId(), actor.get().role())) {
      return false;
    }
    var payload = valuation.value(accountId);
    // Re-read access after calculation; do not send a snapshot for a revoked holder.
    actor = users.find(target.userId()).filter(u -> u.active() && !u.mustChangePassword());
    if (actor.isEmpty()
        || !accounts(target).contains(accountId)
        || !access.allowedFor(accountId, target.userId(), actor.get().role())) {
      return false;
    }
    return send(
        target, users, SseEmitter.event().name("portfolio.valuation.updated").data(payload));
  }

  synchronized List<Target> targets() {
    return connections.entrySet().stream()
        .map(e ->
            new Target(
                e.getKey(),
                e.getValue().userId(),
                subscriptions.instruments(e.getKey(), e.getValue().userId())))
        .toList();
  }

  boolean send(Target target, AppUserRepository users, SseEmitter.SseEventBuilder event) {
    Connection connection;
    synchronized (this) {
      connection = connections.get(target.id());
      if (connection == null
          || connection.userId() != target.userId()
          || !subscriptions
              .instruments(target.id(), target.userId())
              .equals(target.instruments())) {
        return false;
      }
    }
    try {
      // Accessing an invalidated servlet session throws; never send after a failed check.
      connection.session().getCreationTime();
      if (users
          .find(target.userId())
          .filter(user -> user.active() && !user.mustChangePassword())
          .isEmpty()) {
        remove(target.id());
        connection.emitter().complete();
        return false;
      }
      connection.emitter().send(event);
      return true;
    } catch (IOException | RuntimeException failure) {
      remove(target.id());
      connection.emitter().completeWithError(failure);
      return false;
    }
  }

  synchronized int size() {
    return connections.size();
  }
}
