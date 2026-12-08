package com.auratrade.intelligence;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** No queued writes; a busy stream skips cycles instead of delaying other streams. */
final class RealtimeDeliveryPool implements AutoCloseable {
  private final Set<UUID> busy = ConcurrentHashMap.newKeySet();
  private final ThreadPoolExecutor workers =
      new ThreadPoolExecutor(
          0,
          32,
          30,
          TimeUnit.SECONDS,
          new SynchronousQueue<>(),
          Thread.ofPlatform().daemon().name("realtime-delivery-", 0).factory());

  boolean submit(UUID id, Runnable write) {
    if (!busy.add(id)) {
      return false;
    }
    try {
      workers.execute(
          () -> {
            try {
              write.run();
            } finally {
              busy.remove(id);
            }
          });
      return true;
    } catch (RejectedExecutionException rejected) {
      busy.remove(id);
      return false;
    }
  }

  @Override
  public void close() {
    workers.shutdownNow();
  }
}
