package com.auratrade.omegabridge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.omegabridge.OmegaHandoffService.ExperimentRequest;
import com.auratrade.omegabridge.OmegaHandoffService.HandoffException;
import com.auratrade.platform.audit.AuditLog;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * OM-36 failure paths that need committed state: an audit that fails after the request file was
 * published. Not transactional, so the rollback is real. Rows are removed after each test; the
 * audit rows are append-only and stay.
 */
// Needs a POSIX host: OmegaHandoffProperties fails closed (NOT_CONFIGURED) where file permissions
// cannot be verified, such as Windows. CI runs on Linux, where these run.
@EnabledOnOs({OS.LINUX, OS.MAC})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class OmegaHandoffFailureIT extends PostgresIntegrationTest {

  private static final String SUBMITTER = "failure-test";
  private static final Instant NOW = Instant.parse("2026-12-15T11:00:00Z");

  @Autowired JdbcClient jdbc;
  @Autowired OmegaRunLedger ledger;
  @Autowired AuditLog healthyAudit;
  @Autowired PlatformTransactionManager transactions;

  @TempDir Path dir;
  private Path inbox;
  private Path outbox;
  private Path keyFile;
  private Path releaseFile;

  @BeforeEach
  void setUp() throws Exception {
    inbox = Files.createDirectory(dir.resolve("inbox"));
    outbox = Files.createDirectory(dir.resolve("outbox"));
    KeyPair integration = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    keyFile = dir.resolve("integration.key");
    try {
      Files.createFile(
          keyFile,
          PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    } catch (UnsupportedOperationException e) {
      Files.createFile(keyFile);
    }
    Files.writeString(
        keyFile,
        Base64.getEncoder().encodeToString(integration.getPrivate().getEncoded()),
        StandardCharsets.US_ASCII);
    KeyPair release = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    releaseFile = dir.resolve("release.pub");
    Files.writeString(
        releaseFile,
        Base64.getEncoder().encodeToString(release.getPublic().getEncoded()),
        StandardCharsets.US_ASCII);
    try {
      Files.setPosixFilePermissions(releaseFile, PosixFilePermissions.fromString("rw-r--r--"));
      Files.setPosixFilePermissions(inbox, PosixFilePermissions.fromString("rwxr-xr-x"));
      Files.setPosixFilePermissions(outbox, PosixFilePermissions.fromString("rwxr-xr-x"));
    } catch (UnsupportedOperationException e) {
      // non-POSIX: the configuration check fails closed on its own
    }
  }

  @AfterEach
  void cleanUp() {
    jdbc.sql("delete from omega_handoff_run where submitted_by = :by")
        .param("by", SUBMITTER)
        .update();
  }

  @Test
  void aFailedAuditRollsBackPendingRemovesTheFileAndNeverQueuesTheRun() throws Exception {
    AuditLog failing =
        new AuditLog(jdbc, Clock.fixed(NOW, ZoneOffset.UTC)) {
          @Override
          public void record(
              String actor,
              String action,
              String targetType,
              Object targetId,
              Long accountId,
              Map<String, ?> details) {
            throw new IllegalStateException("audit unavailable");
          }
        };
    OmegaHandoffService broken = service(failing, NOW);

    assertThatThrownBy(() -> broken.submit(request(), SUBMITTER))
        .satisfies(
            e -> assertThat(((HandoffException) e).code()).isEqualTo("SUBMISSION_NOT_RECORDED"));
    assertThat(stateOfSubmitter()).isEqualTo("SUBMITTING");
    try (Stream<Path> files = Files.list(inbox)) {
      assertThat(files).isEmpty();
    }
  }

  @Test
  void aSubmittingRunWithoutItsFileIsFailedByTheNextReap() throws Exception {
    AuditLog failing =
        new AuditLog(jdbc, Clock.fixed(NOW, ZoneOffset.UTC)) {
          @Override
          public void record(
              String actor,
              String action,
              String targetType,
              Object targetId,
              Long accountId,
              Map<String, ?> details) {
            throw new IllegalStateException("audit unavailable");
          }
        };
    assertThatThrownBy(() -> service(failing, NOW).submit(request(), SUBMITTER));

    // A later submit, past the submit grace, reaps the orphaned reservation.
    service(healthyAudit, NOW.plus(Duration.ofMinutes(2))).submit(request(), SUBMITTER);
    assertThat(
            jdbc.sql(
                    "select count(*) from omega_handoff_run where submitted_by = :by and state = 'FAILED'")
                .param("by", SUBMITTER)
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  private OmegaHandoffService service(AuditLog audit, Instant at) {
    return new OmegaHandoffService(
        new OmegaHandoffProperties(
            true,
            inbox,
            outbox,
            keyFile,
            releaseFile,
            "test-key-1",
            Duration.ofMinutes(30),
            20,
            Duration.ofSeconds(60),
            Duration.ofHours(24)),
        ledger,
        audit,
        Clock.fixed(at, ZoneOffset.UTC),
        transactions);
  }

  private static ExperimentRequest request() {
    return new ExperimentRequest("power.required_n", "1.0", "2.0", "0.05", "0.8", "upper", 1000);
  }

  private String stateOfSubmitter() {
    return jdbc.sql("select state from omega_handoff_run where submitted_by = :by")
        .param("by", SUBMITTER)
        .query(String.class)
        .single();
  }
}
