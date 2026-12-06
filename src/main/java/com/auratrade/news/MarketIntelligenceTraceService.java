package com.auratrade.news;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Summarizes comparable observations without substituting timestamps for gaps. */
@Service
public class MarketIntelligenceTraceService {

  public record Latency(
      String source,
      String eventType,
      String stage,
      long samples,
      long missing,
      long invalid,
      Double p50Ms,
      Double p95Ms,
      Double p99Ms) {}

  private final JdbcClient jdbc;

  MarketIntelligenceTraceService(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Last 24 hours of persisted event observations, grouped by source, event type and stage. */
  public List<Latency> recentLatency() {
    return jdbc.sql(
            """
            with observations as (
              select s.source_name, e.event_type, stage.name,
                     extract(epoch from (stage.ended - stage.started)) * 1000 as elapsed_ms
              from market_intelligence_event e
              join market_intelligence_source_document s on s.id = e.source_document_id
              cross join lateral (values
                ('PUBLICATION_TO_DETECTION', e.published_at, s.source_seen_at),
                ('AVAILABILITY_TO_DETECTION', e.source_available_at, s.source_seen_at),
                ('DETECTION_TO_RECORDED', s.source_seen_at, e.ingestion_recorded_at),
                ('INGESTION_TO_RECORDED', e.ingestion_started_at, e.ingestion_recorded_at)
              ) stage(name, started, ended)
              where e.created_at >= now() - interval '24 hours'
            )
            select source_name, event_type, name,
                   count(*) filter (where elapsed_ms >= 0) as samples,
                   count(*) filter (where elapsed_ms is null) as missing,
                   count(*) filter (where elapsed_ms < 0) as invalid,
                   percentile_cont(0.50) within group (order by elapsed_ms)
                     filter (where elapsed_ms >= 0) as p50,
                   percentile_cont(0.95) within group (order by elapsed_ms)
                     filter (where elapsed_ms >= 0) as p95,
                   percentile_cont(0.99) within group (order by elapsed_ms)
                     filter (where elapsed_ms >= 0) as p99
            from observations
            group by source_name, event_type, name
            order by source_name, event_type, name
            """)
        .query((rs, rowNum) ->
            new Latency(
                rs.getString("source_name"),
                rs.getString("event_type"),
                rs.getString("name"),
                rs.getLong("samples"),
                rs.getLong("missing"),
                rs.getLong("invalid"),
                rs.getObject("p50", Double.class),
                rs.getObject("p95", Double.class),
                rs.getObject("p99", Double.class)))
        .list();
  }
}
