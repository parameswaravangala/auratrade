package com.auratrade.context;

import org.springframework.stereotype.Component;

/** JDBC-backed sector context provider. Source adapters populate the observation ledger. */
@Component
public final class JdbcSectorContextProvider extends AbstractJdbcPointInTimeContextProvider
    implements SectorContextProvider {
  public JdbcSectorContextProvider(JdbcPointInTimeContextRepository repository) {
    super(repository);
  }
}
