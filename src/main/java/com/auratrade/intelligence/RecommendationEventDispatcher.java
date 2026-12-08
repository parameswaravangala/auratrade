package com.auratrade.intelligence;

import java.util.Objects;

/** Unwired bounded dispatch loop. The sink must deduplicate by recommendation ID and revision. */
final class RecommendationEventDispatcher {
  private final RecommendationOutboxQueue queue;
  private final Sink sink;

  RecommendationEventDispatcher(RecommendationOutboxQueue queue, Sink sink) {
    this.queue = Objects.requireNonNull(queue);
    this.sink = Objects.requireNonNull(sink);
  }

  interface Sink {
    void publish(long recommendationId, int revision);
  }

  record Result(int claimed, int acknowledged, int retried, int leaseLost) {}

  /** Run outside a database transaction. Sink implementations must bound their delivery time. */
  Result dispatch(int limit, int leaseSeconds) {
    if (limit < 1 || limit > 100) {
      throw new IllegalArgumentException("invalid dispatch limit");
    }
    int claimed = 0;
    int acknowledged = 0;
    int retried = 0;
    int leaseLost = 0;
    // Claim one at a time so later events do not wait behind a slow network delivery.
    for (int i = 0; i < limit; i++) {
      var events = queue.claim(1, leaseSeconds);
      if (events.isEmpty()) {
        break;
      }
      var event = events.getFirst();
      claimed++;
      try {
        sink.publish(event.recommendationId(), event.revision());
      } catch (RuntimeException failure) {
        if (queue.retry(event)) {
          retried++;
        } else {
          leaseLost++;
        }
        continue;
      }
      if (queue.acknowledge(event)) {
        acknowledged++;
      } else {
        leaseLost++;
      }
    }
    return new Result(claimed, acknowledged, retried, leaseLost);
  }
}
