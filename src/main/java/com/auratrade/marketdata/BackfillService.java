package com.auratrade.marketdata;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Loads candle history in resumable requests (ADR 0018). A request is split into one item per
 * share; {@link #runBatch} works through pending items, so a crash, restart or outage resumes where
 * it stopped. Candles go through the same validation as daily ingestion.
 *
 * <p>Fail closed: a request is refused unless the trading calendar covers every year in the range.
 * A share whose candles fail validation is marked FAILED (data problem; no retry). A transient
 * error is retried up to {@code maxAttempts}. An auth or rate-limit failure stops the batch at once
 * and leaves items pending.
 */
public class BackfillService {

  private static final Logger log = LoggerFactory.getLogger(BackfillService.class);

  /** Request summary for operators. */
  public record Status(
      long id,
      String source,
      Interval interval,
      LocalDate from,
      LocalDate to,
      String series,
      String status,
      long pending,
      long done,
      long failed,
      long candlesStored,
      List<String> firstFailures) {}

  /** What one batch did. */
  public record BatchResult(long requestId, int done, int failed, int retrying, long pending) {}

  private final BackfillRepository repository;
  private final CandleIngestionService ingestion;
  private final TradingCalendar calendar;
  private final Clock clock;
  private final int maxAttempts;
  private final long batchBudgetNanos;
  private final java.util.function.LongSupplier ticker;
  private final int maxBulkItems;

  BackfillService(
      BackfillRepository repository,
      CandleIngestionService ingestion,
      TradingCalendar calendar,
      Clock clock,
      int maxAttempts) {
    this(repository, ingestion, calendar, clock, maxAttempts, java.time.Duration.ofMinutes(5));
  }

  BackfillService(
      BackfillRepository repository,
      CandleIngestionService ingestion,
      TradingCalendar calendar,
      Clock clock,
      int maxAttempts,
      java.time.Duration batchBudget) {
    this(repository, ingestion, calendar, clock, maxAttempts, batchBudget, 100, System::nanoTime);
  }

  BackfillService(
      BackfillRepository repository,
      CandleIngestionService ingestion,
      TradingCalendar calendar,
      Clock clock,
      int maxAttempts,
      java.time.Duration batchBudget,
      int maxBulkItems,
      java.util.function.LongSupplier ticker) {
    if (batchBudget.isZero() || batchBudget.isNegative() || maxBulkItems < 1) {
      throw new IllegalArgumentException("backfill budget and bulk item cap must be positive");
    }
    this.batchBudgetNanos = batchBudget.toNanos();
    this.maxBulkItems = maxBulkItems;
    this.ticker = ticker;
    this.repository = repository;
    this.ingestion = ingestion;
    this.calendar = calendar;
    this.clock = clock;
    this.maxAttempts = maxAttempts;
  }

  /**
   * Creates a DAY backfill for every active share in {@code series} from the selected provider.
   *
   * @throws CalendarNotCoveredException if any year in the range is not covered
   * @throws IllegalArgumentException for a bad range, an open request, or an empty universe
   */
  public synchronized Status create(LocalDate from, LocalDate to, List<String> series) {
    checkRange(from, to);
    String source = ingestion.providerName();
    refuseOpen(source, Interval.DAY);
    List<CandleRepository.Target> universe = universe(series);
    long id = createOne(source, Interval.DAY, from, to, series, universe);
    return status(id).orElseThrow();
  }

  /** Queues a recent-session correction without waiting for older bulk requests. */
  public synchronized Status createCorrection(LocalDate session, List<String> series) {
    checkRange(session, session);
    if (!calendar.isTradingDay(session)) {
      throw new IllegalArgumentException("correction requires a trading session");
    }
    long id =
        repository.createRequest(
            ingestion.providerName(),
            Interval.DAY,
            session,
            session,
            String.join(",", series),
            universe(series),
            clock.instant(),
            true);
    return status(id).orElseThrow();
  }

  /**
   * Creates an intraday backfill (ADR 0078) as one request per calendar month, newest month first,
   * each with one item per share. A month is one provider call per share and one database
   * partition, and a bad bar fails only that share's month. Requests run oldest id first, so the
   * newest months land first; DAY requests (the EOD correction) always run before intraday ones.
   *
   * @return the created requests, newest month first
   * @throws CalendarNotCoveredException if any year in the range is not covered
   * @throws IllegalArgumentException for DAY, an interval the provider lacks, a bad range, an open
   *     request for this interval, or an empty universe
   */
  public List<Status> createIntraday(
      Interval interval, LocalDate from, LocalDate to, List<String> series) {
    if (!interval.isIntraday()) {
      throw new IllegalArgumentException("use create() for DAY backfills");
    }
    if (!ingestion.supports(interval)) {
      throw new IllegalArgumentException(
          ingestion.providerName() + " does not provide " + interval + " history");
    }
    checkRange(from, to);
    String source = ingestion.providerName();
    refuseOpen(source, interval);
    List<CandleRepository.Target> universe = universe(series);
    List<Status> created = new java.util.ArrayList<>();
    for (LocalDate month = to.withDayOfMonth(1); !month.isBefore(from.withDayOfMonth(1)); ) {
      LocalDate start = month.isBefore(from) ? from : month;
      LocalDate end = month.plusMonths(1).minusDays(1);
      if (end.isAfter(to)) {
        end = to;
      }
      long id = createOne(source, interval, start, end, series, universe);
      created.add(status(id).orElseThrow());
      month = month.minusMonths(1);
    }
    return created;
  }

  /**
   * Queues the one-minute history of the sessions completed since the last request, once that
   * request is finished. Never starts a history nobody asked for: without an earlier request it
   * does nothing. Outside the overnight window it also does nothing, so a session is asked for only
   * after the provider has its history.
   */
  public List<Status> queueNewMinuteSessions(List<String> series) {
    var now = clock.instant().atZone(com.auratrade.platform.time.MarketZones.IST);
    if (!now.toLocalTime().isBefore(java.time.LocalTime.of(6, 0))) return List.of();
    String source = ingestion.providerName();
    if (repository.openRequest(source, Interval.MINUTE_1).isPresent()) return List.of();
    var last = repository.lastRequestedSession(source, Interval.MINUTE_1);
    if (last.isEmpty()) return List.of();
    LocalDate to = calendar.previousTradingDay(now.toLocalDate());
    LocalDate from = last.get().plusDays(1);
    if (from.isAfter(to)) return List.of();
    return createIntraday(Interval.MINUTE_1, from, to, series);
  }

  private void checkRange(LocalDate from, LocalDate to) {
    if (to.isBefore(from)) {
      throw new IllegalArgumentException("to " + to + " is before from " + from);
    }
    LocalDate today = LocalDate.now(clock.withZone(com.auratrade.platform.time.MarketZones.IST));
    if (!to.isBefore(today)) {
      throw new IllegalArgumentException(
          "a backfill must end before today (" + today + "); the daily job loads today");
    }
    for (int y = from.getYear(); y <= to.getYear(); y++) {
      if (!calendar.covers(y)) {
        throw new CalendarNotCoveredException(y);
      }
    }
  }

  private void refuseOpen(String source, Interval interval) {
    repository
        .openRequest(source, interval)
        .ifPresent(r -> {
          throw new IllegalArgumentException(
              "backfill #" + r.id() + " is still running; cancel it or wait");
        });
  }

  private List<CandleRepository.Target> universe(List<String> series) {
    List<CandleRepository.Target> universe = ingestion.universe(series, 0);
    if (universe.isEmpty()) {
      throw new IllegalArgumentException("no active shares in " + series + "; load instruments");
    }
    return universe;
  }

  private long createOne(
      String source,
      Interval interval,
      LocalDate from,
      LocalDate to,
      List<String> series,
      List<CandleRepository.Target> universe) {
    long id =
        repository.createRequest(
            source, interval, from, to, String.join(",", series), universe, clock.instant());
    log.info(
        "Backfill #{} created: {} {} shares, {} to {}", id, interval, universe.size(), from, to);
    return id;
  }

  /** A contiguous run of absent exchange sessions, not verified security eligibility. */
  public record Gap(LocalDate from, LocalDate to, int sessions) {}

  public record InstrumentCoverage(
      long instrumentId, String symbol, int observedSessions, List<Gap> gaps) {}

  public record Coverage(
      String source,
      LocalDate from,
      LocalDate to,
      int expectedExchangeSessions,
      String universeBasis,
      List<InstrumentCoverage> instruments) {}

  /** Read-only, bounded discovery. Does not contact the provider or create requests. */
  public Coverage discoverDailyGaps(LocalDate from, LocalDate to, List<String> series, int limit) {
    validateCoverageRange(from, to, limit);
    return discoverDailyGaps(from, to, ingestion.universe(series, limit));
  }

  private void validateCoverageRange(LocalDate from, LocalDate to, int limit) {
    checkRange(from, to);
    if (limit < 1 || limit > 500) {
      throw new IllegalArgumentException("coverage limit must be between 1 and 500");
    }
    if (from.plusYears(1).isBefore(to)) {
      throw new IllegalArgumentException("scan at most one year per request");
    }
  }

  private Coverage discoverDailyGaps(
      LocalDate from, LocalDate to, List<CandleRepository.Target> targets) {
    List<LocalDate> expected = calendar.tradingDaysBetween(from, to);
    List<InstrumentCoverage> results = new java.util.ArrayList<>();
    for (var target : targets) {
      var observed = new java.util.HashSet<>(ingestion.storedDailyDates(target, from, to));
      List<Gap> gaps = new java.util.ArrayList<>();
      LocalDate start = null;
      LocalDate end = null;
      int count = 0;
      int present = 0;
      for (LocalDate day : expected) {
        if (observed.contains(day)) {
          present++;
          if (start != null) {
            gaps.add(new Gap(start, end, count));
            start = null;
            count = 0;
          }
        } else {
          if (start == null) start = day;
          end = day;
          count++;
        }
      }
      if (start != null) gaps.add(new Gap(start, end, count));
      results.add(
          new InstrumentCoverage(
              target.instrumentId(), target.tradingSymbol(), present, List.copyOf(gaps)));
    }
    return new Coverage(
        ingestion.providerName(),
        from,
        to,
        expected.size(),
        "CURRENT_ACTIVE_UNIVERSE_HISTORICAL_ELIGIBILITY_UNVERIFIED",
        List.copyOf(results));
  }

  /**
   * Queues one missing range for one current instrument. This is an explicit operational request,
   * not historical eligibility certification. The regular runner executes it later.
   */
  public synchronized Optional<Status> enqueueNextDailyGap(
      LocalDate from, LocalDate to, List<String> series, int limit) {
    return enqueueNextDailyGap(from, to, series, limit, 1);
  }

  /** Groups identical missing ranges into one request, bounded by the configured item cap. */
  public synchronized Optional<Status> enqueueNextDailyGap(
      LocalDate from, LocalDate to, List<String> series, int limit, int maxItems) {
    String source = ingestion.providerName();
    refuseOpen(source, Interval.DAY);
    validateCoverageRange(from, to, limit);
    if (maxItems < 1 || maxItems > 500) {
      throw new IllegalArgumentException("gap batch size must be between 1 and 500");
    }
    List<CandleRepository.Target> targets = universe(series);
    List<CandleRepository.Target> selected = new java.util.ArrayList<>();
    Gap chosen = null;
    for (int offset = 0; offset < targets.size() && selected.size() < maxItems; offset += limit) {
      var page = targets.subList(offset, Math.min(offset + limit, targets.size()));
      Coverage coverage = discoverDailyGaps(from, to, page);
      for (int i = 0; i < page.size() && selected.size() < maxItems; i++) {
        var target = page.get(i);
        for (Gap gap : coverage.instruments().get(i).gaps()) {
          if (chosen != null && !chosen.equals(gap)) {
            continue;
          }
          if (repository.hasAttemptedDailyRange(
              source, target.instrumentId(), gap.from(), gap.to())) {
            continue;
          }
          chosen = gap;
          selected.add(target);
          break;
        }
      }
    }
    if (chosen == null) return Optional.empty();
    long id = createOne(source, Interval.DAY, chosen.from(), chosen.to(), series, selected);
    return status(id);
  }

  /** Only the most recent completed session can bypass the overnight bulk window. */
  boolean executionAllowed(BackfillRepository.Request request) {
    var local = clock.instant().atZone(com.auratrade.platform.time.MarketZones.IST);
    if (!calendar.covers(local.getYear())) return false;
    if (calendar.isSpecialSession(local.toLocalDate())) return false;
    return local.toLocalTime().isBefore(java.time.LocalTime.of(6, 0))
        || (recentCorrection(request)
            && !calendar.isWithinSession(local.toInstant())
            && local.toLocalTime().isAfter(java.time.LocalTime.of(16, 0)));
  }

  private boolean recentCorrection(BackfillRepository.Request request) {
    if (request.interval() != Interval.DAY || !request.from().equals(request.to())) return false;
    try {
      return request
          .to()
          .equals(
              calendar.previousTradingDay(
                  LocalDate.now(clock.withZone(com.auratrade.platform.time.MarketZones.IST))));
    } catch (CalendarNotCoveredException e) {
      return false;
    }
  }

  /** Works through up to {@code maxItems} pending items of the oldest open request. */
  public Optional<BatchResult> runBatch(int maxItems) {
    Optional<BackfillRepository.Request> open =
        repository.nextOpenRequest(ingestion.providerName());
    if (open.isEmpty()) {
      return Optional.empty();
    }
    BackfillRepository.Request req = open.get();
    long started = ticker.getAsLong();
    int done = 0;
    int failed = 0;
    int retrying = 0;
    List<LocalDate> expectedDays =
        req.interval() == Interval.DAY
            ? calendar.tradingDaysBetween(req.from(), req.to())
            : List.of();
    for (BackfillRepository.Item item :
        repository.pendingItems(
            req.id(), recentCorrection(req) ? maxItems : Math.min(maxItems, maxBulkItems))) {
      // Cooperative deadline: never start another ingestion after the budget or window ends.
      if (!executionAllowed(req) || ticker.getAsLong() - started >= batchBudgetNanos) {
        break;
      }
      // Yield between provider calls when a higher-priority correction arrives.
      if (repository
          .nextOpenRequest(ingestion.providerName())
          .map(r -> r.id() != req.id())
          .orElse(true)) {
        break;
      }
      if (!executionAllowed(req) || ticker.getAsLong() - started >= batchBudgetNanos) {
        break;
      }
      var target =
          new CandleRepository.Target(
              item.instrumentId(), item.tradingSymbol(), item.providerKey());
      int attempts = item.attempts() + 1;
      try {
        if (req.fillsMissing()) {
          switch (fill(req, item, target, attempts)) {
            case "DONE" -> done++;
            case "FAILED" -> failed++;
            default -> retrying++;
          }
          continue;
        }
        var result =
            recentCorrection(req)
                ? ingestion.ingest(target, req.interval(), req.from(), req.to())
                : ingestion.ingestBulk(target, req.interval(), req.from(), req.to());
        if (result.hasErrors()) {
          String codes =
              result.issues().stream()
                  .filter(i -> i.severity() == Severity.ERROR)
                  .map(QualityIssue::code)
                  .distinct()
                  .collect(Collectors.joining(","));
          repository.markItem(
              req.id(),
              item.instrumentId(),
              "FAILED",
              attempts,
              0,
              "validation: " + codes + " | " + result.evidence(),
              now());
          failed++;
        } else if (req.interval() == Interval.DAY
            && req.from().equals(req.to())
            && calendar.isTradingDay(req.from())
            && (result.stored() == 0 || !req.to().equals(result.newestDate()))) {
          String status = attempts >= maxAttempts ? "FAILED" : "PENDING";
          repository.markItem(
              req.id(),
              item.instrumentId(),
              status,
              attempts,
              result.stored(),
              "missing requested daily history | " + result.evidence(),
              now());
          if (status.equals("FAILED")) {
            failed++;
          } else {
            retrying++;
          }
        } else if (req.interval() == Interval.DAY && !expectedDays.equals(result.tradingDates())) {
          var observed = new java.util.HashSet<>(result.tradingDates());
          var expected = new java.util.HashSet<>(expectedDays);
          long absent = expectedDays.stream().filter(d -> !observed.contains(d)).count();
          long unexpected = observed.stream().filter(d -> !expected.contains(d)).count();
          // The active instrument master is not a historical eligibility ledger. Missing
          // exchange dates are unresolved coverage, not proof the security should have traded.
          String detail =
              String.format(
                  "daily coverage unverified: %d of %d exchange sessions returned; %d absent, %d unexpected; historical eligibility unknown",
                  expectedDays.size() - absent, expectedDays.size(), absent, unexpected);
          repository.markItem(
              req.id(),
              item.instrumentId(),
              "FAILED",
              attempts,
              result.stored(),
              detail + " | " + result.evidence(),
              now());
          failed++;
        } else {
          repository.markItem(
              req.id(),
              item.instrumentId(),
              "DONE",
              attempts,
              result.stored(),
              result.evidence(),
              now());
          done++;
        }
      } catch (ProviderException.CapacityDeferred e) {
        log.info("Backfill #{} deferred: {}", req.id(), e.getMessage());
        break;
      } catch (ProviderException.Auth | ProviderException.RateLimited e) {
        throw e; // every item would fail; leave them pending for the next run
      } catch (RuntimeException e) {
        String status = attempts >= maxAttempts ? "FAILED" : "PENDING";
        repository.markItem(
            req.id(), item.instrumentId(), status, attempts, 0, e.toString(), now());
        if (status.equals("FAILED")) {
          failed++;
        } else {
          retrying++;
        }
      }
    }
    BackfillRepository.Progress p = repository.progress(req.id());
    if (p.pending() == 0) {
      repository.finishRequest(req.id(), p.failed() == 0 ? "DONE" : "DONE_WITH_FAILURES", now());
      log.info("Backfill #{} finished: {} done, {} failed", req.id(), p.done(), p.failed());
    }
    return Optional.of(new BatchResult(req.id(), done, failed, retrying, p.pending()));
  }

  /**
   * A provider may publish a session late, so a gap this recent is not called unrecoverable yet.
   */
  private static final int LATE_DAYS = 7;

  private String fill(
      BackfillRepository.Request req,
      BackfillRepository.Item item,
      CandleRepository.Target target,
      int attempts) {
    var result = ingestion.fillMissing(target, req.interval(), item.wanted());
    String status = "DONE";
    String note = "";
    if (!result.errors().isEmpty()) {
      status = "FAILED";
      note =
          "validation: "
              + result.errors().stream()
                  .map(QualityIssue::code)
                  .distinct()
                  .collect(Collectors.joining(","))
              + " | ";
    } else if (!result.absent().isEmpty()) {
      LocalDate late =
          LocalDate.now(clock.withZone(com.auratrade.platform.time.MarketZones.IST))
              .minusDays(LATE_DAYS);
      List<LocalDate> gone = result.absent().stream().filter(d -> d.isBefore(late)).toList();
      repository.markUnrecovered(req.id(), item.instrumentId(), gone);
      boolean mayCome = gone.size() < result.absent().size();
      status = mayCome && attempts < maxAttempts ? "PENDING" : "FAILED";
      note =
          "the provider returned no bar for "
              + result.absent().size()
              + " of "
              + item.wanted().size()
              + " sessions, first "
              + result.absent().getFirst()
              + " | ";
    }
    repository.markItem(
        req.id(),
        item.instrumentId(),
        status,
        attempts,
        result.inserted(),
        note + result.evidence(),
        now());
    return status;
  }

  public boolean hasOpenRequest() {
    return repository.nextOpenRequest(ingestion.providerName()).isPresent();
  }

  public Optional<BackfillRepository.Request> openRequest() {
    return repository.nextOpenRequest(ingestion.providerName());
  }

  public void cancel(long id) {
    status(id)
        .filter(s -> s.status().equals("PENDING"))
        .orElseThrow(() -> new IllegalArgumentException("backfill #" + id + " is not open"));
    repository.finishRequest(id, "CANCELLED", now());
  }

  public List<Status> recent(int limit) {
    return repository.recentRequests(limit).stream().map(this::toStatus).toList();
  }

  public Optional<Status> status(long id) {
    return repository.recentRequests(1000).stream()
        .filter(r -> r.id() == id)
        .findFirst()
        .map(this::toStatus);
  }

  private Status toStatus(BackfillRepository.Request r) {
    BackfillRepository.Progress p = repository.progress(r.id());
    return new Status(
        r.id(),
        r.source(),
        r.interval(),
        r.from(),
        r.to(),
        r.series(),
        r.status(),
        p.pending(),
        p.done(),
        p.failed(),
        p.candlesStored(),
        repository.failedSymbols(r.id(), 10));
  }

  private java.time.Instant now() {
    return clock.instant();
  }
}
