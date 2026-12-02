package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Scans every active share's raw daily history for splits and bonuses and stores what it finds (ADR
 * 0068). Idempotent: a re-run refreshes unreviewed rows and leaves reviewed rows alone.
 */
public class PriceAdjustmentService {

  private static final Logger log = LoggerFactory.getLogger(PriceAdjustmentService.class);

  /** Full stored history: about 20 years of sessions. */
  static final int HISTORY = 5000;

  static final List<String> SERIES = List.of("EQ", "BE");

  /** Counts per status, plus how many rows a human had already reviewed. */
  public record Result(
      LocalDate asOf,
      String source,
      int shares,
      Map<String, Integer> byStatus,
      int keptReviewed,
      long seconds) {}

  private final CandleSeriesReader rawReader;
  private final PriceAdjustmentRepository adjustments;
  private final MarketDataProvider provider;
  private final Clock clock;

  PriceAdjustmentService(
      CandleSeriesReader rawReader,
      PriceAdjustmentRepository adjustments,
      MarketDataProvider provider,
      Clock clock) {
    if (rawReader.adjusted()) {
      throw new IllegalArgumentException("detection must read raw prices");
    }
    this.rawReader = rawReader;
    this.adjustments = adjustments;
    this.provider = provider;
    this.clock = clock;
  }

  public Result detectAll() {
    long started = System.nanoTime();
    String source = provider.name();
    LocalDate asOf = LocalDate.now(clock.withZone(MarketZones.IST));
    Instant now = clock.instant();
    Map<String, Integer> byStatus = new TreeMap<>();
    AtomicInteger shares = new AtomicInteger();
    AtomicInteger kept = new AtomicInteger();
    rawReader.forEachShare(
        source,
        Interval.DAY,
        asOf,
        HISTORY,
        SERIES,
        series -> {
          shares.incrementAndGet();
          for (SplitDetector.Detection d : SplitDetector.detect(series.candles())) {
            if (adjustments.upsert(series.instrumentId(), source, d, now)) {
              byStatus.merge(d.status().name(), 1, Integer::sum);
            } else {
              kept.incrementAndGet();
            }
          }
        });
    long seconds = (System.nanoTime() - started) / 1_000_000_000L;
    log.info(
        "Split detection on {} shares ({}): {}, {} reviewed rows kept, {} s",
        shares.get(),
        source,
        byStatus,
        kept.get(),
        seconds);
    return new Result(asOf, source, shares.get(), Map.copyOf(byStatus), kept.get(), seconds);
  }
}
