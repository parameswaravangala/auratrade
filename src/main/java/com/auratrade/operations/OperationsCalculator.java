package com.auratrade.operations;

import com.auratrade.operations.JobsDashboard.ExecutionJobView;
import com.auratrade.operations.JobsDashboard.JobStatus;
import com.auratrade.operations.JobsDashboard.ScheduledJobView;
import com.auratrade.operations.OperationsOverview.ActiveJob;
import com.auratrade.operations.OperationsOverview.Alert;
import com.auratrade.operations.OperationsOverview.Check;
import com.auratrade.operations.OperationsOverview.Counts;
import com.auratrade.operations.OperationsOverview.Event;
import com.auratrade.operations.OperationsOverview.Level;
import com.auratrade.operations.OperationsOverview.PipelineStep;
import com.auratrade.operations.OperationsOverview.Resource;
import com.auratrade.operations.OperationsOverview.Service;
import com.auratrade.operations.OperationsOverview.Status;
import com.auratrade.platform.jobs.JobRunRepository.JobRun;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Builds the Operations Center read model (ADR 0082) from the jobs dashboard, today's runs and the
 * measured services and resources. Pure: no I/O, no clock of its own.
 */
final class OperationsCalculator {

  /**
   * The nightly chain in the order each job waits for the one before: instruments, the day's bars,
   * split adjustments, the stored ranking, then the paper accounts and the watchlists.
   */
  static final List<String> CHAIN =
      List.of(
          "instrument-master",
          "eod-candles",
          "price-adjustments",
          "regime-current",
          "discovery-ranking",
          "paper-trading",
          "shadow-paper",
          "watchlist-auto");

  static final int TIMELINE = 40;
  static final int ACTIVE = 6;
  static final Duration EXECUTION_ALERT_WINDOW = Duration.ofHours(24);
  private static final Set<String> ACTIVE_EXECUTION = Set.of("QUEUED", "RUNNING");

  private OperationsCalculator() {}

  /** What the probes measured, so the calculator stays pure. */
  record Inputs(
      Instant now,
      ZoneId zone,
      JobsDashboard jobs,
      List<JobRun> runsToday,
      List<Service> services,
      List<Check> serviceChecks,
      List<Resource> resources,
      String calendarWarning,
      String backfillJob,
      List<Alert> sourceAlerts) {}

  static OperationsOverview build(Inputs in) {
    LocalDate day = in.now().atZone(in.zone()).toLocalDate();
    Map<String, ScheduledJobView> byName =
        in.jobs().jobs().stream()
            .collect(Collectors.toMap(ScheduledJobView::name, Function.identity()));

    List<Check> checks = new ArrayList<>();
    for (ScheduledJobView j : in.jobs().jobs()) {
      checks.add(jobCheck(j));
    }
    checks.add(
        new Check(
            "Job schedules",
            in.jobs().schedulesEnabled() ? Level.OK : Level.OFF,
            in.jobs().schedulesEnabled()
                ? "on in this process"
                : "off in this process; jobs run only when started by hand"));
    checks.add(
        in.calendarWarning() == null
            ? new Check("Trading calendar", Level.OK, "covers this year and next")
            : new Check("Trading calendar", Level.WARN, in.calendarWarning()));
    List<ExecutionJobView> failedExecutions =
        in.jobs().executions().stream()
            .filter(e -> "FAILED".equals(e.status()))
            .filter(e -> within(e.finishedAt(), in.now(), EXECUTION_ALERT_WINDOW))
            .toList();
    checks.add(
        failedExecutions.isEmpty()
            ? new Check("Long runs", Level.OK, "none failed in the last 24 hours")
            : new Check(
                "Long runs", Level.WARN, failedExecutions.size() + " failed in the last 24 hours"));
    checks.addAll(in.serviceChecks());

    int ok = (int) checks.stream().filter(c -> c.level() == Level.OK).count();
    int total = (int) checks.stream().filter(c -> c.level() != Level.OFF).count();
    long failing = checks.stream().filter(c -> c.level() == Level.FAIL).count();
    long warning = checks.stream().filter(c -> c.level() == Level.WARN).count();
    Status status = failing > 0 ? Status.FAILING : warning > 0 ? Status.ATTENTION : Status.HEALTHY;
    String headline =
        switch (status) {
          case HEALTHY -> "Healthy";
          case ATTENTION -> "Healthy, " + warning + " to look at";
          case FAILING ->
              failing + " failing" + (warning > 0 ? ", " + warning + " to look at" : "");
        };

    List<JobRun> scheduledToday = in.runsToday();
    int running =
        (int) in.jobs().jobs().stream().filter(j -> j.status() == JobStatus.RUNNING).count();
    int runningExec =
        (int)
            in.jobs().executions().stream()
                .filter(e -> ACTIVE_EXECUTION.contains(e.status()))
                .count();
    int executionsToday =
        (int)
            in.jobs().executions().stream()
                .filter(e -> sameDay(e.createdAt(), day, in.zone()))
                .count();
    Counts counts =
        new Counts(
            running + runningExec,
            scheduledToday.size(),
            (int)
                scheduledToday.stream()
                    .filter(r ->
                        r.status().name().equals("SUCCEEDED")
                            || r.status().name().equals("PARTIAL"))
                    .count(),
            (int) scheduledToday.stream().filter(r -> r.status().name().equals("FAILED")).count(),
            executionsToday);

    List<PipelineStep> pipeline =
        CHAIN.stream()
            .map(byName::get)
            .filter(Objects::nonNull)
            .map(j -> step(j, day, in.zone()))
            .toList();

    return new OperationsOverview(
        in.now(),
        day,
        status,
        headline,
        ok,
        total,
        checks,
        counts,
        pipeline,
        active(in),
        alerts(in, day, failedExecutions),
        timeline(in, day),
        in.services(),
        in.resources(),
        List.of(
            "The status counts named checks; it is not a score.",
            "Resource samples are kept in this process only and start again after a restart."));
  }

