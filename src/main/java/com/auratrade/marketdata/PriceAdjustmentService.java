package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps stored daily history consistent across splits and bonuses (ADR 0068).
 *
 * <p>The provider serves history adjusted for splits and bonuses as of the day it is asked, but the
 * EOD job only appends new sessions, so bars stored before an event stay at the old scale and show
 * a deep gap. For every deep opening gap in our stored (raw) history this service asks the provider
 * once for the session before the gap. If the provider's close differs from ours, the provider has
 * adjusted it, and the share's whole stored range is re-synced from the provider. Gaps the provider
 * still shows are classified by {@link SplitDetector}; only ACTIVE factors are applied by readers.
 * Idempotent: reviewed rows are kept, and a gap is checked with the provider only once.
 */
public class PriceAdjustmentService {

  private static final Logger log = LoggerFactory.getLogger(PriceAdjustmentService.class);
  private static final MathContext MC = MathContext.DECIMAL64;
  private static final String EXCHANGE = "NSE";

  /** Full stored history: about 20 years of sessions. */
  static final int HISTORY = 5000;

  static final List<String> SERIES = List.of("EQ", "BE");

  /** A provider close this far from ours means the provider has re-scaled the history. */
  static final BigDecimal RESCALED = new BigDecimal("0.02");

  /**
   * @param providerChecks gaps compared with the provider's history this run
   * @param resynced shares whose stored history was replaced by the provider's
   * @param resyncFailed shares whose re-sync was refused (validation errors) or failed
   * @param checksLeft gaps still to compare, left for the next run
   */
  public record Result(
      LocalDate asOf,
      String source,
      int shares,
      Map<String, Integer> byStatus,
      int providerChecks,
      List<String> resynced,
      List<String> resyncFailed,
      int checksLeft,
      int keptReviewed,
      String stoppedBecause,
      long seconds) {}

  private record Share(long id, String symbol, LocalDate first, LocalDate last) {}

  private final CandleSeriesReader rawReader;
  private final PriceAdjustmentRepository adjustments;
  private final CandleRepository candles;
  private final CandleIngestionService ingestion;
  private final MarketDataProvider provider;
  private final Clock clock;
  private final int maxProviderChecks;

  PriceAdjustmentService(
      CandleSeriesReader rawReader,
      PriceAdjustmentRepository adjustments,
      CandleRepository candles,
      CandleIngestionService ingestion,
      MarketDataProvider provider,
      Clock clock,
      int maxProviderChecks) {
    if (rawReader.adjusted()) {
      throw new IllegalArgumentException("detection must read raw prices");
    }
    this.rawReader = rawReader;
    this.adjustments = adjustments;
    this.candles = candles;
    this.ingestion = ingestion;
    this.provider = provider;
    this.clock = clock;
    this.maxProviderChecks = maxProviderChecks;
  }

