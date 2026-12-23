package com.auratrade.platform.db;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.platform.externalfetch.ObservationModeGuard;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** The shared disposable-database identity check (OM-27 review P0). */
class DisposableDatabaseTest {

  private static final String URL = "jdbc:postgresql://observation-db:5432/auratrade_observation";
  private static final String USER = "observation";

  private static MockEnvironment exact() {
    var env = new MockEnvironment();
    env.setProperty("spring.datasource.url", URL);
    env.setProperty("spring.datasource.username", USER);
    return env;
  }

  @Test
  void theExactUrlAndUserPass() {
    assertThatCode(() -> DisposableDatabase.require(exact(), "test", URL, USER))
        .doesNotThrowAnyException();
  }

  @Test
  void aFlywayOverrideThatNamesTheSameUrlAndUserPasses() {
    var env = exact();
    env.setProperty("spring.flyway.url", URL);
    env.setProperty("spring.flyway.user", USER);
    assertThatCode(() -> DisposableDatabase.require(env, "test", URL, USER))
        .doesNotThrowAnyException();
  }

  @Test
  void theMasterIdentityAndNearMissesAreRefused() {
    for (String url :
        new String[] {
          "jdbc:postgresql://db:5432/auratrade",
          "jdbc:postgresql://localhost:5433/auratrade",
          "jdbc:postgresql://observation-db:5432/auratrade",
          "jdbc:postgresql://observation-db:5432/auratrade_observation?ssl=false",
          "jdbc:postgresql://other-host:5432/auratrade_observation",
          "not-a-jdbc-url",
          ""
        }) {
      var env = exact();
      env.setProperty("spring.datasource.url", url);
      assertThatThrownBy(() -> DisposableDatabase.require(env, "test", URL, USER))
          .as(url)
          .hasMessageContaining("needs spring.datasource.url=" + URL);
    }
  }

  @Test
  void anAbsentUrlIsRefused() {
    var env = new MockEnvironment();
    env.setProperty("spring.datasource.username", USER);
    assertThatThrownBy(() -> DisposableDatabase.require(env, "test", URL, USER))
        .hasMessageContaining("needs spring.datasource.url");
  }

  @Test
  void theWrongUserIsRefused() {
    var env = exact();
    env.setProperty("spring.datasource.username", "aura");
    assertThatThrownBy(() -> DisposableDatabase.require(env, "test", URL, USER))
        .hasMessageContaining("needs spring.datasource.username=" + USER);
  }

  @Test
  void aFlywayUrlOutsideTheDisposableDatabaseIsRefused() {
    var env = exact();
    env.setProperty("spring.flyway.url", "jdbc:postgresql://db:5432/auratrade");
    assertThatThrownBy(() -> DisposableDatabase.require(env, "test", URL, USER))
        .hasMessageContaining("refuses a Flyway URL other than");
  }

  @Test
  void aFlywayUserOtherThanTheDisposableUserIsRefused() {
    var env = exact();
    env.setProperty("spring.flyway.user", "aura");
    assertThatThrownBy(() -> DisposableDatabase.require(env, "test", URL, USER))
        .hasMessageContaining("refuses a Flyway user other than");
  }

  @Test
  void aSeparateFlywayPasswordIsRefused() {
    var env = exact();
    env.setProperty("spring.flyway.password", "anything");
    assertThatThrownBy(() -> DisposableDatabase.require(env, "test", URL, USER))
        .hasMessageContaining("refuses a separate Flyway password");
  }

  /** The observation guard applies the same check, after its flag checks. */
  @Test
  void theObservationGuardRefusesTheMasterAndAFlywayOverride() {
    var master = new MockEnvironment();
    master.setActiveProfiles("observation");
    master.setProperty("spring.datasource.url", "jdbc:postgresql://db:5432/auratrade");
    master.setProperty("spring.datasource.username", USER);
    assertThatThrownBy(() -> ObservationModeGuard.check(master))
        .hasMessageContaining("The observation profile needs spring.datasource.url=");

    var flyway = new MockEnvironment();
    flyway.setActiveProfiles("observation");
    flyway.setProperty("spring.datasource.url", ObservationModeGuard.OBSERVATION_DATABASE_URL);
    flyway.setProperty("spring.datasource.username", USER);
    flyway.setProperty("spring.flyway.url", "jdbc:postgresql://db:5432/auratrade");
    assertThatThrownBy(() -> ObservationModeGuard.check(flyway))
        .hasMessageContaining("refuses a Flyway URL other than");
  }
}
