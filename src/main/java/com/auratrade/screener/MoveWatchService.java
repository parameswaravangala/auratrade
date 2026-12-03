package com.auratrade.screener;

import static com.auratrade.indicators.Indicators.MC;

import com.auratrade.indicators.Indicators;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

/**
 * The move watch (ADR 0075): the shares most likely to make a big move on the next session, in
 * either direction. It ranks by 20-day volatility of daily returns, the most stable feature in the
 * 2026-12-03 study ({@code docs/research/2026-12-03-next-day-top-gainers.md}): the most volatile
 * tenth of shares was 2.8 times as likely as a random share to be a next-day top-10 gainer and 3.7
 * times as likely to be a top-10 loser, the same in 2018-22 and 2023-26.
 *
 * <p>It is deliberately <b>not</b> a {@link Screen}: screens feed backtests, selection and paper
 * trading as entry signals, and this list carries no direction. Plain Java, no LLM; the screener's
 * shared guards apply.
 */
public class MoveWatchService {

  private static final Logger log = LoggerFactory.getLogger(MoveWatchService.class);

  /** 60 sessions of history (as in the study) plus today. */
  static final int LOOKBACK = 61;

  static final int VOLATILITY_WINDOW = 20;
  public static final int MAX_LIMIT = 50;
  static final BigDecimal LOCK_MIN_CHANGE = new BigDecimal("0.045");
  static final BigDecimal WEAK_CLOSE_MAX = new BigDecimal("0.10");
  static final BigDecimal VOLUME_SPIKE_MIN = BigDecimal.valueOf(3);
  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

  /** Facts about the last session that the study measured separately. */
  public enum Note {
    /** Rose 4.5% or more and closed at the day's high: next-day gain came in the opening gap. */
    CLOSED_AT_HIGH_AFTER_RISE,
    /** Closed in the bottom tenth of the day's range: more often a next-day top loser. */
    CLOSED_NEAR_LOW,
    /** Volume at least 3 times the 20-session average. */
    VOLUME_SPIKE
  }

  /**
   * One share. Percentages are rounded for display; {@code closeLocation} is 0 at the day's low and
   * 1 at its high (null when the range is zero); {@code volatilityRank} is 1 for the most volatile
   * share of the day.
   */
  public record Mover(
      String symbol,
      String name,
      BigDecimal close,
      BigDecimal volatilityPct,
      BigDecimal changePct,
      BigDecimal volumeRatio,
      BigDecimal closeLocation,
      int volatilityRank,
      List<Note> notes) {}

  public record Result(
      LocalDate asOf,
      String source,
      int evaluated,
      Map<String, Integer> skipped,
      BigDecimal medianVolatilityPct,
      String basis,
      List<Mover> movers) {}

  static final String BASIS =
      "Ranked by 20-day volatility of daily returns. In the 2018-2026 study the most volatile"
          + " tenth was 2.8x as likely as a random share to be a next-day top-10 gainer and 3.7x"
          + " as likely to be a top-10 loser. This says a share is likely to move, not which way.";

  private final CandleSeriesReader reader;
  private final MarketDataProvider provider;
  private final ScreenerService screener;
  private volatile Cached cache;

  private record Cached(LocalDate date, String source, Result result) {}

  MoveWatchService(
      CandleSeriesReader reader, MarketDataProvider provider, ScreenerService screener) {
    this.reader = reader;
    this.provider = provider;
    this.screener = screener;
  }

  /**
   * @param asOf trading date; empty means the newest candle date
   * @param limit list size, capped at {@link #MAX_LIMIT}
   */
  public Result run(Optional<LocalDate> asOf, int limit) {
    String source = provider.name();
    LocalDate date =
        asOf.or(() -> reader.latestDate(source, Interval.DAY))
            .orElseThrow(() -> new IllegalStateException("no candles from " + source + " yet"));
    Result full = full(date, source);
    int n = Math.max(1, Math.min(limit, MAX_LIMIT));
    return new Result(
        full.asOf(),
        full.source(),
        full.evaluated(),
        full.skipped(),
        full.medianVolatilityPct(),
        full.basis(),
        full.movers().subList(0, Math.min(n, full.movers().size())));
  }

  /**
   * Computes the list once in the background after startup, so the first page view does not wait
   * for a full pass over every share (about a minute). Failures only log: the page computes on
   * demand.
   */
  @EventListener(ApplicationReadyEvent.class)
  void warm() {
    Thread.ofVirtual()
        .name("move-watch-warm")
        .start(() -> {
          try {
            run(Optional.empty(), MAX_LIMIT);
          } catch (RuntimeException e) {
            log.info("Move watch not warmed: {}", e.getMessage());
          }
        });
  }

  /**
   * The full list (top {@link #MAX_LIMIT}) for one session, computed once and kept until a newer
   * session is asked for. The list only changes when that session's bars change, which happens once
   * a day. Concurrent callers wait for the same computation.
   */
  private synchronized Result full(LocalDate date, String source) {
    Cached c = cache;
    if (c != null && c.date().equals(date) && c.source().equals(source)) {
      return c.result();
    }
    Result r = compute(date, source);
    cache = new Cached(date, source, r);
    return r;
  }

