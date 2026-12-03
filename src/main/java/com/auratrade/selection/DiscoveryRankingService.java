package com.auratrade.selection;

import com.auratrade.marketdata.TradingCalendar;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Discovery read from stored per-session rankings (ADR 0071). The full-universe pass takes minutes
 * and holds database connections, so at most one runs at a time in this process: the scheduled job
 * waits its turn, an HTTP caller gets {@link Busy} instead of starting a second pass.
 */
public class DiscoveryRankingService {

  /** Where a discovery result came from. */
  public enum Origin {
    STORED,
    LIVE
  }

  public record Read(OpportunityDiscoveryService.Run run, Origin origin, Instant computedAt) {}

  public record Stored(LocalDate asOf, String source, int scored, int discovered, Duration took) {}

  /**
   * A share in one stored session. {@code ranked} is false when the share was not scored that
   * session (skipped or not listed); the counts still describe the session.
   */
  public record SessionRank(
      LocalDate asOf,
      boolean ranked,
      Integer scoreRank,
      int scored,
      Integer discoveryRank,
      int discovered,
      BigDecimal score,
      List<String> patterns) {}

  /**
   * A share's rank in the latest stored session and in the trading session before it. A session
   * that is not stored is null; it is never replaced by an older one.
   */
  public record RankLookup(
      String symbol,
      Long instrumentId,
      String isin,
      String name,
      String source,
      BigDecimal minScore,
      SessionRank latest,
      SessionRank previous) {}

  /** A discovery pass is already running; try again later. */
  public static class Busy extends IllegalStateException {
    Busy() {
      super("a discovery pass is already running; try again in a few minutes");
    }
  }

  private final OpportunityDiscoveryService discovery;
  private final DiscoveryRankingRepository repository;
  private final TradingCalendar calendar;
  private final TransactionTemplate transactions;
  private final Clock clock;
  private final ReentrantLock pass = new ReentrantLock();

