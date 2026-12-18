package com.auratrade.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.platform.security.AppUserRepository;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.TestSessions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * OM-36 owner-only access to the synthetic Omega handoff over real HTTP. Anonymous callers get 401,
 * account users get 403 on every endpoint, and the owner gets through to the service. The handoff
 * is disabled in tests, so the owner's submit is refused by the service with NOT_CONFIGURED, which
 * also shows that the demo cannot run by default.
 */
// Needs a POSIX host: OmegaHandoffProperties fails closed (NOT_CONFIGURED) where file permissions
// cannot be verified, such as Windows. CI runs on Linux, where these run.
@EnabledOnOs({OS.LINUX, OS.MAC})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OmegaHandoffAccessIT extends PostgresIntegrationTest {

  private static final String PASSWORD = "omega access test password";
  private static final String RUN = "5b1f6c0e-2c3d-4e5f-8a9b-0c1d2e3f4a5b";
  private static final String HEALTH = "/api/v1/owner/omega/health";
  private static final String RUNS = "/api/v1/owner/omega/runs";
  private static final String BODY =
      "{\"experiment\":\"power.required_n\",\"delta\":\"1.0\",\"sigma\":\"2.0\","
          + "\"alpha\":\"0.05\",\"target\":\"0.8\",\"direction\":\"upper\",\"maxN\":1000}";

  @Value("${local.server.port}")
  int port;

  @Autowired AppUserRepository users;

  private TestSessions.Browser asOwner;
  private TestSessions.Browser asAccountUser;

  @BeforeEach
  void setUp() throws Exception {
    String tag = Long.toString(System.nanoTime() % 1_000_000);
    TestSessions.createUser(users, "omo" + tag, PASSWORD, Role.OWNER, false);
    TestSessions.createUser(users, "omu" + tag, PASSWORD, Role.ACCOUNT_USER, false);
    asOwner = signIn("omo" + tag);
    asAccountUser = signIn("omu" + tag);
  }

  @Test
  void anonymousCallersAreSignedOutOnEveryEndpoint() throws Exception {
    var anonymous = new TestSessions.Browser(port);
    assertThat(anonymous.get(HEALTH).statusCode()).isEqualTo(401);
    // Refused before anything is accepted: the CSRF filter or sign-in answers first, so either code
    // is valid.
    assertThat(anonymous.postJson(RUNS, BODY).statusCode()).isIn(401, 403);
    assertThat(anonymous.get(RUNS + "/" + RUN).statusCode()).isEqualTo(401);
  }

  @Test
  void accountUsersAreForbiddenOnEveryEndpoint() throws Exception {
    assertThat(asAccountUser.get(HEALTH).statusCode()).isEqualTo(403);
    assertThat(asAccountUser.postJson(RUNS, BODY).statusCode()).isEqualTo(403);
    assertThat(asAccountUser.get(RUNS + "/" + RUN).statusCode()).isEqualTo(403);
  }

  @Test
  void theOwnerReachesTheServiceAndTheDemoStaysDisabledByDefault() throws Exception {
    var health = asOwner.get(HEALTH);
    assertThat(health.statusCode()).isEqualTo(200);
    assertThat(health.body()).contains("NOT_CONFIGURED");

    var submit = asOwner.postJson(RUNS, BODY);
    assertThat(submit.statusCode()).isEqualTo(503);
    assertThat(submit.body()).contains("NOT_CONFIGURED");
  }

  @Test
  void theOwnerGetsNotFoundForAnUnknownRun() throws Exception {
    assertThat(asOwner.get(RUNS + "/" + RUN).statusCode()).isEqualTo(404);
  }

  private TestSessions.Browser signIn(String username) throws Exception {
    var browser = new TestSessions.Browser(port);
    assertThat(browser.signIn(username, PASSWORD).statusCode()).isEqualTo(204);
    return browser;
  }
}
