package com.auratrade.context;

import java.time.Instant;
import java.util.List;

/** Shared JDBC-backed implementation; typed providers supply only their context category. */
abstract class AbstractJdbcPointInTimeContextProvider implements PointInTimeContextProvider {
  private final JdbcPointInTimeContextRepository repository;

  AbstractJdbcPointInTimeContextProvider(JdbcPointInTimeContextRepository repository) {
    this.repository = repository;
  }

  @Override
  public ContextResult asOf(String subjectKey, Instant decisionAt) {
    if (subjectKey == null || subjectKey.isBlank() || decisionAt == null) {
      throw new IllegalArgumentException("subjectKey and decisionAt are required");
    }
    List<Evidence> eligible = eligibleEvidence(subjectKey, decisionAt);
    List<Evidence> active = eligible.stream().filter(e -> !e.retraction()).toList();
    if (active.isEmpty()) {
      return new ContextResult(
          type(),
          subjectKey,
          decisionAt,
          Availability.UNAVAILABLE,
          List.of(),
          "No timestamp-eligible observation was available at the decision time");
    }
    Availability availability =
        active.stream().anyMatch(e -> "STALE".equals(e.qualityStatus()))
            ? Availability.STALE
            : active.stream().anyMatch(e -> "PARTIAL".equals(e.qualityStatus()))
                ? Availability.PARTIAL
                : Availability.AVAILABLE;
    return new ContextResult(type(), subjectKey, decisionAt, availability, active, null);
  }

  protected List<Evidence> eligibleEvidence(String subjectKey, Instant decisionAt) {
    return repository.asOf(type(), subjectKey, decisionAt);
  }
}
