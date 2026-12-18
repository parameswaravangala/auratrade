package com.auratrade.news;

import com.auratrade.news.OfficialRssAdapter.Publisher;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.externalfetch.ExternalFetchGate;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FeedMonitoring {
  public record Feed(
      String id,
      String name,
      String type,
      String region,
      String readiness,
      String health,
      boolean controllable,
      Boolean enabled,
      Integer intervalMinutes,
      OffsetDateTime lastAttempt,
      OffsetDateTime lastSuccess,
      OffsetDateTime retryAt,
      OffsetDateTime lastEventSeen,
      OffsetDateTime latestAvailableAt,
      Integer observedCount,
      Integer newCount,
      long storedCount,
      long quarantinedCount,
      String sourceReference) {}

  private final JdbcClient jdbc;
  private final OfficialRssCollector collector;
  private final AuditLog audit;
  private final List<String> allowed;
  private final ExternalFetchGate gate;

  public FeedMonitoring(
      JdbcClient jdbc,
      OfficialRssCollector collector,
      AuditLog audit,
      @Value("${auratrade.news.feed-monitor.allowed-sources:}") String allowed,
      ExternalFetchGate gate) {
    this.jdbc = jdbc;
    this.collector = collector;
    this.audit = audit;
    this.allowed = java.util.Arrays.stream(allowed.split(",")).map(String::strip).toList();
    this.gate = gate;
  }

  @Transactional
  public Feed configure(Publisher feed, boolean enabled, int intervalMinutes, String actor) {
    if (enabled && !allowed.contains(feed.name())) {
      throw new IllegalStateException("Scheduled collection is not configured for this source");
    }
    if (intervalMinutes < 15 || intervalMinutes > 1440) {
      throw new IllegalArgumentException("Poll interval must be between 15 minutes and 24 hours");
    }
    int changed =
        jdbc.sql(
                """
                update intelligence_feed_monitor set enabled = :enabled, interval_minutes = :interval
                where feed_id = :feed and (enabled, interval_minutes) is distinct from (:enabled, :interval)
                """)
            .param("enabled", enabled)
            .param("interval", intervalMinutes)
            .param("feed", feed.name())
            .update();
    if (changed != 0) {
      audit.record(
          actor,
          "INTELLIGENCE_FEED_CONFIGURED",
          "INTELLIGENCE_FEED",
          feed.name(),
          null,
          AuditLog.details("enabled", enabled, "intervalMinutes", intervalMinutes));
    }
    return readRss(feed);
  }

  public Feed runNow(Publisher feed, String actor) {
    gate.require("Feed collection");
    if (!allowed.contains(feed.name())) {
      throw new IllegalStateException("Collection is not configured for this source");
    }
    poll(feed, actor, true);
    return readRss(feed);
  }

  @Scheduled(fixedDelay = 60_000)
  void pollDue() {
    if (!gate.enabled()) {
      return;
    }
    for (Publisher feed : Publisher.values()) {
      if (allowed.contains(feed.name())) {
        poll(feed, "system", false);
      }
    }
  }

  private void poll(Publisher feed, String actor, boolean manual) {
    UUID lease = UUID.randomUUID();
    int acquired =
        jdbc.sql(
                """
                update intelligence_feed_monitor
                set last_attempt = now(), last_outcome = 'RUNNING', lease_token = :lease,
                    lease_until = now() + interval '2 minutes'
                where feed_id = :feed
                  and (lease_until is null or lease_until <= now())
                  and (retry_at is null or retry_at <= now())
                  and (last_attempt is null or last_attempt <= now() - interval '1 minute')
                  and (:manual or (enabled and (last_attempt is null
                         or last_attempt <= now() - make_interval(mins => interval_minutes))))
                """)
            .param("lease", lease)
            .param("feed", feed.name())
            .param("manual", manual)
            .update();
    if (acquired == 0) {
      if (manual) {
        throw new IllegalStateException("This feed is already running or is waiting to retry");
      }
      return;
    }
    String outcome = "FAILED";
    Integer observed = null;
    Integer added = null;
    OffsetDateTime retry = null;
    try {
      var rows = collector.collect(feed);
      observed = rows.size();
      added = (int) rows.stream().filter(row -> row.eventCreated()).count();
      outcome = "OK";
    } catch (OfficialRssCollector.RateLimited limited) {
      outcome = "RATE_LIMITED";
      retry = limited.retryAt();
    } catch (IOException | IllegalArgumentException unavailable) {
      // Fail closed. Do not put provider response bodies or credentials in the inventory.
    } finally {
      jdbc.sql(
              """
              update intelligence_feed_monitor
              set last_outcome = :outcome, last_success = case when :outcome = 'OK' then now() else last_success end,
                  observed_count = :observed, new_count = :added, retry_at = :retry,
                  lease_token = null, lease_until = null
              where feed_id = :feed and lease_token = :lease
              """)
          .param("outcome", outcome)
          .param("observed", observed)
          .param("added", added)
          .param("retry", retry)
          .param("feed", feed.name())
          .param("lease", lease)
          .update();
      if (manual) {
        audit.record(
            actor,
            "INTELLIGENCE_FEED_POLLED",
            "INTELLIGENCE_FEED",
            feed.name(),
            null,
            AuditLog.details("outcome", outcome, "observed", observed, "new", added));
      }
    }
  }

  public List<Feed> inventory() {
    var rows = new ArrayList<Feed>();
    for (Publisher publisher : Publisher.values()) {
      rows.add(readRss(publisher));
    }
    rows.add(
        candidate(
            "MOSPI_CPI",
            "MoSPI e-Sankhyiki CPI",
            "Macro",
            "India",
            "ON_DEMAND",
            MospiCpiSource.SOURCE_URL));
    rows.add(
        candidate(
            "WORLD_BANK",
            "World Bank Indicators",
            "Macro",
            "Global",
            "PENDING",
            "https://datahelpdesk.worldbank.org/knowledgebase/articles/889392"));
    rows.add(
        candidate(
            "GDELT",
            "GDELT DOC",
            "Financial news discovery",
            "Global",
            "PENDING",
            "https://gdeltproject.org/data.html"));
    return List.copyOf(rows);
  }

  private Feed readRss(Publisher publisher) {
    return jdbc.sql(
            """
            select m.*, s.last_seen, s.latest_available, s.stored, s.quarantined,
                   case
                     when last_outcome = 'RUNNING' and lease_until > now() then 'RUNNING'
                     when last_outcome = 'RUNNING' then 'FAILED'
                     when last_outcome = 'RATE_LIMITED' and retry_at > now() then 'RATE_LIMITED'
                     when last_outcome = 'FAILED' then 'FAILED'
                     when last_attempt is null then 'NEVER_RUN'
                     when not enabled then 'PAUSED'
                     when last_success is null
                       or last_success < now() - make_interval(mins => 2 * interval_minutes)
                       then 'STALE'
                     else 'OK'
                   end as health
            from intelligence_feed_monitor m
            cross join lateral (
              select max(source_seen_at) as last_seen,
                     max(source_available_at) filter (where ingestion_status = 'NORMALIZED') as latest_available,
                     count(*) as stored, count(*) filter (where ingestion_status = 'QUARANTINED') as quarantined
              from market_intelligence_source_document where source_name = :sourceName
            ) s
            where m.feed_id = :feedId
            """)
        .param("sourceName", publisher.sourceName())
        .param("feedId", publisher.name())
        .query((rs, row) ->
            new Feed(
                publisher.name(),
                publisher.sourceName(),
                publisher.exchange() ? "Exchange RSS" : "Official RSS",
                "India",
                "CONNECTED",
                rs.getString("health"),
                allowed.contains(publisher.name()),
                rs.getBoolean("enabled"),
                rs.getInt("interval_minutes"),
                rs.getObject("last_attempt", OffsetDateTime.class),
                rs.getObject("last_success", OffsetDateTime.class),
                rs.getObject("retry_at", OffsetDateTime.class),
                rs.getObject("last_seen", OffsetDateTime.class),
                rs.getObject("latest_available", OffsetDateTime.class),
                rs.getObject("observed_count", Integer.class),
                rs.getObject("new_count", Integer.class),
                rs.getLong("stored"),
                rs.getLong("quarantined"),
                publisher.sourceReference()))
        .single();
  }

  private static Feed candidate(
      String id, String name, String type, String region, String readiness, String reference) {
    return new Feed(
        id,
        name,
        type,
        region,
        readiness,
        "UNMEASURED",
        false,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        0,
        0,
        reference);
  }
}
