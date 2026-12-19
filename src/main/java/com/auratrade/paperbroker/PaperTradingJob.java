package com.auratrade.paperbroker;

import com.auratrade.marketdata.EodCandleJob;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.autonomy.AutonomySwitches;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.ScheduledJob;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Runs paper trading each evening after the EOD candles (ADR 0024). A session is processed only
 * after the EOD job has completed it (SUCCEEDED or PARTIAL), so the screen never runs on a
 * half-loaded day. Owes every trading day after the last completed one up to that point, processed
 * in date order for every due account; a missed evening is caught up and its proposals simply
 * expire, since nobody approved them.
 */
public class PaperTradingJob implements ScheduledJob {

  static final String NAME = "paper-trading";

  /** The name used while the paper-test scope is on (OM-27). */
  static final String SCOPED_NAME = "paper-trading-test";

  /** Schedule (IST), used by the @Scheduled trigger and the jobs dashboard (ADR 0080). */
  public static final String CRON = "${auratrade.jobs.paper-trading.cron:0 15,45 20-23 * * *}";

  /** The morning run (IST), before the 09:15 decision deadline. */
  public static final String MORNING_CRON =
      "${auratrade.jobs.paper-trading.morning-cron:0 0 9 * * MON-FRI}";

  private final PaperTradingService paper;
  private final TradingCalendar calendar;
  private final JobRunRepository runs;
  private final AutonomySwitches autonomy;
  private final PaperTestScope scope;

  PaperTradingJob(
      PaperTradingService paper,
      TradingCalendar calendar,
      JobRunRepository runs,
      AutonomySwitches autonomy,
      PaperTestScope scope) {
    this.paper = paper;
    this.calendar = calendar;
    this.runs = runs;
    this.autonomy = autonomy;
    this.scope = scope;
  }

  @Override
  public String name() {
    // OM-27: a scoped run keeps its own run history and watermark, so it never moves the normal
    // job's catch-up. While the scope is on, the normal job is not run.
    return scope.enabled() ? SCOPED_NAME : NAME;
  }

  /**
   * OM-27 Phase B, before any lease: while the scope is on, refuse any instant outside the window
   * (exact start and end), and when the trading calendar does not cover the window's years (it must
   * never guess).
   */
  @Override
  public Optional<String> refusal(java.time.Instant now) {
    if (!scope.enabled()) {
      return Optional.empty();
    }
    // OM-27: at instant precision, so a run on the first or last day is refused outside the hours.
    if (!scope.containsInstant(now)) {
      return Optional.of(
          now.isBefore(scope.startsAt())
              ? "paper-test window starts at " + scope.startsAt()
              : "paper-test window ended at " + scope.endsAt());
    }
    if (!paper.accountExists(scope.accountId())) {
      return Optional.of("the scoped paper account does not exist");
    }
    if (!paper.paperTestEligible(scope.accountId())) {
      return Optional.of("the scoped account has no paper-test eligibility marker");
    }
    if (!calendar.covers(scope.from().getYear()) || !calendar.covers(scope.to().getYear())) {
      return Optional.of("the trading calendar does not cover the paper-test window");
    }
    return Optional.empty();
  }

  /** Shares the ordinary job's lease, so the scoped run and the ordinary run exclude each other. */
  @Override
  public String lockKey() {
    return NAME;
  }

  @Override
  public String purpose() {
    return "Fills approved paper orders at the open, then proposes exits and new entries, for each session the EOD job completed.";
  }

  @Override
  public String cron() {
    return CRON;
  }

  @Override
  public String otherTriggers() {
    return "and at 09:00 IST on weekdays, and after the startup catch-up";
  }

  @Override
  public Optional<JobWindow> plan(Optional<LocalDate> lastCompleted) {
    Optional<LocalDate> eodDone = runs.lastCompletedWindowEnd(EodCandleJob.NAME);
    if (eodDone.isEmpty()) {
      return Optional.empty(); // no completed EOD run yet: nothing is safe to process
    }
    LocalDate latest = eodDone.get();
    if (scope.enabled()) {
      // Scoped test (OM-27): the watermark is not used. Each account's own lastProcessed decides
      // what is due (see execute), so a session that waited for the Radar ranking stays due and is
      // retried on every later run, whatever the watermark says. The window only spans the scope.
      var bounded = scope.restrict(scope.from(), latest);
      if (bounded.isEmpty()) {
        return Optional.empty();
      }
      LocalDate[] w = bounded.get();
      if (w[0].isAfter(w[1])) {
        return Optional.empty();
      }
      return Optional.of(new JobWindow(w[0], w[1]));
    }
    LocalDate from = lastCompleted.map(calendar::nextTradingDay).orElse(latest);
    // An account that waited for the Radar ranking is still owed its session (healed on rerun).
    Optional<LocalDate> owed = paper.earliestOwed();
    if (owed.isPresent() && owed.get().isBefore(from)) {
      from = owed.get();
    }
    if (from.isAfter(latest)) {
      return Optional.empty();
    }
    return Optional.of(new JobWindow(from, latest));
  }

  @Override
  public JobOutcome execute(JobWindow window) {
    // OM-27: refuse an out-of-scope window before any calendar, repository or provider work.
    if (!scope.covers(window.from(), window.to())) {
      throw new IllegalStateException(
          "paper-test window " + window.from() + ".." + window.to() + " is outside the scope");
    }
    int ok = 0;
    int waitingDays = 0;
    StringBuilder detail = new StringBuilder();
    java.util.Set<Long> waiting = new java.util.HashSet<>();
    List<LocalDate> days = calendar.tradingDaysBetween(window.from(), window.to());
    for (LocalDate d : days) {
      for (var account : paper.due(d)) {
        if (!scope.includes(account.id())) {
          continue; // OM-27: outside the opted-in scope, never processed
        }
        if (waiting.contains(account.id())) {
          continue;
        }
        if (paper.waitingForRadar(account.id(), d)) {
          // Sessions are processed in order: this account waits for the ranking (the
          // discovery-ranking job, 20:10 IST) and is processed on a later run of this job.
          waiting.add(account.id());
          waitingDays++;
          detail.append(
              String.format(
                  "%s #%d: waiting for the Radar ranking of this session. ", d, account.id()));
          continue;
        }
        var r = paper.process(account.id(), d);
        // ADR 0076: an autonomous account approves its own proposals, inside the usual window.
        int autoApproved =
            scope.allowsAutoApproval() && autonomy.isAutonomous(account.id())
                ? paper.autoApprove(account.id())
                : -1;
        ok++;
        detail.append(
            String.format(
                "%s #%d: %d filled, %d unfilled, %d expired, %d exits and %d entries proposed,"
                    + " %d possible corporate actions to review%s%s. ",
                d,
                r.accountId(),
                r.filled(),
                r.unfilled(),
                r.expired(),
                r.exitsProposed(),
                r.entriesProposed(),
                r.reviewsOpened(),
                autoApproved < 0 ? "" : ", " + autoApproved + " approved automatically",
                r.note() == null ? "" : " (" + r.note() + ")"));
      }
    }
    // A session still waiting on the Radar ranking is not a clean success (OM-27 review).
    return new JobOutcome(
        ok, waitingDays, detail.isEmpty() ? "no active paper accounts" : detail.toString().trim());
  }
}
