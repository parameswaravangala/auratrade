package com.auratrade.operations;

import com.auratrade.operations.OperationsOverview.Resource;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.search.Search;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Samples a few Micrometer gauges (the same values Spring Actuator serves) every {@link
 * #SAMPLE_SECONDS} seconds and keeps the last hour in memory, for the Operations Center (ADR 0082).
 * Runs on its own daemon thread, independent of the job schedules. Lost on restart.
 */
class ResourceSampler implements AutoCloseable {

  static final int SAMPLE_SECONDS = 30;
  static final int KEEP = 120; // one hour

  private record Spec(String name, String unit, Supplier<Double> value, Supplier<Double> max) {}

  private final List<Spec> specs;
  private final Map<String, Deque<Double>> series = new LinkedHashMap<>();
  private final ScheduledExecutorService timer;

  ResourceSampler(MeterRegistry registry, boolean start) {
    this.specs =
        List.of(
            new Spec(
                "JVM heap used",
                "MB",
                () -> mb(sum(registry, "jvm.memory.used", "heap")),
                () -> mb(sum(registry, "jvm.memory.max", "heap"))),
            new Spec(
                "Process CPU", "%", () -> pct(gauge(registry, "process.cpu.usage")), () -> 100.0),
            new Spec(
                "System CPU", "%", () -> pct(gauge(registry, "system.cpu.usage")), () -> 100.0),
            new Spec(
                "DB connections in use",
                "",
                () -> gauge(registry, "hikaricp.connections.active"),
                () -> gauge(registry, "hikaricp.connections.max")),
            new Spec("Live threads", "", () -> gauge(registry, "jvm.threads.live"), () -> null));
    specs.forEach(s -> series.put(s.name(), new ArrayDeque<>()));
    if (start) {
      timer =
          Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "operations-resource-sampler");
            t.setDaemon(true);
            return t;
          });
      timer.scheduleWithFixedDelay(this::sample, 5, SAMPLE_SECONDS, TimeUnit.SECONDS);
    } else {
      timer = null;
    }
  }

  /** Takes one sample of every resource. */
  synchronized void sample() {
    for (Spec s : specs) {
      Double v = safe(s.value());
      if (v == null) {
        continue;
      }
      Deque<Double> d = series.get(s.name());
      d.addLast(v);
      while (d.size() > KEEP) {
        d.removeFirst();
      }
    }
  }

  /** The current value (read now) and the sampled series of each resource. */
  synchronized List<Resource> resources() {
    List<Resource> out = new ArrayList<>();
    for (Spec s : specs) {
      out.add(
          new Resource(
              s.name(),
              s.unit(),
              safe(s.value()),
              safe(s.max()),
              List.copyOf(series.get(s.name())),
              SAMPLE_SECONDS,
              "Micrometer (Spring Actuator)"));
    }
    return out;
  }

  private static Double safe(Supplier<Double> s) {
    try {
      Double v = s.get();
      return v == null || v.isNaN() || v < 0 ? null : v;
    } catch (RuntimeException e) {
      return null;
    }
  }

  private static Double gauge(MeterRegistry registry, String name) {
    Gauge g = Search.in(registry).name(name).gauge();
    return g == null ? null : g.value();
  }

  private static Double sum(MeterRegistry registry, String name, String area) {
    var gauges = Search.in(registry).name(name).tag("area", area).gauges();
    if (gauges.isEmpty()) {
      return null;
    }
    double total = 0;
    for (Gauge g : gauges) {
      double v = g.value();
      if (v > 0) {
        total += v;
      }
    }
    return total;
  }

  private static Double mb(Double bytes) {
    return bytes == null ? null : Math.round(bytes / (1024 * 1024) * 10) / 10.0;
  }

  private static Double pct(Double fraction) {
    return fraction == null ? null : Math.round(fraction * 1000) / 10.0;
  }

  @Override
  public void close() {
    if (timer != null) {
      timer.shutdownNow();
    }
  }
}