  public DiscoveryRankingService(
      OpportunityDiscoveryService discovery,
      DiscoveryRankingRepository repository,
      TradingCalendar calendar,
      TransactionTemplate transactions,
      Clock clock) {
    this.discovery = discovery;
    this.repository = repository;
    this.calendar = calendar;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * Discovery for a session (default: the latest candle session): the stored ranking when there is
   * one, otherwise a live pass if none is running. {@code live} forces a live pass.
   */
  public Read discovery(Optional<LocalDate> asOf, int limit, BigDecimal minScore, boolean live) {
    OpportunityDiscoveryService.validate(limit, minScore);
    String source = discovery.source();
    LocalDate date =
        asOf.or(discovery::latestSession)
            .orElseThrow(() -> new IllegalStateException("no candles from " + source + " yet"));
    if (!live) {
      Optional<DiscoveryRankingRepository.StoredRun> stored = repository.run(date, source);
      if (stored.isPresent()) {
        var s = stored.get();
        var candidates = repository.qualified(date, source, minScore, limit);
        int discovered = repository.countQualified(date, source, minScore);
        return new Read(
            new OpportunityDiscoveryService.Run(
                date,
                source,
                s.evaluated(),
                s.skipped(),
                s.scored(),
                minScore,
                discovered,
                candidates),
            Origin.STORED,
            s.computedAt());
      }
    }
    Instant started = clock.instant();
    var run = exclusive(false, () -> discovery.rank(date)).qualify(minScore, limit);
    return new Read(run, Origin.LIVE, started);
  }

  /** Ranks and stores one session for the scheduled job, waiting for any running pass. */
  public Stored store(LocalDate asOf) {
    return store(asOf, true);
  }

  /** Ranks and stores one session by hand; {@link Busy} if a pass is already running. */
  public Stored storeNow(LocalDate asOf) {
    return store(asOf, false);
  }

  private Stored store(LocalDate asOf, boolean wait) {
    if (!calendar.isTradingDay(asOf)) {
      throw new IllegalArgumentException(asOf + " is not a trading day");
    }
    Instant started = clock.instant();
    var ranking = exclusive(wait, () -> discovery.rank(asOf));
    if (ranking.ranked().isEmpty()) {
      // A session with candles always scores some shares; storing nothing would read as "no
      // opportunities" when the data is simply not there.
      throw new IllegalStateException(
          "no share could be scored for " + asOf + " from " + ranking.source());
    }
    Instant finished = clock.instant();
    transactions.executeWithoutResult(status -> repository.replace(ranking, finished));
    int discovered =
        repository.countQualified(
            asOf, ranking.source(), OpportunityDiscoveryService.DEFAULT_MIN_SCORE);
    return new Stored(
        asOf,
        ranking.source(),
        ranking.ranked().size(),
        discovered,
        Duration.between(started, finished));
  }

  private <T> T exclusive(boolean wait, Supplier<T> work) {
    if (wait) {
      pass.lock();
    } else if (!pass.tryLock()) {
      throw new Busy();
    }
    try {
      return work.get();
    } finally {
      pass.unlock();
    }
  }

  /**
   * A share's rank in the latest stored session (on or before {@code asOf} when given) and in the
   * trading session before that one.
   */
  public RankLookup rank(String symbol, Optional<LocalDate> asOf, BigDecimal minScore) {
    if (symbol == null || symbol.isBlank()) {
      throw new IllegalArgumentException("symbol is required");
    }
    OpportunityDiscoveryService.validate(1, minScore);
    String key = symbol.strip().toUpperCase(Locale.ROOT);
    String source = discovery.source();
    Optional<LocalDate> latestDate = repository.latestSession(source, asOf);
    if (latestDate.isEmpty()) {
      return new RankLookup(key, null, null, null, source, minScore, null, null);
    }
    Optional<DiscoveryRankingRepository.Entry> latestEntry =
        single(repository.bySymbol(latestDate.get(), source, key), key, latestDate.get());
    LocalDate previousDate = calendar.previousTradingDay(latestDate.get());
    Optional<DiscoveryRankingRepository.Entry> previousEntry =
        latestEntry.isPresent()
            ? repository.byInstrument(
                previousDate, source, latestEntry.get().result().instrumentId())
            : single(repository.bySymbol(previousDate, source, key), key, previousDate);
    Optional<DiscoveryRankingRepository.Entry> any = latestEntry.or(() -> previousEntry);
    return new RankLookup(
        key,
        any.map(e -> e.result().instrumentId()).orElse(null),
        any.map(DiscoveryRankingRepository.Entry::isin).orElse(null),
        any.map(e -> e.result().name()).orElse(null),
        source,
        minScore,
        session(latestDate.get(), source, latestEntry, minScore),
        session(previousDate, source, previousEntry, minScore));
  }

  private static Optional<DiscoveryRankingRepository.Entry> single(
      List<DiscoveryRankingRepository.Entry> entries, String symbol, LocalDate asOf) {
    if (entries.size() > 1) {
      throw new IllegalArgumentException(
          "symbol " + symbol + " matches " + entries.size() + " shares on " + asOf);
    }
    return entries.stream().findFirst();
  }

  private SessionRank session(
      LocalDate asOf,
      String source,
      Optional<DiscoveryRankingRepository.Entry> entry,
      BigDecimal minScore) {
    Optional<DiscoveryRankingRepository.StoredRun> run = repository.run(asOf, source);
    if (run.isEmpty()) {
      return null;
    }
    int scored = run.get().scored();
    int discovered = repository.countQualified(asOf, source, minScore);
    if (entry.isEmpty()) {
      return new SessionRank(asOf, false, null, scored, null, discovered, null, List.of());
    }
    var e = entry.get();
    return new SessionRank(
        asOf,
        true,
        e.scoreRank(),
        scored,
        repository.discoveryRank(e, source, minScore).orElse(null),
        discovered,
        e.result().discoveryScore(),
        e.result().strategyPatterns());
  }
}