  static Level level(JobStatus s) {
    return switch (s) {
      case SUCCEEDED, RUNNING -> Level.OK;
      case PARTIAL, SKIPPED, WAITING_ON_LOCK -> Level.WARN;
      case FAILED, STALE -> Level.FAIL;
      case DISABLED -> Level.OFF;
      case NEVER_RAN -> Level.INFO;
    };
  }

  private static Check jobCheck(ScheduledJobView j) {
    if (j.owed().error() != null) {
      return new Check(j.name(), Level.FAIL, "cannot plan: " + j.owed().error());
    }
    Level lastRun =
        j.lastRun() == null
            ? Level.INFO
            : switch (j.lastRun().status()) {
              case "SUCCEEDED" -> Level.OK;
              case "PARTIAL" -> Level.WARN;
              case "FAILED" -> Level.FAIL;
              default -> Level.OK;
            };
    Level l = j.status() == JobStatus.DISABLED ? lastRun : level(j.status());
    if (l == Level.INFO) {
      return new Check(j.name(), Level.OFF, "has not run yet");
    }
    String detail =
        j.statusDetail() != null
            ? j.statusDetail()
            : j.lastRun() == null ? "no run recorded" : "last run " + j.lastRun().status();
    return new Check(j.name(), l, detail);
  }

  private static PipelineStep step(ScheduledJobView j, LocalDate day, ZoneId zone) {
    var last = j.running() != null ? j.running() : j.lastRun();
    Level l =
        j.status() == JobStatus.DISABLED
            ? (last == null
                ? Level.OFF
                : switch (last.status()) {
                  case "FAILED" -> Level.FAIL;
                  case "PARTIAL" -> Level.WARN;
                  default -> Level.OK;
                })
            : level(j.status());
    return new PipelineStep(
        j.name(),
        j.purpose(),
        l,
        j.status().name(),
        j.schedule().words(),
        j.schedule().nextRun(),
        last == null ? null : last.startedAt(),
        last == null ? null : last.seconds(),
        last == null ? null : last.itemsOk(),
        last == null ? null : last.itemsFailed(),
        last == null ? null : last.detail(),
        j.coveredThrough(),
        last != null && sameDay(last.startedAt(), day, zone));
  }

