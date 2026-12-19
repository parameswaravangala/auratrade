package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * OM-27: the paper-test compose file publishes the app on loopback only, on its own port. The
 * resolved config is checked by scripts/security/paper-test-preflight.sh; this test keeps the
 * source file from drifting back to a wildcard or dev-stack binding without a test failing.
 */
class PaperTestComposeContractTest {

  private static String compose() throws IOException {
    return Files.readString(Path.of("docker-compose.paper-test.yml"));
  }

  @Test
  void theAppIsPublishedOnLoopbackOnItsOwnPortOnly() throws IOException {
    String text = compose();

    assertThat(text)
        .contains("ports: !override\n      - \"127.0.0.1:${PAPER_TEST_HTTP_PORT:-8090}:8080\"");
  }

  @Test
  void nothingIsBoundToAWildcardAddressOrTheDevPort() throws IOException {
    String text = compose();

    assertThat(text).doesNotContain("0.0.0.0").doesNotContain("\"8080:8080\"");
    assertThat(text).doesNotContain("\"127.0.0.1:8080:8080\"");
  }

  /**
   * OM-27 review P0: the paper-test app never joins the master network and never reaches the master
   * database. It uses its own disposable database on an internal network, with no published port.
   */
  @Test
  void theDatabaseIsDisposableAndNeverTheMaster() throws IOException {
    String text = compose();

    assertThat(text)
        .doesNotContain("auratrade_default")
        .doesNotContain("auratrade_db")
        .doesNotContain("jdbc:postgresql://db:")
        .contains("DB_URL: jdbc:postgresql://paper-test-db:5432/auratrade_paper_test")
        .contains("POSTGRES_DB: auratrade_paper_test")
        .contains("paper_test_db:\n    internal: true")
        .contains("PAPER_TEST_DB_PASSWORD:?");
  }

  /** The app waits for the disposable database to be healthy; depends_on names nothing else. */
  @Test
  void theAppWaitsForTheDisposableDatabaseAndNothingElse() throws IOException {
    assertThat(compose())
        .contains(
            "depends_on: !override\n      paper-test-db:\n        condition: service_healthy");
  }

  @Test
  void theDisposableDatabaseHasNoPublishedPort() throws IOException {
    String text = compose();
    int start = text.indexOf("\n  paper-test-db:");
    int end = text.indexOf("\nnetworks:");

    assertThat(start).isPositive();
    assertThat(text.substring(start, end)).doesNotContain("ports:");
  }
}
