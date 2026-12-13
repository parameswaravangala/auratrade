package com.auratrade.news;

import com.auratrade.platform.time.MarketZones;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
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

  public record SourceCoverage(
      String source,
      int references,
      long detected,
      Map<Outcome, Long> outcomes,
      int measuredDelays,
      Long p50DelayMs,
      Long p95DelayMs) {}

  public record QualifiedCoverage(
      LocalDate session, Instant observedThrough, List<SourceCoverage> sources) {}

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

  public List<SourceCoverage> summarize(List<Reference> references, Duration allowedDelay) {
    return summarizeObservations(audit(references, allowedDelay));
  }

  public QualifiedCoverage qualifiedCoverage(LocalDate session) {
    Instant asOf = clock.instant();
    List<Observation> observations =
        jdbc.sql(
                """
                select expected.source_name, expected.external_id, expected.available_at,
                       expected.allowed_delay_seconds, detected.source_seen_at
                from official_source_expected_event expected
                left join lateral (
                  select doc.source_seen_at from market_intelligence_source_document doc
                  where doc.source_name = expected.source_name and doc.external_id = expected.external_id
                    and doc.source_seen_at <= :asOf and doc.ingested_at <= :asOf
                  order by doc.source_seen_at limit 1
                ) detected on true
                where expected.available_at >= :sessionStart and expected.available_at < :sessionEnd
                  and expected.qualified_at <= :asOf
                """)
            .param(
                "sessionStart", Timestamp.from(session.atStartOfDay(MarketZones.IST).toInstant()))
            .param(
                "sessionEnd",
                Timestamp.from(session.plusDays(1).atStartOfDay(MarketZones.IST).toInstant()))
            .param("asOf", Timestamp.from(asOf))
            .query((row, n) -> {
              Timestamp detected = row.getTimestamp("source_seen_at");
              return classify(
                  new Reference(
                      row.getString("source_name"),
                      row.getString("external_id"),
                      row.getTimestamp("available_at").toInstant()),
                  detected == null ? null : detected.toInstant(),
                  Duration.ofSeconds(row.getInt("allowed_delay_seconds")),
                  asOf);
            })
            .list();
    return new QualifiedCoverage(session, asOf, summarizeObservations(observations));
  }

  private static List<SourceCoverage> summarizeObservations(List<Observation> observations) {
    return observations.stream()
        .collect(
            Collectors.groupingBy(
                row -> row.reference().source(), TreeMap::new, Collectors.toList()))
        .entrySet()
        .stream()
        .map(entry -> summarizeSource(entry.getKey(), entry.getValue()))
        .toList();
  }

  static SourceCoverage summarizeSource(String source, List<Observation> rows) {
    var outcomes =
        rows.stream().collect(Collectors.groupingBy(Observation::outcome, Collectors.counting()));
    var delays = rows.stream().map(Observation::delayMs).filter(Objects::nonNull).sorted().toList();
    long detected = rows.stream().filter(row -> row.firstSeenAt() != null).count();
    return new SourceCoverage(
        source,
        rows.size(),
        detected,
        Map.copyOf(outcomes),
        delays.size(),
        nearestRank(delays, 50),
        nearestRank(delays, 95));
  }

  private static Long nearestRank(List<Long> ordered, int percentile) {
    return ordered.isEmpty() ? null : ordered.get((ordered.size() * percentile + 99) / 100 - 1);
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