  public Result detectAll() {
    long started = System.nanoTime();
    String source = provider.name();
    LocalDate asOf = LocalDate.now(clock.withZone(MarketZones.IST));
    Instant now = clock.instant();

    // 1. Scan.
    Map<Long, Share> shares = new LinkedHashMap<>();
    Map<Long, List<SplitDetector.Detection>> found = new HashMap<>();
    rawReader.forEachShare(
        source,
        Interval.DAY,
        asOf,
        HISTORY,
        SERIES,
        series -> {
          List<Candle> c = series.candles();
          if (c.isEmpty()) return;
          shares.put(
              series.instrumentId(),
              new Share(
                  series.instrumentId(),
                  series.symbol(),
                  c.get(0).tradingDate(),
                  series.lastDate()));
          List<SplitDetector.Detection> d = SplitDetector.detect(c);
          if (!d.isEmpty()) found.put(series.instrumentId(), d);
        });

    // 2. Compare unchecked gaps with the provider's history.
    Map<Long, Map<LocalDate, LocalDate>> checked = adjustments.providerChecked(source);
    Set<Long> resync = new LinkedHashSet<>();
    int calls = 0;
    int left = 0;
    String stopped = null;
    for (var entry : found.entrySet()) {
      long id = entry.getKey();
      Map<LocalDate, LocalDate> own = checked.computeIfAbsent(id, k -> new HashMap<>());
      for (SplitDetector.Detection d : entry.getValue()) {
        if (own.containsKey(d.exDate())) continue;
        if (stopped != null || calls >= maxProviderChecks) {
          left++;
          continue;
        }
        Optional<CandleRepository.Target> target =
            candles.shareTarget(EXCHANGE, shares.get(id).symbol(), source);
        if (target.isEmpty()) continue;
        calls++;
        Optional<BigDecimal> theirs;
        try {
          theirs = providerClose(target.get().providerKey(), d.previousDate(), d.exDate());
        } catch (RuntimeException e) {
          stopped = "provider check failed for " + shares.get(id).symbol() + ": " + e.getMessage();
          log.warn("Price adjustment: {}", stopped);
          left++;
          continue;
        }
        if (theirs.isEmpty()) continue; // provider has no bar for that session: try again later
        BigDecimal ratio = theirs.get().divide(d.previousClose(), MC);
        if (ratio.subtract(BigDecimal.ONE).abs().compareTo(RESCALED) > 0) {
          resync.add(id);
          break; // the whole share is re-synced; its other gaps are re-detected below
        }
        own.put(d.exDate(), asOf);
      }
    }

    // 3. Re-sync re-scaled shares from the provider, then detect again on the new history.
    List<String> resynced = new ArrayList<>();
    List<String> failed = new ArrayList<>();
    for (long id : resync) {
      Share share = shares.get(id);
      try {
        CandleIngestionService.Result r =
            ingestion.ingest(
                candles.shareTarget(EXCHANGE, share.symbol(), source).orElseThrow(),
                Interval.DAY,
                share.first(),
                share.last());
        if (r.hasErrors() || r.stored() == 0) {
          failed.add(share.symbol() + " (" + r.issues().size() + " validation issue(s))");
          continue;
        }
        resynced.add(share.symbol());
      } catch (RuntimeException e) {
        failed.add(share.symbol() + " (" + e.getMessage() + ")");
        continue;
      }
      found.remove(id);
      rawReader.forEachInstrument(
          source,
          Interval.DAY,
          asOf,
          HISTORY,
          List.of(id),
          series -> {
            List<SplitDetector.Detection> d = SplitDetector.detect(series.candles());
            if (!d.isEmpty()) found.put(id, d);
            // The history now is the provider's: every gap left is one the provider shows.
            Map<LocalDate, LocalDate> own = checked.computeIfAbsent(id, k -> new HashMap<>());
            d.forEach(x -> own.put(x.exDate(), asOf));
          });
    }

    // 4. Store: every share with a gap now, or with rows from an earlier run.
    Set<Long> touched = new LinkedHashSet<>(found.keySet());
    touched.addAll(adjustments.instrumentsWithRows(source));
    Map<String, Integer> byStatus = new TreeMap<>();
    int kept = 0;
    for (long id : touched) {
      List<SplitDetector.Detection> d = found.getOrDefault(id, List.of());
      kept += adjustments.replaceUnreviewed(id, source, d, checked.getOrDefault(id, Map.of()), now);
      d.forEach(x -> byStatus.merge(x.status().name(), 1, Integer::sum));
    }
    long seconds = (System.nanoTime() - started) / 1_000_000_000L;
    log.info(
        "Price adjustment on {} shares ({}): {}; {} provider checks, re-synced {}, failed {}, {}"
            + " checks left, {} s",
        shares.size(),
        source,
        byStatus,
        calls,
        resynced,
        failed,
        left,
        seconds);
    return new Result(
        asOf,
        source,
        shares.size(),
        Map.copyOf(byStatus),
        calls,
        List.copyOf(resynced),
        List.copyOf(failed),
        left,
        kept,
        stopped,
        seconds);
  }

  /** The provider's close for {@code session}, asking for the sessions up to {@code exDate}. */
  private Optional<BigDecimal> providerClose(
      String providerKey, LocalDate session, LocalDate exDate) {
    return provider.candles(providerKey, Interval.DAY, session, exDate).stream()
        .filter(c -> c.tradingDate().equals(session))
        .map(Candle::close)
        .findFirst();
  }
}
