package com.auratrade.intelligence;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

/** No queued writes; a busy stream skips cycles instead of delaying other streams. */
final class RealtimeDeliveryPool implements AutoCloseable {
  private final LongAdder accepted = new LongAdder();
  private final LongAdder skipped = new LongAdder();
  private final LongAdder rejected = new LongAdder();
  private final LongAdder completed = new LongAdder();
  private final LongAdder failed = new LongAdder();

  record Metrics(
      long accepted, long skipped, long rejected, long completed, long failed, int busy) {}

  Metrics metrics() {
    return new Metrics(
        accepted.sum(), skipped.sum(), rejected.sum(), completed.sum(), failed.sum(), busy.size());
  }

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
      skipped.increment();
      return false;
    }
    try {
      workers.execute(() -> {
        try {
          write.run();
          completed.increment();
        } catch (RuntimeException failure) {
          failed.increment();
          throw failure;
        } finally {
          busy.remove(id);
        }
      });
      accepted.increment();
      return true;
    } catch (RejectedExecutionException failure) {
      rejected.increment();
      busy.remove(id);
      return false;
    }
  }

  @Override
  public void close() {
    workers.shutdownNow();
  }
}