  private Result compute(LocalDate date, String source) {
    List<Measured> measured = new ArrayList<>();
    Map<String, Integer> skipped = new TreeMap<>();
    reader.forEachShare(
        source,
        Interval.DAY,
        date,
        LOOKBACK,
        screener.series(),
        s -> {
          String guard = screener.guard(s, date, LOOKBACK);
          if (guard != null) {
            skipped.merge(guard, 1, Integer::sum);
            return;
          }
          measure(s)
              .ifPresentOrElse(measured::add, () -> skipped.merge("NO_PRICE", 1, Integer::sum));
        });
    log.info("Move watch as of {}: {} measured, skipped {}", date, measured.size(), skipped);
    return rank(date, source, measured, skipped, MAX_LIMIT);
  }

  /** The numbers for one share; empty when a price needed for a return is not positive. */
  static Optional<Measured> measure(Series s) {
    List<Candle> c = s.candles();
    if (c.size() < VOLATILITY_WINDOW + 1) {
      return Optional.empty();
    }
    List<BigDecimal> returns = new ArrayList<>(VOLATILITY_WINDOW);
    for (int i = c.size() - VOLATILITY_WINDOW; i < c.size(); i++) {
      BigDecimal prev = c.get(i - 1).close();
      if (prev.signum() <= 0) {
        return Optional.empty();
      }
      returns.add(c.get(i).close().divide(prev, MC).subtract(BigDecimal.ONE));
    }
    Candle today = c.get(c.size() - 1);
    BigDecimal range = today.high().subtract(today.low());
    BigDecimal location =
        range.signum() == 0 ? null : today.close().subtract(today.low()).divide(range, MC);
    List<BigDecimal> volumes = c.stream().map(k -> BigDecimal.valueOf(k.volume())).toList();
    BigDecimal volumeRatio = Indicators.ratioToAverage(volumes, VOLATILITY_WINDOW).orElse(null);
    return Optional.of(
        new Measured(
            s,
            sampleStdDev(returns),
            returns.get(returns.size() - 1),
            volumeRatio,
            location,
            today.close().compareTo(today.high()) == 0));
  }

  static Result rank(
      LocalDate date,
      String source,
      List<Measured> measured,
      Map<String, Integer> skipped,
      int limit) {
    List<Measured> sorted =
        measured.stream()
            .sorted(
                Comparator.comparing(Measured::volatility)
                    .reversed()
                    .thenComparing(m -> m.share().symbol()))
            .toList();
    int n = Math.max(1, Math.min(limit, MAX_LIMIT));
    List<Mover> movers = new ArrayList<>();
    for (int i = 0; i < Math.min(n, sorted.size()); i++) {
      movers.add(sorted.get(i).toMover(i + 1));
    }
    BigDecimal median = sorted.isEmpty() ? null : pct(sorted.get(sorted.size() / 2).volatility());
    return new Result(
        date, source, measured.size(), Map.copyOf(skipped), median, BASIS, List.copyOf(movers));
  }

  /** Sample standard deviation (n - 1), as in the study. */
  static BigDecimal sampleStdDev(List<BigDecimal> values) {
    BigDecimal mean =
        values.stream()
            .reduce(BigDecimal.ZERO, BigDecimal::add)
            .divide(BigDecimal.valueOf(values.size()), MC);
    BigDecimal squares = BigDecimal.ZERO;
    for (BigDecimal v : values) {
      BigDecimal d = v.subtract(mean);
      squares = squares.add(d.multiply(d, MC));
    }
    return squares.divide(BigDecimal.valueOf(values.size() - 1L), MC).sqrt(MC);
  }

  private static BigDecimal pct(BigDecimal fraction) {
    return fraction.multiply(HUNDRED).setScale(2, RoundingMode.HALF_UP);
  }

  record Measured(
      Series share,
      BigDecimal volatility,
      BigDecimal change,
      BigDecimal volumeRatio,
      BigDecimal closeLocation,
      boolean closedAtHigh) {

    List<Note> notes() {
      List<Note> notes = new ArrayList<>();
      if (closedAtHigh && change.compareTo(LOCK_MIN_CHANGE) >= 0) {
        notes.add(Note.CLOSED_AT_HIGH_AFTER_RISE);
      }
      if (closeLocation != null && closeLocation.compareTo(WEAK_CLOSE_MAX) <= 0) {
        notes.add(Note.CLOSED_NEAR_LOW);
      }
      if (volumeRatio != null && volumeRatio.compareTo(VOLUME_SPIKE_MIN) >= 0) {
        notes.add(Note.VOLUME_SPIKE);
      }
      return List.copyOf(notes);
    }

    Mover toMover(int rank) {
      return new Mover(
          share.symbol(),
          share.name(),
          share.candles().get(share.candles().size() - 1).close(),
          pct(volatility),
          pct(change),
          volumeRatio == null ? null : volumeRatio.setScale(2, RoundingMode.HALF_UP),
          closeLocation == null ? null : closeLocation.setScale(2, RoundingMode.HALF_UP),
          rank,
          notes());
    }
  }
}
