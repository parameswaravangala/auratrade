package com.auratrade.news;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Compares independent reference events against observed source revisions. */
@Service
public class OfficialSourceCoverageAudit {

  public enum Outcome {
    ON_TIME,
    LATE,
    MISSING,
    NOT_DUE,
    TIMING_UNKNOWN
  }

  public record Reference(String source, String externalId, Instant availableAt) {
    public Reference {
      if (source == null || source.isBlank() || externalId == null || externalId.isBlank()) {
        throw new IllegalArgumentException("A reference requires a source and external ID");
      }
      source = source.strip();
      externalId = externalId.strip();
    }
  }

  public record Observation(
      Reference reference, Instant firstSeenAt, Outcome outcome, Long delayMs) {}

  private record Identity(String source, String externalId) {}

  private final JdbcClient jdbc;
  private final Clock clock;

  OfficialSourceCoverageAudit(JdbcClient jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  public List<Observation> audit(List<Reference> references, Duration allowedDelay) {
    Objects.requireNonNull(references, "references");
    if (references.size() > 100
        || allowedDelay == null
        || allowedDelay.isNegative()
        || allowedDelay.compareTo(Duration.ofDays(1)) > 0) {
      throw new IllegalArgumentException(
          "Supply up to 100 references and a delay of up to one day");
    }
    Set<Identity> unique = new HashSet<>();
    for (Reference reference : references) {
      if (!unique.add(new Identity(reference.source(), reference.externalId()))) {
        throw new IllegalArgumentException("Duplicate reference source and external ID");
      }
    }
    Instant asOf = clock.instant();
    return references.stream().map(reference -> observe(reference, allowedDelay, asOf)).toList();
  }

  private Observation observe(Reference reference, Duration allowedDelay, Instant asOf) {
    Instant firstSeenAt =
        jdbc.sql(
                """
                select source_seen_at
                from market_intelligence_source_document
                where source_name = :source and external_id = :externalId and source_seen_at <= :asOf
                order by source_seen_at
                limit 1
                """)
            .param("source", reference.source())
            .param("externalId", reference.externalId())
            .param("asOf", Timestamp.from(asOf))
            .query((rs, rowNum) -> rs.getTimestamp("source_seen_at").toInstant())
            .optional()
            .orElse(null);
    return classify(reference, firstSeenAt, allowedDelay, asOf);
  }

  static Observation classify(
      Reference reference, Instant firstSeenAt, Duration allowedDelay, Instant asOf) {
    Instant availableAt = reference.availableAt();
    if (availableAt == null || (firstSeenAt != null && firstSeenAt.isBefore(availableAt))) {
      return new Observation(reference, firstSeenAt, Outcome.TIMING_UNKNOWN, null);
    }
    if (firstSeenAt == null) {
      Outcome outcome =
          asOf.isBefore(availableAt.plus(allowedDelay)) ? Outcome.NOT_DUE : Outcome.MISSING;
      return new Observation(reference, null, outcome, null);
    }
    Duration elapsed = Duration.between(availableAt, firstSeenAt);
    Outcome outcome = elapsed.compareTo(allowedDelay) <= 0 ? Outcome.ON_TIME : Outcome.LATE;
    return new Observation(reference, firstSeenAt, outcome, elapsed.toMillis());
  }
}
