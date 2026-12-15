package com.auratrade.omegabridge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.omegabridge.OmegaHandoffService.ExperimentRequest;
import com.auratrade.omegabridge.OmegaHandoffService.HandoffException;
import com.auratrade.platform.audit.AuditLog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * OM-36 contract tests against a real database and real files. The runner's output is simulated
 * with the exact envelope the Python runner writes; the Python side is checked separately by its
 * own tests.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class OmegaHandoffIT extends PostgresIntegrationTest {

  private static final Instant NOW = Instant.parse("2026-12-15T11:00:00Z");

  @Autowired JdbcClient jdbc;
  @Autowired OmegaRunLedger ledger;
  @Autowired AuditLog audit;

  @TempDir Path dir;
  private Path inbox;
  private Path outbox;
  private Path keyFile;
  private Clock clock;
  private OmegaHandoffService service;

  @BeforeEach
  void setUp() throws Exception {
    inbox = Files.createDirectory(dir.resolve("inbox"));
    outbox = Files.createDirectory(dir.resolve("outbox"));
    KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    keyFile = dir.resolve("integration.key.pem");
    Files.writeString(
        keyFile,
        "-----BEGIN PRIVATE KEY-----\n"
            + Base64.getMimeEncoder().encodeToString(pair.getPrivate().getEncoded())
            + "\n-----END PRIVATE KEY-----\n",
        StandardCharsets.US_ASCII);
    clock = Clock.fixed(NOW, ZoneOffset.UTC);
    service = serviceWith(configured(Duration.ofMinutes(30), 20));
  }

  private OmegaHandoffProperties configured(Duration ttl, int maxPending) {
    return new OmegaHandoffProperties(
        inbox, outbox, keyFile, "test-key-1", ttl, maxPending, Duration.ofSeconds(60));
  }

  private OmegaHandoffService serviceWith(OmegaHandoffProperties props) {
    return new OmegaHandoffService(props, ledger, audit, clock);
  }

  private static ExperimentRequest golden() {
    return new ExperimentRequest("power.required_n", "1.0", "2.0", "0.05", "0.8", "upper", 1000);
  }

  private Path requestFile(UUID runId) {
    return inbox.resolve(runId + ".request.json");
  }

  private void writeOutbox(UUID runId, String name, String text) throws IOException {
    Files.writeString(outbox.resolve(runId + "." + name), text, StandardCharsets.US_ASCII);
  }

  private String sha256Of(Path file) throws Exception {
    return HexFormat.of()
        .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
  }

  private String successEnvelope(UUID runId, String digest) {
    return "{\"at\":\"2026-12-15T11:00:01Z\",\"evaluator\":{\"reason\":\"no authorized evaluator release path\","
        + "\"status\":\"NOT_RUN\"},\"label\":\""
        + OmegaHandoffService.LABEL
        + "\",\"output\":"
        + "{\"engine\":\"omega.feasibility.power.required_n\",\"n\":\"25\",\"target\":\"0.8\"},"
        + "\"provenance\":\"SYNTHETIC\",\"request_sha256\":\""
        + digest
        + "\",\"run_id\":\""
        + runId
        + "\",\"schema\":\"omega.handoff.result\",\"state\":\"SUCCEEDED\",\"version\":\"1\"}";
  }

  @Test
  void submitWritesASignedRequestRecordsTheRunAndAuditsIt() throws Exception {
    var receipt = service.submit(golden(), "owner");
    UUID runId = UUID.fromString(receipt.runId());

    assertThat(receipt.state()).isEqualTo("QUEUED");
    assertThat(receipt.label()).isEqualTo(OmegaHandoffService.LABEL);
    assertThat(Files.isRegularFile(requestFile(runId))).isTrue();
    String text = Files.readString(requestFile(runId), StandardCharsets.US_ASCII);
    assertThat(text).contains("\"experiment\":\"power.required_n\"").contains("\"signature\":\"");
    assertThat(
            jdbc.sql("select request_sha256 from omega_handoff_run where run_id = :id")
                .param("id", runId)
                .query(String.class)
                .single())
        .isEqualTo(sha256Of(requestFile(runId)));
    assertThat(
            jdbc.sql(
                    "select count(*) from audit_event where action = 'OMEGA_RUN_SUBMITTED' and actor = 'owner'")
                .query(Long.class)
                .single())
        .isGreaterThanOrEqualTo(1L);
  }

  @Test
  void aRunIsReadyOnlyWhenTheResultBindsToTheExactRequestFile() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    assertThat(service.status(runId.toString()).state()).isEqualTo("QUEUED");

    writeOutbox(runId, "result.json", successEnvelope(runId, sha256Of(requestFile(runId))));
    var status = service.status(runId.toString());

    assertThat(status.state()).isEqualTo("SUCCEEDED");
    assertThat(status.output()).containsEntry("n", "25");
    assertThat(status.label()).isEqualTo(OmegaHandoffService.LABEL);
  }

  @Test
  void aResultWithAWrongDigestIsInvalidNotSuccess() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    writeOutbox(runId, "result.json", successEnvelope(runId, "0".repeat(64)));

    assertThat(service.status(runId.toString()))
        .satisfies(s -> {
          assertThat(s.state()).isEqualTo("INVALID");
          assertThat(s.reason()).isEqualTo("RESULT_DOES_NOT_BIND");
          assertThat(s.output()).isEmpty();
        });
  }

  @Test
  void aResultForAnotherRunIsInvalid() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    UUID other = UUID.randomUUID();
    writeOutbox(runId, "result.json", successEnvelope(other, sha256Of(requestFile(runId))));

    assertThat(service.status(runId.toString()).reason()).isEqualTo("RESULT_DOES_NOT_BIND");
  }

  @Test
  void aResultMissingTheSyntheticLabelOrWithoutEvaluatorStatusIsInvalid() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    String digest = sha256Of(requestFile(runId));
    writeOutbox(
        runId,
        "result.json",
        successEnvelope(runId, digest).replace(OmegaHandoffService.LABEL, "REAL"));
    assertThat(service.status(runId.toString()).reason()).isEqualTo("RESULT_DOES_NOT_BIND");

    writeOutbox(runId, "result.json", successEnvelope(runId, digest).replace("NOT_RUN", "PASSED"));
    assertThat(service.status(runId.toString()).reason()).isEqualTo("RESULT_DOES_NOT_BIND");
  }

  @Test
  void malformedOrDuplicateKeyResultsAreInvalid() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    writeOutbox(runId, "result.json", "{\"schema\":\"omega.handoff.result\",\"schema\":\"x\"");
    assertThat(service.status(runId.toString()).state()).isEqualTo("INVALID");

    writeOutbox(runId, "result.json", "{\"schema\":\"omega.handoff.result\",\"schema\":\"x\"}");
    assertThat(service.status(runId.toString()).state()).isEqualTo("INVALID");
  }

  @Test
  void aRunNotInTheLedgerIsNeverReadEvenIfItsFilesExist() throws Exception {
    UUID stranger = UUID.randomUUID();
    writeOutbox(stranger, "result.json", successEnvelope(stranger, "0".repeat(64)));

    assertThatThrownBy(() -> service.status(stranger.toString()))
        .isInstanceOf(HandoffException.class)
        .satisfies(e -> assertThat(((HandoffException) e).code()).isEqualTo("NOT_FOUND"));
  }

  @Test
  void pathLikeRunIdsAreRefusedBeforeAnyFileIsTouched() {
    assertThatThrownBy(() -> service.status("../../etc/passwd"))
        .satisfies(e -> assertThat(((HandoffException) e).code()).isEqualTo("BAD_RUN_ID"));
  }

  @Test
  void requestsOutsideTheAllowlistAreRefusedBeforeSigning() {
    assertCode(
        new ExperimentRequest("shell.exec", "1.0", "2.0", "0.05", "0.8", "upper", 1000),
        "EXPERIMENT_NOT_ALLOWED");
    assertCode(
        new ExperimentRequest("power.required_n", "NaN", "2.0", "0.05", "0.8", "upper", 1000),
        "BAD_NUMBER");
    assertCode(
        new ExperimentRequest("power.required_n", "1.0", "2.0", "0.05", "0.8", "sideways", 1000),
        "BAD_DIRECTION");
    assertCode(
        new ExperimentRequest("power.required_n", "1.0", "2.0", "0.05", "0.8", "upper", 0),
        "BAD_MAX_N");
    assertCode(
        new ExperimentRequest(
            "power.required_n", "1" + "0".repeat(400), "2.0", "0.05", "0.8", "upper", 10),
        "BAD_NUMBER");
  }

  private void assertCode(ExperimentRequest request, String code) {
    assertThatThrownBy(() -> service.submit(request, "owner"))
        .isInstanceOf(HandoffException.class)
        .satisfies(e -> assertThat(((HandoffException) e).code()).isEqualTo(code));
  }

  @Test
  void theServiceFailsClosedWhenNotConfiguredAndNeverInventsAHealthyState() {
    var unconfigured =
        serviceWith(new OmegaHandoffProperties(null, null, null, null, null, null, null));

    assertThatThrownBy(() -> unconfigured.submit(golden(), "owner"))
        .satisfies(e -> assertThat(((HandoffException) e).code()).isEqualTo("NOT_CONFIGURED"));
    assertThat(unconfigured.health().status()).isEqualTo("NOT_CONFIGURED");
  }

  @Test
  void theQueueRefusesWhenTheInboxIsFull() {
    OmegaHandoffService tight = serviceWith(configured(Duration.ofMinutes(30), 1));
    tight.submit(golden(), "owner");

    assertThatThrownBy(() -> tight.submit(golden(), "owner"))
        .satisfies(e -> assertThat(((HandoffException) e).code()).isEqualTo("TOO_MANY_PENDING"));
  }

  @Test
  void aRunNobodyPicksUpTimesOutRatherThanStayingQueued() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    OmegaHandoffService later =
        new OmegaHandoffService(
            configured(Duration.ofMinutes(30), 20),
            ledger,
            audit,
            Clock.fixed(NOW.plus(Duration.ofHours(1)), ZoneOffset.UTC));

    assertThat(later.status(runId.toString()).state()).isEqualTo("TIMED_OUT");
  }

  @Test
  void healthReflectsTheRunnersHeartbeatAndNeverAssumesOne() throws Exception {
    assertThat(service.health().status()).isEqualTo("NO_RUNNER");

    Files.writeString(
        outbox.resolve("heartbeat.json"),
        "{\"at\":\"2026-12-15T10:00:00Z\",\"rejected_files\":0,\"schema\":\"omega.handoff.heartbeat\",\"version\":\"1\"}",
        StandardCharsets.US_ASCII);
    assertThat(service.health().status()).isEqualTo("STALE");

    Files.writeString(
        outbox.resolve("heartbeat.json"),
        "{\"at\":\"2026-12-15T10:59:59Z\",\"rejected_files\":0,\"schema\":\"omega.handoff.heartbeat\",\"version\":\"1\"}",
        StandardCharsets.US_ASCII);
    assertThat(service.health().status()).isEqualTo("READY");
  }
}
