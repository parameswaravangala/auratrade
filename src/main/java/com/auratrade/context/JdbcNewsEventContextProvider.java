package com.auratrade.context;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/** JDBC-backed news/event context provider. Source adapters populate the observation ledger. */
@Component
public final class JdbcNewsEventContextProvider extends AbstractJdbcPointInTimeContextProvider
    implements NewsEventContextProvider {
  private final JdbcPointInTimeContextRepository repository;

  public JdbcNewsEventContextProvider(JdbcPointInTimeContextRepository repository) {
    super(repository);
    this.repository = repository;
  }

  @Override
  protected List<Evidence> eligibleEvidence(String subjectKey, Instant decisionAt) {
    return Stream.concat(
            super.eligibleEvidence(subjectKey, decisionAt).stream(),
            repository.recordedNewsEventsAsOf(subjectKey, decisionAt).stream())
        .sorted(Comparator.comparing(Evidence::sourceAvailableAt).reversed())
        .toList();
  }
}
