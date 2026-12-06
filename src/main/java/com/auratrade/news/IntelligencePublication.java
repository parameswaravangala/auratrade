package com.auratrade.news;

import com.auratrade.platform.audit.AuditLog;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IntelligencePublication {
  public enum Mode {
    STRICT,
    PROVISIONAL
  }

  public record Preview(
      UUID traceId,
      String source,
      String sourceUrl,
      String eventType,
      OffsetDateTime publishedAt,
      OffsetDateTime sourceAvailableAt) {}

  private final JdbcClient jdbc;
  private final AuditLog audit;
  private final List<String> approvedSources;

  public IntelligencePublication(
      JdbcClient jdbc,
      AuditLog audit,
      @Value("${auratrade.news.publication.approved-sources:}") String sources) {
    this.jdbc = jdbc;
    this.audit = audit;
    this.approvedSources =
        Arrays.stream(sources.split(","))
            .map(String::strip)
            .filter(source -> !source.isEmpty())
            .distinct()
            .toList();
  }

  public Mode mode() {
    return readMode("");
  }

  boolean canScreenForPreview(String source) {
    return approvedSources.contains(source) && mode() == Mode.PROVISIONAL;
  }

  @Transactional
  public Mode setMode(Mode desired, String actor) {
    Mode prior = readMode(" for update");
    if (prior == desired) {
      return prior;
    }
    jdbc.sql("update intelligence_publication_mode set mode = :mode where singleton")
        .param("mode", desired.name())
        .update();
    audit.record(
        actor,
        "INTELLIGENCE_PUBLICATION_MODE_CHANGED",
        "INTELLIGENCE_PUBLICATION",
        "mode",
        null,
        AuditLog.details("from", prior.name(), "to", desired.name()));
    return desired;
  }

  public List<Preview> previews() {
    if (approvedSources.isEmpty()) {
      return List.of();
    }
    return jdbc.sql(
            """
            select e.trace_id, s.source_name, s.canonical_url, e.event_type,
                   e.published_at, e.source_available_at
            from market_intelligence_event e
            join market_intelligence_source_document s on s.id = e.source_document_id
            join market_intelligence_assessment a on a.event_id = e.id
            where exists (
              select 1 from intelligence_publication_mode
              where singleton and mode = 'PROVISIONAL'
            )
              and s.source_name in (:sources)
              and s.ingestion_status = 'NORMALIZED'
              and a.stage = 'PRELIMINARY'
              and s.source_available_at <= s.source_seen_at
              and e.source_available_at <= s.source_seen_at
              and s.source_seen_at <= now()
              and (e.event_at is null or e.event_at <= now())
              and (e.published_at is null or e.published_at <= now())
              and e.interpretation_status = 'NOT_REQUESTED'
              and not exists (
                select 1 from market_intelligence_shadow_review r where r.event_id = e.id
              )
            order by e.source_available_at desc, e.id desc
            limit 50
            """)
        .param("sources", approvedSources)
        .query((rs, row) ->
            new Preview(
                rs.getObject("trace_id", UUID.class),
                rs.getString("source_name"),
                rs.getString("canonical_url"),
                rs.getString("event_type"),
                rs.getObject("published_at", OffsetDateTime.class),
                rs.getObject("source_available_at", OffsetDateTime.class)))
        .list();
  }

  private Mode readMode(String rowLock) {
    return Mode.valueOf(
        jdbc.sql("select mode from intelligence_publication_mode where singleton" + rowLock)
            .query(String.class)
            .single());
  }
}