  private static List<ActiveJob> active(Inputs in) {
    List<ActiveJob> out = new ArrayList<>();
    for (ScheduledJobView j : in.jobs().jobs()) {
      if (j.running() != null) {
        out.add(
            new ActiveJob(
                "SCHEDULED",
                j.name(),
                j.purpose(),
                Level.OK,
                "RUNNING",
                j.progress(),
                j.running().startedAt(),
                j.running().seconds()));
      }
    }
    for (ExecutionJobView e : in.jobs().executions()) {
      if (ACTIVE_EXECUTION.contains(e.status())) {
        out.add(
            new ActiveJob(
                "EXECUTION",
                e.displayName(),
                e.stageNumber() == null
                    ? e.type()
                    : "stage " + e.stageNumber() + " of " + e.stageCount() + ": " + e.stageName(),
                Level.OK,
                e.status(),
                e.stageProgress(),
                e.startedAt() == null ? e.createdAt() : e.startedAt(),
                e.seconds()));
      }
    }
    // Then the most recently finished scheduled runs, to fill the panel.
    in.jobs().jobs().stream()
        .filter(j -> j.running() == null && j.lastRun() != null)
        .sorted(
            Comparator.comparing((ScheduledJobView j) ->
                    j.lastRun().finishedAt() == null
                        ? j.lastRun().startedAt()
                        : j.lastRun().finishedAt())
                .reversed())
        .limit(Math.max(0, ACTIVE - out.size()))
        .forEach(j ->
            out.add(
                new ActiveJob(
                    "SCHEDULED",
                    j.name(),
                    j.purpose(),
                    switch (j.lastRun().status()) {
                      case "FAILED" -> Level.FAIL;
                      case "PARTIAL" -> Level.WARN;
                      default -> Level.OK;
                    },
                    j.lastRun().status(),
                    null,
                    j.lastRun().startedAt(),
                    j.lastRun().seconds())));
    return out;
  }

  private static List<Alert> alerts(
      Inputs in, LocalDate day, List<ExecutionJobView> failedExecutions) {
    List<Alert> out = new ArrayList<>();
    for (ScheduledJobView j : in.jobs().jobs()) {
      if (j.owed().error() != null) {
        out.add(
            new Alert(
                Level.FAIL,
                j.name() + " cannot plan its next run",
                j.owed().error(),
                j.name(),
                in.now()));
      }
      var last = j.lastRun();
      if (j.status() == JobStatus.STALE) {
        out.add(
            new Alert(Level.FAIL, j.name() + " run looks stuck", j.statusDetail(), j.name(), null));
      } else if (last != null && "FAILED".equals(last.status())) {
        out.add(
            new Alert(
                Level.FAIL,
                j.name() + " failed",
                last.detail() == null ? "no detail recorded" : last.detail(),
                j.name(),
                last.finishedAt()));
      } else if (last != null && "PARTIAL".equals(last.status())) {
        out.add(
            new Alert(
                Level.WARN,
                j.name() + " finished with failures",
                last.itemsFailed() + " failed, " + last.itemsOk() + " ok",
                j.name(),
                last.finishedAt()));
      } else if (last != null) {
        in.runsToday().stream()
            .filter(r -> r.jobName().equals(j.name()) && r.status().name().equals("FAILED"))
            .findFirst()
            .ifPresent(r ->
                out.add(
                    new Alert(
                        Level.INFO,
                        j.name() + " failed earlier today, then succeeded",
                        r.detail() == null ? "no detail recorded" : r.detail(),
                        j.name(),
                        r.finishedAt())));
      }
    }
    if (in.calendarWarning() != null) {
      out.add(new Alert(Level.WARN, "Trading calendar", in.calendarWarning(), "calendar", null));
    }
    in.serviceChecks().stream()
        .filter(c ->
            c.name().equals("Regime snapshots") && c.level() != Level.OK && c.level() != Level.OFF)
        .forEach(c ->
            out.add(new Alert(c.level(), "Regime snapshots", c.detail(), "regime-current", null)));
    if (!failedExecutions.isEmpty()) {
      ExecutionJobView latest = failedExecutions.getFirst();
      out.add(
          new Alert(
              Level.WARN,
              failedExecutions.size()
                  + " long run"
                  + (failedExecutions.size() == 1 ? "" : "s")
                  + " failed in the last 24 hours",
              latest.displayName() + ": " + (latest.error() == null ? "no detail" : latest.error()),
              "executions",
              latest.finishedAt()));
    }
    long withErrors =
        in.jobs().backfills().open().stream().filter(b -> b.lastError() != null).count();
    if (withErrors > 0) {
      out.add(
          new Alert(
              Level.INFO,
              withErrors
                  + " open backfill request"
                  + (withErrors == 1 ? " has" : "s have")
                  + " failed items",
              "Failed items are skipped; the rest carry on.",
              in.backfillJob(),
              null));
    }
    out.addAll(in.sourceAlerts());
    for (Service s : in.services()) {
      // The calendar already has its own alert above.
      if ((s.level() == Level.FAIL || s.level() == Level.WARN)
          && !s.name().equals("Trading calendar")) {
        out.add(new Alert(s.level(), s.name() + ": " + s.state(), s.detail(), "service", null));
      }
    }
    out.sort(Comparator.comparing((Alert a) -> a.level().ordinal()).reversed());
    return List.copyOf(out);
  }

