package com.auratrade;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

/**
 * Startup refusal (OM-27): an enabled paper-test scope without an account id stops the whole
 * application from starting, rather than running with a widened job. Boots the real context against
 * the Testcontainers database, so it fails the same way a misconfigured deployment would.
 */
class PaperTestScopeStartupIT {

  @Test
  void anEnabledScopeWithoutAnAccountStopsStartup() {
    var application =
        new SpringApplicationBuilder(AuraTradeApplication.class)
            .web(WebApplicationType.NONE)
            .properties(
                "spring.datasource.url=" + PostgresIntegrationTest.POSTGRES.getJdbcUrl(),
                "spring.datasource.username=" + PostgresIntegrationTest.POSTGRES.getUsername(),
                "spring.datasource.password=" + PostgresIntegrationTest.POSTGRES.getPassword(),
                "auratrade.paper-test.enabled=true",
                "auratrade.paper-test.from=2026-11-01",
                "auratrade.paper-test.to=2026-11-30");

    assertThatThrownBy(application::run)
        .hasStackTraceContaining("auratrade.paper-test.enabled=true needs");
  }
}
