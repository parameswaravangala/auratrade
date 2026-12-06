package com.auratrade.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Sign-in end to end over HTTP (ADR 0079 slice 1). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SignInIT extends PostgresIntegrationTest {

  static final String OWNER_PASSWORD = "correct horse battery";

  @DynamicPropertySource
  static void owner(DynamicPropertyRegistry registry) {
    registry.add("auratrade.security.owner.username", () -> "Boot.Owner");
    // Quoted, as it must be in a .env that Docker Compose also reads.
    registry.add(
        "auratrade.security.owner.password-hash",
        () -> "'" + TestSessions.hash(OWNER_PASSWORD) + "'");
  }

  @Value("${local.server.port}")
  int port;

  @Autowired AppUserRepository users;
  @Autowired JdbcClient jdbc;
  @Autowired OwnerBootstrap bootstrap;

  @Test
  void everythingButHealthNeedsASession() throws Exception {
    var b = new TestSessions.Browser(port);

    assertThat(b.get("/actuator/health").statusCode()).isEqualTo(200);
    var me = b.get("/api/v1/auth/me");
    assertThat(me.statusCode()).isEqualTo(401);
    assertThat(me.body()).contains("SIGN_IN_REQUIRED");
    assertThat(b.get("/api/v1/calendar/coverage").statusCode()).isEqualTo(401);
    assertThat(b.get("/dev/jobs/runs").statusCode()).isEqualTo(401);
  }

  @Test
  void theFirstOwnerComesFromTheEnvironmentAndSignsInAndOut() throws Exception {
    // Integration tests share one database, so another class may already have made an owner: start
    // from "no active owner" and run the bootstrap as startup does, with the configured values.
    jdbc.sql("update app_user set status = 'DISABLED' where role = 'OWNER'").update();
    jdbc.sql("delete from app_user where username = 'boot.owner'").update();
    bootstrap.run(null);
    var b = new TestSessions.Browser(port);

    assertThat(b.signIn("boot.owner", OWNER_PASSWORD).statusCode()).isEqualTo(204);
    var me = b.get("/api/v1/auth/me");
    assertThat(me.statusCode()).isEqualTo(200);
    assertThat(me.body())
        .contains("\"username\":\"boot.owner\"")
        .contains("\"role\":\"OWNER\"")
        .contains("\"mustChangePassword\":false");
    assertThat(b.get("/api/v1/calendar/coverage").statusCode()).isEqualTo(200);

    assertThat(b.signOut().statusCode()).isEqualTo(204);
    assertThat(b.get("/api/v1/auth/me").statusCode()).isEqualTo(401);
  }

  @Test
  void aPostWithoutTheCsrfTokenIsRefused() throws Exception {
    TestSessions.createUser(users, "csrf.user", OWNER_PASSWORD, Role.OWNER, false);
    var b = new TestSessions.Browser(port);
    b.signIn("csrf.user", OWNER_PASSWORD);

    var r = b.postJsonWithoutCsrf("/api/v1/auth/password", "{}");

    assertThat(r.statusCode()).isEqualTo(403);
  }

  @Test
  void fiveWrongPasswordsLockTheUsername() throws Exception {
    TestSessions.createUser(users, "lock.user", OWNER_PASSWORD, Role.ACCOUNT_USER, false);
    var b = new TestSessions.Browser(port);

    for (int i = 0; i < 5; i++) {
      var r = b.signIn("lock.user", "wrong password " + i);
      assertThat(r.statusCode()).isEqualTo(401);
      assertThat(r.body()).contains("SIGN_IN_FAILED");
    }

    var right = b.signIn("lock.user", OWNER_PASSWORD);
    assertThat(right.statusCode()).isEqualTo(401);
    assertThat(right.body()).contains("SIGN_IN_FAILED"); // same answer: nothing revealed
    assertThat(users.find("lock.user").orElseThrow().lockedUntil()).isNotNull();
  }

  @Test
  void aOneTimePasswordMustBeChangedBeforeAnythingElse() throws Exception {
    TestSessions.createUser(users, "new.user", "one time password 1", Role.ACCOUNT_USER, true);
    var b = new TestSessions.Browser(port);
    assertThat(b.signIn("new.user", "one time password 1").statusCode()).isEqualTo(204);

    var blocked = b.get("/api/v1/calendar/coverage");
    assertThat(blocked.statusCode()).isEqualTo(403);
    assertThat(blocked.body()).contains("PASSWORD_CHANGE_REQUIRED");
    assertThat(b.get("/api/v1/auth/me").body()).contains("\"mustChangePassword\":true");

    var weak =
        b.postJson(
            "/api/v1/auth/password",
            "{\"currentPassword\":\"one time password 1\",\"newPassword\":\"short\"}");
    assertThat(weak.statusCode()).isEqualTo(400);
    assertThat(weak.body()).contains("at least 12 characters");

    var changed =
        b.postJson(
            "/api/v1/auth/password",
            "{\"currentPassword\":\"one time password 1\",\"newPassword\":\"my own pass phrase\"}");
    assertThat(changed.statusCode()).isEqualTo(204);
    assertThat(b.get("/api/v1/calendar/coverage").statusCode()).isEqualTo(200);
  }

  @Test
  void aDisabledUserIsSignedOutOnTheNextRequest() throws Exception {
    long id = TestSessions.createUser(users, "gone.user", OWNER_PASSWORD, Role.OWNER, false);
    var b = new TestSessions.Browser(port);
    b.signIn("gone.user", OWNER_PASSWORD);
    assertThat(b.get("/api/v1/auth/me").statusCode()).isEqualTo(200);

    users.setStatus(id, false);

    var r = b.get("/api/v1/auth/me");
    assertThat(r.statusCode()).isEqualTo(401);
    assertThat(r.body()).contains("ACCOUNT_DISABLED");
    assertThat(b.signIn("gone.user", OWNER_PASSWORD).statusCode()).isEqualTo(401);
  }

  @Test
  void anAccountUserCannotReachTheOwnerConsole() throws Exception {
    TestSessions.createUser(users, "plain.user", OWNER_PASSWORD, Role.ACCOUNT_USER, false);
    var b = new TestSessions.Browser(port);
    b.signIn("plain.user", OWNER_PASSWORD);

    assertThat(b.get("/api/v1/owner/accounts").statusCode()).isEqualTo(403);
    // Platform operations: the jobs dashboard, Run now and the Operations Center (ADR 0080, 0082).
    assertThat(b.get("/api/v1/jobs/dashboard").statusCode()).isEqualTo(403);
    assertThat(b.get("/api/v1/operations/overview").statusCode()).isEqualTo(403);
    assertThat(b.get("/api/v1/operations/intelligence/operator-reviews").statusCode())
        .isEqualTo(403);
    assertThat(b.get("/api/v1/operations/intelligence/publication").statusCode()).isEqualTo(403);
    assertThat(b.get("/api/v1/operations/intelligence/publication/previews").statusCode())
        .isEqualTo(403);
    assertThat(
            b.postJson("/api/v1/operations/intelligence/publication", "{\"mode\":\"PROVISIONAL\"}")
                .statusCode())
        .isEqualTo(403);
  }
}
