package com.auratrade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.PrintWriter;
import java.io.StringWriter;
import org.junit.jupiter.api.Test;

/**
 * OM-27 review P0: the real entry point ({@link AuraTradeApplication#main}, which registers the
 * guards) refuses a wrong database identity before any connection or migration. The datasource
 * points at a host that does not resolve, so a refusal caused by the database rather than the guard
 * fails the test: the trace must not mention a connection or a migration.
 */
class IdentityStartupRefusalIT {

  private static final String MASTER = "jdbc:postgresql://db:5432/auratrade";

  private static String refusalTrace(String... args) {
    Throwable thrown = catchThrowable(() -> AuraTradeApplication.main(args));
    assertThat(thrown).as("startup must be refused").isNotNull();
    var trace = new StringWriter();
    thrown.printStackTrace(new PrintWriter(trace));
    String text = trace.toString();
    assertThat(text)
        .as("refused before any connection or migration")
        .doesNotContain("CannotGetJdbcConnection")
        .doesNotContain("UnknownHost")
        .doesNotContain("FlywayException")
        .doesNotContain("Migrating schema");
    return text;
  }

  @Test
  void observationStartsRefusedOnTheMasterDatabase() {
    assertThat(
            refusalTrace(
                "--spring.profiles.active=observation",
                "--spring.datasource.url=" + MASTER,
                "--spring.datasource.username=observation"))
        .contains("The observation profile needs spring.datasource.url=");
  }

  @Test
  void observationStartsRefusedWhenFlywayIsPointedAtTheMaster() {
    assertThat(
            refusalTrace(
                "--spring.profiles.active=observation",
                "--spring.datasource.url=jdbc:postgresql://observation-db:5432/auratrade_observation",
                "--spring.datasource.username=observation",
                "--spring.flyway.url=" + MASTER))
        .contains("refuses a Flyway URL other than");
  }

  @Test
  void paperTestStartsRefusedOnTheMasterDatabase() {
    assertThat(
            refusalTrace(
                "--spring.profiles.active=paper-test",
                "--auratrade.paper-test.enabled=true",
                "--auratrade.paper-test.account-id=5",
                "--auratrade.paper-test.starts-at=2026-12-21T09:15:00+05:30",
                "--auratrade.paper-test.ends-at=2026-12-21T15:30:00+05:30",
                "--auratrade.jobs.allowlist=paper-trading-test",
                "--auratrade.news.upstox.polling-enabled=false",
                "--auratrade.news.exchange-poll.enabled=false",
                "--auratrade.intelligence.intraday.enabled=false",
                "--auratrade.intelligence.recommendation-alerts.enabled=false",
                "--auratrade.intelligence.swing.enabled=false",
                "--spring.datasource.url=" + MASTER,
                "--spring.datasource.username=paper_test"))
        .contains("auratrade.paper-test.enabled=true needs spring.datasource.url=");
  }
}
