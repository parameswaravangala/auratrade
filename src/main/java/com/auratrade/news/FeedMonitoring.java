package com.auratrade.news;

import com.auratrade.news.OfficialRssAdapter.Publisher;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class FeedMonitoring {
  public record Feed(
      String id,
      String name,
      String type,
      String region,
      String readiness,
      String health,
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

  public FeedMonitoring(JdbcClient jdbc) {
    this.jdbc = jdbc;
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
