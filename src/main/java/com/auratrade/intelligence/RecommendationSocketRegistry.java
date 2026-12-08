package com.auratrade.intelligence;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

/** Bounded local connection registry. Clients must reload their REST snapshot on reconnect. */
final class RecommendationSocketRegistry implements RecommendationEventDispatcher.Sink {
  private static final int MAX_CONNECTIONS = 32;
  private final Map<String, Connection> connections = new HashMap<>();
  private final Clock clock;

  RecommendationSocketRegistry(Clock clock) {
    this.clock = clock;
  }

  private record Connection(WebSocketSession session, Instant expiresAt) {}

  synchronized boolean register(WebSocketSession session) {
    if (session.getPrincipal() == null || connections.size() >= MAX_CONNECTIONS) {
      return false;
    }
    var bounded = new ConcurrentWebSocketSessionDecorator(session, 5000, 65536);
    connections.put(session.getId(), new Connection(bounded, clock.instant().plusSeconds(60)));
    return true;
  }

  synchronized void remove(String id) {
    connections.remove(id);
  }

  private synchronized List<Connection> snapshot() {
    return List.copyOf(connections.values());
  }

  /** Send only a research-state invalidation hint, never account or trade-plan contents. */
  @Override
  public void publish(long recommendationId, int revision) {
    for (Connection connection : snapshot()) {
      WebSocketSession session = connection.session();
      if (!session.isOpen() || !clock.instant().isBefore(connection.expiresAt())) {
        disconnect(session);
        continue;
      }
      try {
        session.sendMessage(new TextMessage("{\"type\":\"snapshot.required\",\"schemaVersion\":1}"));
      } catch (IOException | RuntimeException failure) {
        disconnect(session);
      }
    }
  }

  private void disconnect(WebSocketSession session) {
    remove(session.getId());
    try {
      session.close(CloseStatus.NORMAL);
    } catch (IOException ignored) {
      // The local registry no longer retains the failed connection.
    }
  }
}
