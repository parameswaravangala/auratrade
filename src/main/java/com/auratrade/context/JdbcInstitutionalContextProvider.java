package com.auratrade.context;

import org.springframework.stereotype.Component;

/** JDBC-backed institutional context provider. Source adapters populate the observation ledger. */
@Component
public final class JdbcInstitutionalContextProvider extends AbstractJdbcPointInTimeContextProvider
    implements InstitutionalContextProvider {
  public JdbcInstitutionalContextProvider(JdbcPointInTimeContextRepository repository) {
    super(repository);
  }
}
