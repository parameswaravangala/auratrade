package com.auratrade.news;

import com.auratrade.news.OfficialRssAdapter.Publisher;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.jobs.ScheduledJob;
import com.auratrade.platform.time.MarketZones;
import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Optional bounded polling of the fixed public exchange RSS endpoints. */
@Component
@ConditionalOnProperty(name = "auratrade.news.exchange-poll.enabled", havingValue = "true")
final class ExchangeRssPollJob implements ScheduledJob {
  private static final Logger log = LoggerFactory.getLogger(ExchangeRssPollJob.class);
  private static final String CRON = "${auratrade.news.exchange-poll.cron:0 */30 * * * *}";
  private static final List<Publisher> FEEDS =
      List.of(
          Publisher.NSE_ANNOUNCEMENTS,
          Publisher.NSE_RESULTS,
          Publisher.NSE_ACTIONS,
          Publisher.BSE_ANNOUNCEMENTS);

  private final OfficialRssCollector collector;
  private final JobRunner runner;
  private final Clock clock;

  ExchangeRssPollJob(OfficialRssCollector collector, JobRunner runner, Clock clock) {
    this.collector = collector;
    this.runner = runner;
    this.clock = clock;
  }

  @Scheduled(cron = CRON, zone = "Asia/Kolkata")
  void poll() {
    runner.run(this, Trigger.SCHEDULE);
  }

  @Override
  public String name() {
    return "exchange-rss-poll";
  }

  @Override
  public String purpose() {
    return "Collect public NSE and BSE announcement RSS snapshots";
  }

  @Override
  public String cron() {
    return CRON;
  }

  @Override
  public Optional<JobWindow> plan(Optional<LocalDate> lastSucceeded) {
    LocalDate today = LocalDate.now(clock.withZone(MarketZones.IST));
    return Optional.of(new JobWindow(today, today));
  }

  @Override
  public JobOutcome execute(JobWindow window) {
    var statuses = new ArrayList<String>();
    int failed = 0;
    for (Publisher feed : FEEDS) {
      try {
        var rows = collector.collect(feed);
        long added = rows.stream().filter(row -> row.eventCreated()).count();
        statuses.add(feed.name() + " observed=" + rows.size() + " new=" + added);
      } catch (IOException | IllegalArgumentException unavailable) {
        failed++;
        log.warn("{} could not be read: {}", feed, unavailable.toString());
        statuses.add(feed.name() + " failed (" + unavailable.getClass().getSimpleName() + ")");
      }
    }
    if (failed == FEEDS.size()) {
      throw new IllegalStateException(String.join(", ", statuses));
    }
    return new JobOutcome(FEEDS.size() - failed, failed, String.join(", ", statuses));
  }
}
