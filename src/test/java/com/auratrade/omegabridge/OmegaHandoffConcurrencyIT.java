package com.auratrade.omegabridge;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.omegabridge.OmegaHandoffService.ExperimentRequest;
import com.auratrade.omegabridge.OmegaHandoffService.HandoffException;
import com.auratrade.omegabridge.OmegaHandoffService.Receipt;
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
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
 * OM-36 capacity under concurrency. Not transactional: each submit must commit on its own, as in
 * production, so the database lock is what decides who gets the last slot. Rows are removed after
 * each test.
 */
// Needs a POSIX host: OmegaHandoffProperties fails closed (NOT_CONFIGURED) where file permissions
// cannot be verified, such as Windows. CI runs on Linux, where these run.
@EnabledOnOs({OS.LINUX, OS.MAC})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class OmegaHandoffConcurrencyIT extends PostgresIntegrationTest {

  private static final String SUBMITTER = "concurrency-test";

  @Autowired JdbcClient jdbc;
  @Autowired OmegaRunLedger ledger;
  @Autowired AuditLog audit;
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
    // Created owner-only in one step, so the key is never readable by others, even briefly.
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
    // Same permissions the runbook requires; the configuration check fails closed otherwise.
    try {
      Files.setPosixFilePermissions(releaseFile, PosixFilePermissions.fromString("rw-r--r--"));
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
  void concurrentSubmitsNeverExceedTheQueueLimit() throws Exception {
    int threads = 12;
    int limit = 3;
    OmegaHandoffService service =
        new OmegaHandoffService(
            new OmegaHandoffProperties(
                true,
                inbox,
                outbox,
                keyFile,
                releaseFile,
                "test-key-1",
                Duration.ofMinutes(30),
                limit,
                Duration.ofSeconds(60),
                Duration.ofHours(24)),
            ledger,
            audit,
            Clock.fixed(Instant.parse("2026-12-15T11:00:00Z"), ZoneOffset.UTC),
            transactions);
    ExperimentRequest request =
        new ExperimentRequest("power.required_n", "1.0", "2.0", "0.05", "0.8", "upper", 1000);
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    CyclicBarrier start = new CyclicBarrier(threads);
    List<Future<String>> outcomes = new ArrayList<>();
    try {
      for (int i = 0; i < threads; i++) {
        Callable<String> submit =
            () -> {
              start.await();
              try {
                Receipt receipt = service.submit(request, SUBMITTER);
                return receipt.state();
              } catch (HandoffException e) {
                return e.code();
              }
            };
        outcomes.add(pool.submit(submit));
      }
      List<String> results = new ArrayList<>();
      for (Future<String> outcome : outcomes) {
        results.add(outcome.get());
      }

      assertThat(results.stream().filter("QUEUED"::equals).count()).isEqualTo(limit);
      assertThat(results.stream().filter("TOO_MANY_PENDING"::equals).count())
          .isEqualTo(threads - limit);
      assertThat(
              jdbc.sql(
                      "select count(*) from omega_handoff_run where submitted_by = :by and state = 'PENDING'")
                  .param("by", SUBMITTER)
                  .query(Long.class)
                  .single())
          .isEqualTo((long) limit);
    } finally {
      pool.shutdownNow();
    }
  }
}
