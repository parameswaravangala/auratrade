package com.auratrade.intelligence;

import com.auratrade.platform.security.CurrentUser;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Bounded session-scoped stream registry. No private event payloads are dispatched yet. */
@Component
@ConditionalOnProperty(name = "auratrade.realtime.enabled", havingValue = "true")
final class RealtimeConnectionRegistry {
  private static final int MAX_CONNECTIONS = 32;
  private static final int MAX_PER_USER = 4;
  private static final long TIMEOUT_MS = 60_000L;

  private final Map<UUID, Connection> connections = new HashMap<>();
  private final RealtimeInstrumentSubscriptions subscriptions =
      new RealtimeInstrumentSubscriptions();

  private record Connection(long userId, SseEmitter emitter) {}

  SseEmitter open() {
    long userId = CurrentUser.require().id();
    UUID id = UUID.randomUUID();
    SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
    synchronized (this) {
      long count = connections.values().stream().filter(c -> c.userId() == userId).count();
      if (connections.size() >= MAX_CONNECTIONS || count >= MAX_PER_USER) {
        throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "stream limit reached");
      }
      subscriptions.open(id, userId);
      connections.put(id, new Connection(userId, emitter));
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

  synchronized int size() {
    return connections.size();
  }
}
