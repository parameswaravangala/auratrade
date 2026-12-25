package com.auratrade.api;

import com.auratrade.marketdata.BackfillCoverage;
import com.auratrade.marketdata.BackfillService;
import com.auratrade.marketdata.Interval;
import com.auratrade.paperbroker.PaperScopeGuard;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.jobs.ScheduledJob;
import com.auratrade.platform.time.MarketZones;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Runs a job again for past dates (ADR 0080 addendum). Only work that reads history can be repeated
 * for a past date. A job that decides something (a strategy run, a ranking, a paper trade, a
 * watchlist change) cannot: done today for an old date it would know what happened next, and its
 * record would look like a decision made at the time. Jobs that have no date always do their work
 * for now.
 */
@Component
@Profile({"dev", "restricted"})
class JobReruns {

  /**
   * {@code note}: what a re-run does, or why there is none. {@code maxDays} is 0 when not possible.
   */
  record Option(boolean possible, int maxDays, String note) {}

  private static final Logger log = LoggerFactory.getLogger(JobReruns.class);
  private static final String DAILY = "eod-candles";
  private static final String MINUTES = "backfill";
  private static final String REGIME = "regime-snapshot";
  private static final String HINDSIGHT =
      "Not possible for past dates: the job would already know what happened next, and its results"
          + " would look like decisions made at the time.";

  private static final Map<String, Option> OPTIONS =
      Map.of(
          DAILY,
          new Option(
              true,
              366,
              "Loads daily candles that are missing on these dates. Stored candles are not changed."
                  + " It runs after midnight."),
          MINUTES,
          new Option(
              true,
              31,
              "Loads the one-minute candles of every share again for these dates. It runs after"
                  + " midnight."),
          REGIME,
          new Option(true, 31, "Works out the market regime again for these dates. It starts now."),
          "eod-strategy-runs",
          new Option(false, 0, HINDSIGHT),
          "discovery-ranking",
          new Option(false, 0, HINDSIGHT),
          "paper-trading",
          new Option(false, 0, HINDSIGHT),
          "shadow-paper",
          new Option(false, 0, HINDSIGHT),
          "watchlist-auto",
          new Option(false, 0, HINDSIGHT));

  private static final Option NO_DATE =
      new Option(false, 0, "This job has no past dates: it always works on the latest data.");

  private final Map<String, ScheduledJob> jobs;
  private final JobRunner runner;
  private final JobRunRepository runs;
  private final BackfillService backfills;
  private final BackfillCoverage coverage;
  private final PaperScopeGuard scopeGuard;
  private final AuditLog audit;
  private final Clock clock;

  JobReruns(
      List<ScheduledJob> jobs,
      JobRunner runner,
      JobRunRepository runs,
      BackfillService backfills,
      BackfillCoverage coverage,
      PaperScopeGuard scopeGuard,
      AuditLog audit,
      Clock clock) {
    this.jobs =
        jobs.stream()
            .collect(java.util.stream.Collectors.toMap(ScheduledJob::name, j -> j, (a, b) -> a));
    this.runner = runner;
    this.runs = runs;
    this.backfills = backfills;
    this.coverage = coverage;
    this.scopeGuard = scopeGuard;
    this.audit = audit;
    this.clock = clock;
  }

  static Option option(String job) {
    return OPTIONS.getOrDefault(job, NO_DATE);
  }

  /**
   * Starts or queues the re-run and says what was done.
   *
   * @throws IllegalArgumentException for an unknown job, a job without past dates or a bad period
   * @throws IllegalStateException when it cannot start now, for example behind an open request
   */
  String start(String job, LocalDate from, LocalDate to, String by) {
    if (!jobs.containsKey(job)) throw new IllegalArgumentException("unknown job '" + job + "'");
    Option option = option(job);
    if (!option.possible()) throw new IllegalArgumentException(option.note());
    LocalDate today = LocalDate.now(clock.withZone(MarketZones.IST));
    if (to.isBefore(from)) throw new IllegalArgumentException("The period ends before it starts.");
    if (!to.isBefore(today)) {
      throw new IllegalArgumentException("Choose dates before today; the ordinary run does today.");
    }
    if (ChronoUnit.DAYS.between(from, to) >= option.maxDays()) {
      throw new IllegalArgumentException("Choose at most " + option.maxDays() + " days.");
    }
    if (!runner.executionEnabled()) throw new JobRunner.ExecutionDisabled(job);
    scopeGuard.refuseWhileScoped("a job re-run for past dates");
    String done =
        switch (job) {
          case DAILY -> daily(from, to, by);
          case MINUTES -> minutes(from, to);
          default -> regime(from, to);
        };
    audit.record(
        by,
        "JOB_RERUN_REQUESTED",
        "JOB",
        job,
        null,
        AuditLog.details("from", from.toString(), "to", to.toString(), "result", done));
    return done;
  }

  private String daily(LocalDate from, LocalDate to, String by) {
    var scope =
        new BackfillCoverage.Scope(
            Interval.DAY, from, to, List.of("EQ"), List.of(), false, true, false);
    var plan = coverage.plan(scope);
    if (!plan.blockers().isEmpty()) {
      throw new IllegalStateException(String.join(" ", plan.blockers()));
    }
    coverage.start(scope, plan.digest(), by);
    return "Queued " + plan.providerCalls() + " shares with missing daily candles.";
  }

  private String minutes(LocalDate from, LocalDate to) {
    var open =
        backfills.recent(100).stream()
            .filter(s -> s.interval() == Interval.MINUTE_1 && "PENDING".equals(s.status()))
            .findFirst();
    if (open.isPresent()) {
      throw new IllegalStateException(
          "One-minute loading for "
              + open.get().from()
              + " to "
              + open.get().to()
              + " is still waiting or running. Try again when it is finished.");
    }
    var created = backfills.createIntraday(Interval.MINUTE_1, from, to, List.of("EQ"));
    return "Queued one-minute candles of " + created.getFirst().pending() + " shares.";
  }

  private String regime(LocalDate from, LocalDate to) {
    // The job works forward from its newest date; a later window would make it skip what is
    // between.
    Optional<LocalDate> reached = runs.lastCompletedWindowEnd(REGIME);
    if (reached.isEmpty() || to.isAfter(reached.get())) {
      throw new IllegalStateException(
          "The job has only reached "
              + reached.map(LocalDate::toString).orElse("no date")
              + " so far and will get to later dates by itself.");
    }
    if (runner.isRunningHere(REGIME)) {
      throw new IllegalStateException("The job is running now. Try again when it is finished.");
    }
    ScheduledJob dated = new Dated(jobs.get(REGIME), new ScheduledJob.JobWindow(from, to));
    Thread.ofVirtual()
        .name("job-rerun-" + REGIME)
        .start(() -> {
          try {
            runner.run(dated, Trigger.MANUAL);
          } catch (RuntimeException e) {
            log.warn("Re-run of {} for {} to {} failed: {}", REGIME, from, to, e.getMessage());
          }
        });
    return "Started.";
  }

  /** The same job, lease and history, for a window somebody chose. */
  private record Dated(ScheduledJob job, JobWindow window) implements ScheduledJob {
    @Override
    public String name() {
      return job.name();
    }

    @Override
    public String lockKey() {
      return job.lockKey();
    }

    @Override
    public Optional<String> refusal(java.time.Instant now) {
      return job.refusal(now);
    }

    @Override
    public Optional<JobWindow> plan(Optional<LocalDate> lastSucceeded) {
      return Optional.of(window);
    }

    @Override
    public JobOutcome execute(JobWindow w) {
      return job.execute(w);
    }
  }
}
