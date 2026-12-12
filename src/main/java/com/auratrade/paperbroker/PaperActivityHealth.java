package com.auratrade.paperbroker;

import com.auratrade.marketdata.UpstoxMarketDataFeedClient;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.time.MarketZones;
import java.time.Clock;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

/** Combines account evidence with explicitly labelled platform scheduler and quote-feed status. */
@Component
public final class PaperActivityHealth {
  public record Status(
      String accountStatus,
      String strategy,
      Instant lastEvaluationAt,
      String lastEvaluationSession,
      String schedulerStatus,
      Instant nextScheduledCheck,
      Instant lastSchedulerTrigger,
      String lastRunStatus,
      Instant lastRunAt,
      String feedStatus,
      Instant lastFeedTick) {}

  private final AuditLog audit;
  private final PaperRepository accounts;
  private final JobRunRepository runs;
  private final JobRunner runner;
  private final ObjectProvider<UpstoxMarketDataFeedClient> feed;
  private final Clock clock;
  private final boolean jobsEnabled;
  private final List<CronExpression> schedules;

  PaperActivityHealth(
      AuditLog audit,
      PaperRepository accounts,
      JobRunRepository runs,
      JobRunner runner,
      ObjectProvider<UpstoxMarketDataFeedClient> feed,
      Clock clock,
      @Value("${auratrade.jobs.enabled:false}") boolean jobsEnabled,
      @Value(PaperTradingJob.CRON) String evening,
      @Value(PaperTradingJob.MORNING_CRON) String morning) {
    this.audit = audit;
    this.accounts = accounts;
    this.runs = runs;
    this.runner = runner;
    this.feed = feed;
    this.clock = clock;
    this.jobsEnabled = jobsEnabled;
    this.schedules =
        List.of(evening, morning).stream()
            .filter(cron -> !"-".equals(cron))
            .map(CronExpression::parse)
            .toList();
  }

  public Status read(long accountId) {
    Instant now = clock.instant();
    var account = accounts.account(accountId).orElseThrow();
    var evaluation = audit.latestPaperEvaluation(accountId, now).orElse(null);
    var run = runs.latest(PaperTradingJob.NAME).orElse(null);
    var trigger = runner.lastTriggers().get(PaperTradingJob.NAME);
    var feedClient = feed.getIfAvailable();
    var quoteFeed = feedClient == null ? null : feedClient.status();
    String scheduler =
        runner.isRunningHere(PaperTradingJob.NAME)
            ? "RUNNING"
            : jobsEnabled && !schedules.isEmpty() ? "SCHEDULED" : "DISABLED";
    return new Status(
        account.status(),
        account.screen(),
        evaluation == null ? null : evaluation.at(),
        evaluation == null ? null : text(evaluation.details().get("session")),
        scheduler,
        nextCheck(now),
        trigger == null ? null : trigger.at(),
        run == null ? "UNAVAILABLE" : run.status().name(),
        run == null ? null : run.finishedAt() == null ? run.startedAt() : run.finishedAt(),
        quoteFeed == null ? "UNAVAILABLE" : quoteFeed.state(),
        quoteFeed == null ? null : quoteFeed.lastTickAt());
  }

  private Instant nextCheck(Instant now) {
    if (!jobsEnabled) {
      return null;
    }
    ZonedDateTime local = now.atZone(MarketZones.IST);
    return schedules.stream()
        .map(cron -> cron.next(local))
        .filter(Objects::nonNull)
        .map(ZonedDateTime::toInstant)
        .min(Instant::compareTo)
        .orElse(null);
  }

  private static String text(Object value) {
    return value instanceof String text ? text : null;
  }
}