  private static List<Event> timeline(Inputs in, LocalDate day) {
    List<Event> out = new ArrayList<>();
    int backfillBatches = 0;
    long backfillItems = 0;
    Instant lastBackfill = null;
    for (JobRun r : in.runsToday()) {
      String s = r.status().name();
      if (r.jobName().equals(in.backfillJob()) && s.equals("SUCCEEDED")) {
        backfillBatches++;
        backfillItems += r.itemsOk();
        if (lastBackfill == null) {
          lastBackfill = r.finishedAt() == null ? r.startedAt() : r.finishedAt();
        }
        continue;
      }
      Instant at = r.finishedAt() == null ? r.startedAt() : r.finishedAt();
      String took =
          r.finishedAt() == null
              ? ""
              : " in " + seconds(Duration.between(r.startedAt(), r.finishedAt()).toSeconds());
      String text =
          switch (s) {
            case "RUNNING" -> r.jobName() + " started (" + lower(r.trigger().name()) + ")";
            case "FAILED" ->
                r.jobName() + " failed" + took + (r.detail() == null ? "" : ": " + r.detail());
            case "PARTIAL" ->
                r.jobName()
                    + " finished with "
                    + r.itemsFailed()
                    + " failed, "
                    + r.itemsOk()
                    + " ok"
                    + took;
            default -> r.jobName() + " succeeded" + took + ", " + r.itemsOk() + " ok";
          };
      Level l =
          switch (s) {
            case "FAILED" -> Level.FAIL;
            case "PARTIAL" -> Level.WARN;
            case "RUNNING" -> Level.INFO;
            default -> Level.OK;
          };
      out.add(new Event(at, l, r.jobName(), text));
    }
    if (backfillBatches > 0) {
      out.add(
          new Event(
              lastBackfill,
              Level.OK,
              in.backfillJob(),
              in.backfillJob()
                  + ": "
                  + backfillBatches
                  + " batch"
                  + (backfillBatches == 1 ? "" : "es")
                  + " today, "
                  + backfillItems
                  + " items"));
    }
    for (ExecutionJobView e : in.jobs().executions()) {
      if (sameDay(e.createdAt(), day, in.zone())) {
        out.add(new Event(e.createdAt(), Level.INFO, "executions", e.displayName() + " submitted"));
      }
      if (e.finishedAt() != null && sameDay(e.finishedAt(), day, in.zone())) {
        Level l =
            switch (e.status()) {
              case "FAILED" -> Level.FAIL;
              case "CANCELLED" -> Level.WARN;
              default -> Level.OK;
            };
        out.add(
            new Event(
                e.finishedAt(),
                l,
                "executions",
                e.displayName()
                    + " "
                    + lower(e.status())
                    + (e.error() == null ? "" : ": " + e.error())));
      }
    }
    out.sort(Comparator.comparing(Event::at, Comparator.nullsLast(Comparator.reverseOrder())));
    return out.size() > TIMELINE ? List.copyOf(out.subList(0, TIMELINE)) : List.copyOf(out);
  }

  private static boolean sameDay(Instant at, LocalDate day, ZoneId zone) {
    return at != null && at.atZone(zone).toLocalDate().equals(day);
  }

  private static boolean within(Instant at, Instant now, Duration window) {
    return at != null && !at.isBefore(now.minus(window));
  }

  private static String lower(String s) {
    return s.toLowerCase(java.util.Locale.ROOT);
  }

  static String seconds(long s) {
    if (s < 60) {
      return s + " s";
    }
    if (s < 3600) {
      return (s / 60) + " min" + (s % 60 == 0 ? "" : " " + (s % 60) + " s");
    }
    return (s / 3600) + " h " + String.format("%02d", (s % 3600) / 60) + " min";
  }
}
