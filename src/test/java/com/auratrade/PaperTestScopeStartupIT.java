package com.auratrade;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.paperbroker.PaperTestScopeGuard;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

/**
 * Startup refusal (OM-27): an enabled paper-test scope without an account id stops the application
 * in its initializer, before any bean or database migration runs. The datasource points at a port
 * nothing listens on, so a refusal caused by the database rather than the scope fails the test.
 */
class PaperTestScopeStartupIT {

  @Test
  void anEnabledScopeWithoutAnAccountStopsStartupBeforeTheDatabase() {
    var application =
        new SpringApplicationBuilder(AuraTradeApplication.class)
            .web(WebApplicationType.NONE)
            .initializers(new PaperTestScopeGuard())
            .properties(
                "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/unreachable",
                "auratrade.paper-test.enabled=true",
                "auratrade.paper-test.from=2026-11-01",
                "auratrade.paper-test.to=2026-11-30");

    var thrown = org.assertj.core.api.Assertions.catchThrowable(application::run);
    var trace = new java.io.StringWriter();
    thrown.printStackTrace(new java.io.PrintWriter(trace));
    assertThat(trace.toString())
        .contains("auratrade.paper-test.enabled=true needs")
        .doesNotContain("unreachable")
        .doesNotContain("CannotGetJdbcConnection");
  }
}
