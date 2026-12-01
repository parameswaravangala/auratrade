package com.auratrade.context;

import org.springframework.stereotype.Component;

/** JDBC-backed fundamental context provider. Source adapters populate the observation ledger. */
@Component
public final class JdbcFundamentalContextProvider extends AbstractJdbcPointInTimeContextProvider
    implements FundamentalContextProvider {
  public JdbcFundamentalContextProvider(JdbcPointInTimeContextRepository repository) {
    super(repository);
  }
}
