package com.auratrade.news;

import com.auratrade.platform.audit.AuditLog;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * An operator decision records intent; only the validated publication flow can release an event.
 */
@Service
public class SpecialistOperatorReview {
  public enum Decision {
    APPROVED,
    REJECTED,
    RETURNED
  }

  public record Draft(
      long eventId,
      UUID traceId,
      UUID draftVersion,
      String reviewer,
      Decision decision,
      String decisionReason,
      OffsetDateTime completedAt,
      OffsetDateTime decidedAt,
      boolean canReturn,
      String flag,
      String summary,
      String source,
      String sourceUrl,
      OffsetDateTime publishedAt,
      OffsetDateTime availableAt) {}

  private static final String DRAFTS =
      """
      select r.event_id, e.trace_id, r.lease_token, o.reviewer, o.decision, o.reason decision_reason,
             r.finished_at, o.decided_at, r.attempts, r.reason, r.summary, s.source_name, s.canonical_url,
             e.published_at, e.source_available_at
      from market_intelligence_shadow_review r
      join market_intelligence_event e on e.id = r.event_id
      join market_intelligence_source_document s on s.id = e.source_document_id
      left join specialist_operator_review o
        on o.event_id = r.event_id and o.draft_version = r.lease_token
      where r.state = 'REVIEW_REQUIRED'
      """;

  private final JdbcClient jdbc;
  private final AuditLog audit;

  public SpecialistOperatorReview(JdbcClient jdbc, AuditLog audit) {
    this.jdbc = jdbc;
    this.audit = audit;
  }

  public List<Draft> queue() {
    return read(
        jdbc.sql(
            DRAFTS + " order by (o.decision is not null), r.finished_at, r.event_id limit 100"));
  }

  @Transactional
  public Draft claim(UUID trace, UUID version, String operator) {
    var current = lock(trace, version);
    if (operator.equals(current.reviewer())) {
      return current;
    }
    if (current.reviewer() != null) {
      throw new IllegalStateException("This draft already has a reviewer");
    }
    jdbc.sql(
            """
            insert into specialist_operator_review (event_id, draft_version, reviewer)
            values (:event, :version, :reviewer)
            """)
        .param("event", current.eventId())
        .param("version", version)
        .param("reviewer", operator)
        .update();
    audit.record(
        operator,
        "SPECIALIST_DRAFT_CLAIMED",
        "SPECIALIST_DRAFT",
        trace,
        null,
        AuditLog.details("draftVersion", version));
    return lock(trace, version);
  }

  @Transactional
  public Draft decide(UUID trace, UUID version, String operator, Decision decision, String reason) {
    if (decision == null || reason == null || reason.isBlank() || reason.length() > 1000) {
      throw new IllegalArgumentException(
          "A decision and reason of at most 1000 characters are required");
    }
    String cleanedReason = reason.strip();
    var current = lock(trace, version);
    if (!operator.equals(current.reviewer())) {
      throw new IllegalStateException("Only the assigned reviewer can decide this draft");
    }
    if (current.decision() != null) {
      if (current.decision() == decision && cleanedReason.equals(current.decisionReason())) {
        return current;
      }
      throw new IllegalStateException("This draft already has a decision");
    }
    if (decision == Decision.RETURNED && !current.canReturn()) {
      throw new IllegalStateException("This event has no reprocessing attempt remaining");
    }
    jdbc.sql(
            """
            update specialist_operator_review
            set decision = :decision, reason = :reason, decided_at = now()
            where event_id = :event and draft_version = :version
            """)
        .param("event", current.eventId())
        .param("version", version)
        .param("decision", decision.name())
        .param("reason", cleanedReason)
        .update();
    audit.record(
        operator,
        "SPECIALIST_DRAFT_DECIDED",
        "SPECIALIST_DRAFT",
        trace,
        null,
        AuditLog.details(
            "draftVersion", version, "decision", decision.name(), "reason", cleanedReason));
    return lock(trace, version);
  }

  private Draft lock(UUID trace, UUID version) {
    boolean current =
        version != null
            && jdbc.sql(
                    """
                    select r.lease_token
                    from market_intelligence_shadow_review r
                    join market_intelligence_event e on e.id = r.event_id
                    where e.trace_id = :trace and r.state = 'REVIEW_REQUIRED'
                    for update of r
                    """)
                .param("trace", trace)
                .query(UUID.class)
                .optional()
                .filter(version::equals)
                .isPresent();
    if (!current) {
      throw new IllegalStateException("This draft version is unavailable");
    }
    return read(jdbc.sql(DRAFTS + " and e.trace_id = :trace").param("trace", trace)).getFirst();
  }

  private static List<Draft> read(JdbcClient.StatementSpec statement) {
    return statement
        .query((rs, row) -> {
          String decision = rs.getString("decision");
          return new Draft(
              rs.getLong("event_id"),
              rs.getObject("trace_id", UUID.class),
              rs.getObject("lease_token", UUID.class),
              rs.getString("reviewer"),
              decision == null ? null : Decision.valueOf(decision),
              rs.getString("decision_reason"),
              rs.getObject("finished_at", OffsetDateTime.class),
              rs.getObject("decided_at", OffsetDateTime.class),
              rs.getInt("attempts") < 2,
              rs.getString("reason"),
              rs.getString("summary"),
              rs.getString("source_name"),
              rs.getString("canonical_url"),
              rs.getObject("published_at", OffsetDateTime.class),
              rs.getObject("source_available_at", OffsetDateTime.class));
        })
        .list();
  }
}
