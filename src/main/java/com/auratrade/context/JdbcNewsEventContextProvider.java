package com.auratrade.context;

import org.springframework.stereotype.Component;

/** JDBC-backed news/event context provider. Source adapters populate the observation ledger. */
@Component
public final class JdbcNewsEventContextProvider extends AbstractJdbcPointInTimeContextProvider
    implements NewsEventContextProvider {
  public JdbcNewsEventContextProvider(JdbcPointInTimeContextRepository repository) {
    super(repository);
  }
}
