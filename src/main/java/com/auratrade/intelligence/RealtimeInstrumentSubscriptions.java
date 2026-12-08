package com.auratrade.intelligence;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** In-memory UI interest only; independent of server-side trading and provider subscriptions. */
final class RealtimeInstrumentSubscriptions {
  private static final int MAX_CONNECTIONS = 32;
  private static final int MAX_INSTRUMENTS = 500;
  private final Map<UUID, Subscription> subscriptions = new HashMap<>();

  private record Subscription(long userId, Set<Long> instruments) {}

  synchronized void open(UUID connectionId, long userId) {
    if (connectionId == null || userId <= 0 || subscriptions.size() >= MAX_CONNECTIONS) {
      throw new IllegalArgumentException("invalid connection or capacity exceeded");
    }
    if (subscriptions.putIfAbsent(connectionId, new Subscription(userId, Set.of())) != null) {
      throw new IllegalArgumentException("connection already registered");
    }
  }

  /** Replace the complete union for one connection. The caller must validate instrument access. */
  synchronized void replace(UUID connectionId, long userId, Set<Long> instruments) {
    requireOwner(connectionId, userId);
    if (instruments == null || instruments.size() > MAX_INSTRUMENTS) {
      throw new IllegalArgumentException("invalid instrument subscription count");
    }
    for (Long instrument : instruments) {
      if (instrument == null || instrument <= 0) {
        throw new IllegalArgumentException("invalid instrument identity");
      }
    }
    subscriptions.put(connectionId, new Subscription(userId, Set.copyOf(instruments)));
  }

  synchronized Set<Long> instruments(UUID connectionId, long userId) {
    return requireOwner(connectionId, userId).instruments();
  }

  synchronized Set<Long> aggregate() {
    Set<Long> result = new HashSet<>();
    for (Subscription subscription : subscriptions.values()) {
      result.addAll(subscription.instruments());
    }
    return Set.copyOf(result);
  }

  synchronized void close(UUID connectionId, long userId) {
    requireOwner(connectionId, userId);
    subscriptions.remove(connectionId);
  }

  private Subscription requireOwner(UUID connectionId, long userId) {
    Subscription subscription = subscriptions.get(connectionId);
    if (subscription == null || subscription.userId() != userId) {
      throw new IllegalArgumentException("unknown connection");
    }
    return subscription;
  }
}
