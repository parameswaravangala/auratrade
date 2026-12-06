package com.auratrade.news;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Deterministic intake stage for traced market evidence. Results stay in the research ledger. */
@Service
public class MarketIntelligenceAssessmentService {

  public enum Specialist {
    CORPORATE,
    REGULATORY,
    MACRO,
    GENERAL
  }

  public enum Stage {
    PRELIMINARY,
    QUARANTINED
  }

  public record Assessment(
      long eventId,
      UUID traceId,
      Instant screenedAt,
      Specialist specialist,
      Stage stage,
      String reason) {}

  private final JdbcClient jdbc;
  private final Clock clock;

  MarketIntelligenceAssessmentService(JdbcClient jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  /**
   * Records one stable intake decision. A replay reads the original result, including its timing. A
   * new evidence revision has its own trace ID and can be screened independently.
   */
  @Transactional
  public Assessment screen(UUID traceId) {
    var previous = find(traceId);
    if (previous.isPresent()) {
      return previous.get();
    }
    jdbc.sql(
            """
            with candidate as (
              select e.id,
                     case
                       when e.event_type = 'REGULATORY_ACTION' then 'REGULATORY'
                       when e.event_type = 'MACRO_OR_POLICY' then 'MACRO'
                       when e.event_type in ('CORPORATE_ANNOUNCEMENT', 'FINANCIAL_RESULTS',
                           'ORDER_OR_CONTRACT', 'MANAGEMENT_CHANGE', 'SHAREHOLDING_CHANGE',
                           'LITIGATION') then 'CORPORATE'
                       else 'GENERAL'
                     end as specialist,
                     case
                       when s.source_available_at is null
                         or s.source_available_at > s.source_seen_at
                         or s.source_seen_at > :screenedAt
                         or s.ingestion_status <> 'NORMALIZED'
                         or e.interpretation_status = 'QUARANTINED'
                         then 'SOURCE_AVAILABILITY_UNVERIFIED'
                       when e.event_type in ('CORPORATE_ANNOUNCEMENT', 'FINANCIAL_RESULTS',
                           'ORDER_OR_CONTRACT', 'MANAGEMENT_CHANGE', 'SHAREHOLDING_CHANGE',
                           'LITIGATION') and e.resolution_status <> 'RESOLVED'
                         then 'ISSUER_UNVERIFIED'
                       else 'REQUIRES_SPECIALIST_REVIEW'
                     end as reason
              from market_intelligence_event e
              join market_intelligence_source_document s on s.id = e.source_document_id
              where e.trace_id = :traceId
            )
            insert into market_intelligence_assessment
              (event_id, screened_at, specialist, stage, reason)
            select id, :screenedAt, specialist,
                   case when reason = 'REQUIRES_SPECIALIST_REVIEW'
                        then 'PRELIMINARY' else 'QUARANTINED' end,
                   reason
            from candidate
            on conflict (event_id) do nothing
            """)
        .param("traceId", traceId)
        .param("screenedAt", Timestamp.from(clock.instant()))
        .update();
    return find(traceId)
        .orElseThrow(() -> new NoSuchElementException("Unknown market event trace"));
  }

  public Optional<Assessment> find(UUID traceId) {
    return jdbc.sql(
            """
            select a.event_id, e.trace_id, a.screened_at, a.specialist, a.stage, a.reason
            from market_intelligence_assessment a
            join market_intelligence_event e on e.id = a.event_id
            where e.trace_id = :traceId
            """)
        .param("traceId", traceId)
        .query((rs, rowNum) -> assessment(rs))
        .optional();
  }

  private static Assessment assessment(ResultSet rs) throws SQLException {
    return new Assessment(
        rs.getLong("event_id"),
        rs.getObject("trace_id", UUID.class),
        rs.getTimestamp("screened_at").toInstant(),
        Specialist.valueOf(rs.getString("specialist")),
        Stage.valueOf(rs.getString("stage")),
        rs.getString("reason"));
  }
}
