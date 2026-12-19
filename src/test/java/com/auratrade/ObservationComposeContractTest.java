package com.auratrade;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * OM-27 review P0: the observation overlay uses its own disposable database on an internal network.
 * It never joins the master database's network and never reads or migrates the master schema. The
 * resolved config is checked by scripts/security/observation-preflight.sh; this test keeps the
 * source file from drifting back to the master network without a test failing.
 */
class ObservationComposeContractTest {

  private static String compose() throws IOException {
    return Files.readString(Path.of("docker-compose.observation.yml"));
  }

  @Test
  void theObservationAppNeverJoinsTheMasterNetworkOrDatabase() throws IOException {
    assertThat(compose())
        .doesNotContain("auratrade_default")
        .doesNotContain("auratrade_db")
        .doesNotContain("jdbc:postgresql://db:")
        .contains("DB_URL: jdbc:postgresql://observation-db:5432/auratrade_observation")
        .contains("observation_db:\n    internal: true")
        .contains("OBSERVATION_DB_PASSWORD:?");
  }

  @Test
  void theObservationAppWaitsForItsDatabaseAndTheDatabasePublishesNothing() throws IOException {
    String text = compose();
    assertThat(text)
        .contains(
            "depends_on: !override\n      observation-db:\n        condition: service_healthy");
    int start = text.indexOf("\n  observation-db:");
    int end = text.indexOf("\nnetworks:");
    assertThat(start).isPositive();
    assertThat(text.substring(start, end)).doesNotContain("ports:");
  }
}
