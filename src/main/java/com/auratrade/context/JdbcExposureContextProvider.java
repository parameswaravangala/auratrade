package com.auratrade.context;

import org.springframework.stereotype.Component;

/** Historical exposure relationships with source availability and revision provenance. */
@Component
public final class JdbcExposureContextProvider extends AbstractJdbcPointInTimeContextProvider {
  public JdbcExposureContextProvider(JdbcPointInTimeContextRepository repository) {
    super(repository);
  }

  @Override
  public ContextType type() {
    return ContextType.EXPOSURE;
  }
}
