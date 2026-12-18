package com.auratrade.omegabridge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.omegabridge.OmegaHandoffService.ExperimentRequest;
import com.auratrade.omegabridge.OmegaHandoffService.HandoffException;
import com.auratrade.platform.audit.AuditLog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

/**
 * OM-36 contract tests against a real database and real files. The runner's output is simulated
 * with envelopes signed by a release key the host never holds in production; the Python side is
 * checked separately by its own tests. Keys are written as raw base64 DER, so no PEM marker appears
 * in the source or the test resources.
 */
// Needs a POSIX host: OmegaHandoffProperties fails closed (NOT_CONFIGURED) where file permissions
// cannot be verified, such as Windows. CI runs on Linux, where these run.
@EnabledOnOs({OS.LINUX, OS.MAC})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class OmegaHandoffIT extends PostgresIntegrationTest {

  private static final Instant NOW = Instant.parse("2026-12-15T11:00:00Z");
  private static final String ENVELOPE_AT = "2026-12-15T11:00:01Z";

  @Autowired JdbcClient jdbc;
  @Autowired OmegaRunLedger ledger;
  @Autowired AuditLog audit;
  @Autowired PlatformTransactionManager transactions;

  @TempDir Path dir;
  private Path inbox;
  private Path outbox;
  private Path keyFile;
  private Path releaseFile;
  private PrivateKey releasePrivate;
  private Clock clock;
  private OmegaHandoffService service;

  @BeforeEach
  void setUp() throws Exception {
    inbox = Files.createDirectory(dir.resolve("inbox"));
    outbox = Files.createDirectory(dir.resolve("outbox"));
    KeyPair integration = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    keyFile = dir.resolve("integration.key");
    writeSecret(keyFile, Base64.getEncoder().encodeToString(integration.getPrivate().getEncoded()));
    KeyPair release = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    releasePrivate = release.getPrivate();
    releaseFile = dir.resolve("release.pub");
    Files.writeString(
        releaseFile,
        Base64.getEncoder().encodeToString(release.getPublic().getEncoded()),
        StandardCharsets.US_ASCII);
    // The release key is read-only for its owner and readable by the runner; the inbox is not
    // writable
    // by others. Both are checked by the configuration on POSIX hosts.
    restrictPermissions(releaseFile, "rw-r--r--");
    restrictPermissions(inbox, "rwxr-xr-x");
    restrictPermissions(outbox, "rwxr-xr-x");
    clock = Clock.fixed(NOW, ZoneOffset.UTC);
    service = serviceWith(configured(Duration.ofMinutes(30), 20), clock);
  }

  /** POSIX only; on other systems the configuration check itself fails closed. */
  private static void restrictPermissions(Path path, String perms) throws IOException {
    try {
      Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(perms));
    } catch (UnsupportedOperationException e) {
      // non-POSIX: nothing to restrict
    }
  }

  /**
   * Writes a secret so that it is never readable by others, even for an instant: on POSIX the file
   * is created with owner-only mode in one step. On other systems the configuration check fails
   * closed.
   */
  static void writeSecret(Path path, String text) throws IOException {
    try {
      Files.createFile(
          path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    } catch (UnsupportedOperationException e) {
      Files.createFile(path);
    }
    Files.writeString(path, text, StandardCharsets.US_ASCII);
  }

  private OmegaHandoffProperties configured(Duration ttl, int maxPending) {
    return new OmegaHandoffProperties(
        true,
        inbox,
        outbox,
        keyFile,
        releaseFile,
        "test-key-1",
        ttl,
        maxPending,
        Duration.ofSeconds(60),
        Duration.ofHours(24));
  }

  private OmegaHandoffService serviceWith(OmegaHandoffProperties props, Clock at) {
    return new OmegaHandoffService(props, ledger, audit, at, transactions);
  }

  private static Clock at(Instant instant) {
    return Clock.fixed(instant, ZoneOffset.UTC);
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

  /** Canonical JSON with a release signature added, as the runner would publish it. */
  private String sealed(Map<String, Object> body) throws Exception {
    Map<String, Object> copy = new LinkedHashMap<>(body);
    copy.put("signature", sign(releasePrivate, OmegaCanonical.bytes(body)));
    return OmegaCanonical.of(copy);
  }

  private static String sign(PrivateKey key, byte[] message) throws Exception {
    Signature signer = Signature.getInstance("Ed25519");
    signer.initSign(key);
    signer.update(message);
    return Base64.getEncoder().encodeToString(signer.sign());
  }

  private Map<String, Object> resultBody(UUID runId, String digest) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("schema", OmegaHandoffService.SCHEMA_RESULT);
    body.put("version", "1");
    body.put("run_id", runId.toString());
    body.put("request_sha256", digest);
    body.put("state", "SUCCEEDED");
    body.put("provenance", "SYNTHETIC");
    body.put("label", OmegaHandoffService.LABEL);
    body.put("at", ENVELOPE_AT);
    body.put("evaluator", Map.of("status", "NOT_RUN", "reason", "NO_EVALUATOR_RELEASE_PATH"));
    body.put("output", Map.of("engine", OmegaHandoffService.ENGINE, "n", "25"));
    return body;
  }

  private String successEnvelope(UUID runId, String digest) throws Exception {
    return sealed(resultBody(runId, digest));
  }

  private Map<String, Object> statusBody(UUID runId, String digest, String state) {
    Map<String, Object> status = new LinkedHashMap<>();
    status.put("schema", OmegaHandoffService.SCHEMA_STATUS);
    status.put("version", "1");
    status.put("run_id", runId.toString());
    status.put("request_sha256", digest);
    status.put("state", state);
    status.put("at", ENVELOPE_AT);
    return status;
  }

  private String sealedHeartbeat(String at) throws Exception {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("schema", OmegaHandoffService.SCHEMA_HEARTBEAT);
    body.put("version", "1");
    body.put("at", at);
    body.put("rejected_files", "0");
    body.put("errors", "0");
    body.put("status_repairs", "0");
    body.put("durability_degraded", "0");
    return sealed(body);
  }

  private String stateOf(UUID runId) {
    return jdbc.sql("select state from omega_handoff_run where run_id = :id")
        .param("id", runId)
        .query(String.class)
        .single();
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
    assertThat(stateOf(runId)).isEqualTo("PENDING");
    assertThat(
            jdbc.sql(
                    "select count(*) from audit_event where action = 'OMEGA_RUN_SUBMITTED' and actor = 'owner'")
                .query(Long.class)
                .single())
        .isGreaterThanOrEqualTo(1L);
  }

  @Test
  void aRunIsSucceededOnlyWhenTheReleaseSignedResultBindsToTheExactRequest() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    assertThat(service.status(runId.toString()).state()).isEqualTo("QUEUED");

    writeOutbox(runId, "result.json", successEnvelope(runId, sha256Of(requestFile(runId))));
    var status = service.status(runId.toString());

    assertThat(status.state()).isEqualTo("SUCCEEDED");
    assertThat(status.output()).containsEntry("n", "25");
    assertThat(status.evaluatorStatus()).isEqualTo("NOT_RUN");
    assertThat(status.label()).isEqualTo(OmegaHandoffService.LABEL);
    assertThat(stateOf(runId)).isEqualTo("TERMINAL");
  }

  @Test
  void anUnsignedResultIsNeverAccepted() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    String digest = sha256Of(requestFile(runId));
    // The copied request digest is correlation, not authentication.
    writeOutbox(runId, "result.json", OmegaCanonical.of(resultBody(runId, digest)));

    assertThat(service.status(runId.toString()))
        .satisfies(s -> {
          assertThat(s.state()).isEqualTo("INVALID");
          assertThat(s.reason()).isEqualTo("UNSIGNED");
          assertThat(s.output()).isEmpty();
        });
  }

  @Test
  void aResultSignedByAnotherKeyIsNeverAccepted() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    String digest = sha256Of(requestFile(runId));
    KeyPair other = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    Map<String, Object> body = resultBody(runId, digest);
    Map<String, Object> forged = new LinkedHashMap<>(body);
    forged.put("signature", sign(other.getPrivate(), OmegaCanonical.bytes(body)));
    writeOutbox(runId, "result.json", OmegaCanonical.of(forged));

    assertThat(service.status(runId.toString()).reason()).isEqualTo("BAD_SIGNATURE");
  }

  @Test
  void aResultWithAWrongDigestIsInvalidNotSuccess() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    writeOutbox(runId, "result.json", successEnvelope(runId, "0".repeat(64)));

    assertThat(service.status(runId.toString()))
        .satisfies(s -> {
          assertThat(s.state()).isEqualTo("INVALID");
          assertThat(s.reason()).isEqualTo("REQUEST_DIGEST");
          assertThat(s.output()).isEmpty();
        });
  }

  @Test
  void aResultForAnotherRunIsInvalid() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    writeOutbox(
        runId, "result.json", successEnvelope(UUID.randomUUID(), sha256Of(requestFile(runId))));

    assertThat(service.status(runId.toString()).reason()).isEqualTo("RUN_ID");
  }

  @Test
  void aSignedResultWithTheWrongLabelOrEvaluatorStatusIsInvalid() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    String digest = sha256Of(requestFile(runId));

    Map<String, Object> relabelled = resultBody(runId, digest);
    relabelled.put("label", "REAL");
    writeOutbox(runId, "result.json", sealed(relabelled));
    assertThat(service.status(runId.toString()).reason()).isEqualTo("LABEL");

    Map<String, Object> passed = resultBody(runId, digest);
    passed.put("evaluator", Map.of("status", "PASSED", "reason", "NO_EVALUATOR_RELEASE_PATH"));
    writeOutbox(runId, "result.json", sealed(passed));
    assertThat(service.status(runId.toString()).reason()).isEqualTo("EVALUATOR");
  }

  @Test
  void unknownFieldsAndOutOfRangeNAreRefusedEvenWhenSigned() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    String digest = sha256Of(requestFile(runId));

    Map<String, Object> extra = resultBody(runId, digest);
    extra.put("notes", "hello");
    writeOutbox(runId, "result.json", sealed(extra));
    assertThat(service.status(runId.toString()).reason()).isEqualTo("UNKNOWN_FIELD");

    Map<String, Object> zero = resultBody(runId, digest);
    zero.put("output", Map.of("engine", OmegaHandoffService.ENGINE, "n", "0"));
    writeOutbox(runId, "result.json", sealed(zero));
    assertThat(service.status(runId.toString()).reason()).isEqualTo("OUTPUT");

    Map<String, Object> huge = resultBody(runId, digest);
    huge.put("output", Map.of("engine", OmegaHandoffService.ENGINE, "n", "1000001"));
    writeOutbox(runId, "result.json", sealed(huge));
    assertThat(service.status(runId.toString()).reason()).isEqualTo("OUTPUT");
  }

  @Test
  void malformedDuplicateKeyAndTrailingTokenResultsAreInvalid() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    writeOutbox(runId, "result.json", "{\"schema\":\"omega.handoff.result\",\"schema\":\"x\"");
    assertThat(service.status(runId.toString()).reason()).isEqualTo("MALFORMED");

    writeOutbox(runId, "result.json", "{\"schema\":\"omega.handoff.result\",\"schema\":\"x\"}");
    assertThat(service.status(runId.toString()).reason()).isEqualTo("MALFORMED");

    String valid = successEnvelope(runId, sha256Of(requestFile(runId)));
    writeOutbox(runId, "result.json", valid + " trailing");
    assertThat(service.status(runId.toString()).reason()).isEqualTo("MALFORMED");
  }

  @Test
  void anOversizedResultFileIsRefusedUnread() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    writeOutbox(runId, "result.json", "x".repeat(20 * 1024));

    assertThat(service.status(runId.toString()).state()).isEqualTo("INVALID");
  }

  @Test
  void aResultFileThatIsALinkIsNeverFollowed() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    Path elsewhere = dir.resolve("elsewhere.json");
    Files.writeString(
        elsewhere, successEnvelope(runId, sha256Of(requestFile(runId))), StandardCharsets.US_ASCII);
    try {
      Files.createSymbolicLink(outbox.resolve(runId + ".result.json"), elsewhere);
    } catch (IOException | UnsupportedOperationException e) {
      assumeTrue(false, "symbolic links unavailable on this host");
    }

    assertThat(service.status(runId.toString()).state()).isNotEqualTo("SUCCEEDED");
  }

  @Test
  void aTerminalStatusWithoutAVerifiedResultIsNotAResult() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    writeOutbox(
        runId, "status.json", sealed(statusBody(runId, sha256Of(requestFile(runId)), "SUCCEEDED")));

    var seen = service.status(runId.toString());
    assertThat(seen.state()).isEqualTo("RUNNING");
    assertThat(seen.reason()).isEqualTo("RESULT_NOT_VERIFIED_YET");
    assertThat(seen.evaluatorStatus()).isNull();
  }

  @Test
  void aRunThatMissedItsDeadlineTimesOutEvenWithAStatusFile() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    writeOutbox(
        runId, "status.json", sealed(statusBody(runId, sha256Of(requestFile(runId)), "RUNNING")));
    OmegaHandoffService later =
        serviceWith(configured(Duration.ofMinutes(30), 20), at(NOW.plus(Duration.ofHours(1))));

    assertThat(later.status(runId.toString()).state()).isEqualTo("TIMED_OUT");
    assertThat(stateOf(runId)).isEqualTo("TERMINAL");
  }

  @Test
  void aRunInTheGraceWindowShowsGraceUntilAValidResultOrTheDecisionDeadline() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    // Expires at 11:30; the decision deadline is 11:31 (expiry plus the clock skew).
    OmegaHandoffService inGrace =
        serviceWith(
            configured(Duration.ofMinutes(30), 20), at(Instant.parse("2026-12-15T11:30:30Z")));

    var seen = inGrace.status(runId.toString());
    assertThat(seen.state()).isEqualTo("RUNNING");
    assertThat(seen.reason()).isEqualTo("DEADLINE_GRACE");
    assertThat(stateOf(runId)).isEqualTo("PENDING");
  }

  @Test
  void aValidResultInTheGraceWindowIsAcceptedAndItsDigestAndSignedTimeArePersisted()
      throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    Map<String, Object> body = resultBody(runId, sha256Of(requestFile(runId)));
    body.put("at", "2026-12-15T11:30:30Z");
    writeOutbox(runId, "result.json", sealed(body));
    OmegaHandoffService inGrace =
        serviceWith(
            configured(Duration.ofMinutes(30), 20), at(Instant.parse("2026-12-15T11:30:45Z")));

    assertThat(inGrace.status(runId.toString()).state()).isEqualTo("SUCCEEDED");
    String storedDigest =
        jdbc.sql("select outcome_envelope_sha256 from omega_handoff_run where run_id = :id")
            .param("id", runId)
            .query(String.class)
            .single();
    assertThat(storedDigest).isEqualTo(sha256Of(outbox.resolve(runId + ".result.json")));
    java.sql.Timestamp signedAt =
        jdbc.sql("select outcome_signed_at from omega_handoff_run where run_id = :id")
            .param("id", runId)
            .query(java.sql.Timestamp.class)
            .single();
    assertThat(signedAt.toInstant()).isEqualTo(Instant.parse("2026-12-15T11:30:30Z"));
  }

  @Test
  void theFirstObservationDecidesAndTheOutcomeIsFinal() throws Exception {
    // Run A: polled after the deadline with no result, so it times out first.
    UUID timedOut = UUID.fromString(service.submit(golden(), "owner").runId());
    OmegaHandoffService late =
        serviceWith(
            configured(Duration.ofMinutes(30), 20), at(Instant.parse("2026-12-15T11:45:00Z")));
    assertThat(late.status(timedOut.toString()).state()).isEqualTo("TIMED_OUT");

    // A valid result signed inside the window appears afterwards and does not change the decision.
    Map<String, Object> lateResult = resultBody(timedOut, sha256Of(requestFile(timedOut)));
    lateResult.put("at", "2026-12-15T11:20:00Z");
    writeOutbox(timedOut, "result.json", sealed(lateResult));
    assertThat(late.status(timedOut.toString()).state()).isEqualTo("TIMED_OUT");

    // Run B: the same valid result, first observed after the deadline and never polled before, is
    // accepted. Arrival and observation order decide the outcome; the signed time bounds it.
    UUID accepted = UUID.fromString(service.submit(golden(), "owner").runId());
    Map<String, Object> result = resultBody(accepted, sha256Of(requestFile(accepted)));
    result.put("at", "2026-12-15T11:20:00Z");
    writeOutbox(accepted, "result.json", sealed(result));
    assertThat(late.status(accepted.toString()).state()).isEqualTo("SUCCEEDED");
  }

  @Test
  void aResultSignedInsideTheWindowIsAcceptedHoursLaterWhenFirstObserved() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    Map<String, Object> body = resultBody(runId, sha256Of(requestFile(runId)));
    body.put("at", "2026-12-15T11:20:00Z");
    writeOutbox(runId, "result.json", sealed(body));
    OmegaHandoffService muchLater =
        serviceWith(
            configured(Duration.ofMinutes(30), 20), at(Instant.parse("2026-12-15T14:00:00Z")));

    assertThat(muchLater.status(runId.toString()).state()).isEqualTo("SUCCEEDED");
    assertThat(stateOf(runId)).isEqualTo("TERMINAL");
  }

  @Test
  void aRunInItsGraceWindowStillHoldsCapacityAndFreesItOnceDecided() throws Exception {
    OmegaHandoffService one = serviceWith(configured(Duration.ofMinutes(30), 1), at(NOW));
    UUID first = UUID.fromString(one.submit(golden(), "owner").runId());
    OmegaHandoffService inGrace =
        serviceWith(
            configured(Duration.ofMinutes(30), 1), at(Instant.parse("2026-12-15T11:30:30Z")));
    assertThatThrownBy(() -> inGrace.submit(golden(), "owner"))
        .satisfies(e -> assertThat(((HandoffException) e).code()).isEqualTo("TOO_MANY_PENDING"));

    // Past the decision deadline (11:31) the first run is timed out and no longer holds a slot.
    OmegaHandoffService afterDeadline =
        serviceWith(
            configured(Duration.ofMinutes(30), 1), at(Instant.parse("2026-12-15T11:32:00Z")));
    assertThat(afterDeadline.submit(golden(), "owner").state()).isEqualTo("QUEUED");
    assertThat(stateOf(first)).isEqualTo("TERMINAL");
  }

  @Test
  void aSubmittingRunNeverExposesAValidResultBeforeItIsRecorded() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    jdbc.sql("update omega_handoff_run set state = 'SUBMITTING' where run_id = :id")
        .param("id", runId)
        .update();
    writeOutbox(runId, "result.json", sealed(resultBody(runId, sha256Of(requestFile(runId)))));

    var seen = service.status(runId.toString());
    assertThat(seen.state()).isEqualTo("SUBMITTING");
    assertThat(seen.output()).isEmpty();
    assertThat(seen.evaluatorStatus()).isNull();
    assertThat(stateOf(runId)).isEqualTo("SUBMITTING");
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
  void theServiceFailsClosedWhenDisabledOrUnconfiguredAndNeverInventsAHealthyState() {
    var disabled =
        serviceWith(
            new OmegaHandoffProperties(
                false, inbox, outbox, keyFile, releaseFile, "test-key-1", null, null, null, null),
            clock);
    assertThatThrownBy(() -> disabled.submit(golden(), "owner"))
        .satisfies(e -> assertThat(((HandoffException) e).code()).isEqualTo("NOT_CONFIGURED"));
    assertThat(disabled.health().status()).isEqualTo("NOT_CONFIGURED");

    var unconfigured =
        serviceWith(
            new OmegaHandoffProperties(true, null, null, null, null, null, null, null, null, null),
            clock);
    assertThat(unconfigured.health().status()).isEqualTo("NOT_CONFIGURED");
  }

  @Test
  void keysInsideTheExchangeFoldersOrSharedBetweenRolesAreRefused() {
    var keyInOutbox =
        new OmegaHandoffProperties(
            true,
            inbox,
            outbox,
            outbox.resolve("k"),
            releaseFile,
            "test-key-1",
            null,
            null,
            null,
            null);
    assertThat(keyInOutbox.configurationProblem()).contains("outside the inbox and outbox");

    var sharedKey =
        new OmegaHandoffProperties(
            true, inbox, outbox, keyFile, keyFile, "test-key-1", null, null, null, null);
    assertThat(sharedKey.configurationProblem()).contains("must be different");

    var nested =
        new OmegaHandoffProperties(
            true,
            inbox,
            inbox.resolve("deeper"),
            keyFile,
            releaseFile,
            "test-key-1",
            null,
            null,
            null,
            null);
    assertThat(nested.configurationProblem()).contains("non-nested");
  }

  @Test
  void aBadKeyIdFailsAtConfigurationNotAtSigning() {
    assertThatThrownBy(() ->
            new OmegaHandoffProperties(
                true, inbox, outbox, keyFile, releaseFile, "Bad Key/../1", null, null, null, null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("key-id");
  }

  @Test
  void theQueueRefusesWhenTheInboxIsFull() {
    OmegaHandoffService tight = serviceWith(configured(Duration.ofMinutes(30), 1), clock);
    tight.submit(golden(), "owner");

    assertThatThrownBy(() -> tight.submit(golden(), "owner"))
        .satisfies(e -> assertThat(((HandoffException) e).code()).isEqualTo("TOO_MANY_PENDING"));
  }

  @Test
  void aCompletedRunFreesItsSlotForTheNextSubmit() throws Exception {
    OmegaHandoffService tight = serviceWith(configured(Duration.ofMinutes(30), 1), clock);
    UUID first = UUID.fromString(tight.submit(golden(), "owner").runId());
    writeOutbox(first, "result.json", successEnvelope(first, sha256Of(requestFile(first))));
    assertThat(tight.status(first.toString()).state()).isEqualTo("SUCCEEDED");

    assertThat(tight.submit(golden(), "owner").state()).isEqualTo("QUEUED");
  }

  @Test
  void anExpiredRunNoLongerCountsAgainstTheQueue() {
    OmegaHandoffService tight = serviceWith(configured(Duration.ofMinutes(30), 1), clock);
    tight.submit(golden(), "owner");
    OmegaHandoffService later =
        serviceWith(configured(Duration.ofMinutes(30), 1), at(NOW.plus(Duration.ofHours(1))));

    assertThat(later.submit(golden(), "owner").state()).isEqualTo("QUEUED");
  }

  @Test
  void aFailedPublishIsRecordedAsFailedAndNeverCountsAsPending() throws Exception {
    Files.delete(inbox);
    assertThatThrownBy(() -> service.submit(golden(), "owner"))
        .satisfies(e -> assertThat(((HandoffException) e).code()).isEqualTo("INBOX_UNAVAILABLE"));

    List<String> states =
        jdbc.sql("select state from omega_handoff_run where submitted_by = 'owner'")
            .query(String.class)
            .list();
    assertThat(states).contains("FAILED");
  }

  @Test
  void requestFilesPastRetentionAreRemovedAndTheRunIsClosed() throws Exception {
    UUID old = UUID.fromString(service.submit(golden(), "owner").runId());
    OmegaHandoffService muchLater =
        serviceWith(configured(Duration.ofMinutes(30), 20), at(NOW.plus(Duration.ofDays(2))));

    muchLater.submit(golden(), "owner");

    assertThat(Files.exists(requestFile(old))).isFalse();
    assertThat(stateOf(old)).isEqualTo("CLOSED");
    assertThat(muchLater.status(old.toString()).reason()).isEqualTo("RETENTION_ELAPSED");
  }

  @Test
  void aCompletedRunFreesItsSlotWithoutAnyonePollingIt() throws Exception {
    OmegaHandoffService tight = serviceWith(configured(Duration.ofMinutes(30), 1), clock);
    UUID first = UUID.fromString(tight.submit(golden(), "owner").runId());
    writeOutbox(first, "result.json", successEnvelope(first, sha256Of(requestFile(first))));

    assertThat(tight.submit(golden(), "owner").state()).isEqualTo("QUEUED");
    assertThat(stateOf(first)).isEqualTo("TERMINAL");
  }

  @Test
  void aDecidedOutcomeNeverChangesWhenTheFilesChange() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    writeOutbox(runId, "result.json", successEnvelope(runId, sha256Of(requestFile(runId))));
    assertThat(service.status(runId.toString()).state()).isEqualTo("SUCCEEDED");

    // Replacing or removing the envelope afterwards changes nothing.
    Map<String, Object> other = resultBody(runId, sha256Of(requestFile(runId)));
    other.put("output", Map.of("engine", OmegaHandoffService.ENGINE, "n", "2"));
    writeOutbox(runId, "result.json", sealed(other));
    assertThat(service.status(runId.toString()).output()).containsEntry("n", "25");
    Files.delete(outbox.resolve(runId + ".result.json"));
    assertThat(service.status(runId.toString()).state()).isEqualTo("SUCCEEDED");
  }

  @Test
  void aLateSignedSuccessCannotOverrideATimeout() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    OmegaHandoffService later =
        serviceWith(configured(Duration.ofMinutes(30), 20), at(NOW.plus(Duration.ofHours(1))));
    assertThat(later.status(runId.toString()).state()).isEqualTo("TIMED_OUT");

    writeOutbox(runId, "result.json", successEnvelope(runId, sha256Of(requestFile(runId))));
    var after = later.status(runId.toString());
    assertThat(after.state()).isEqualTo("TIMED_OUT");
    assertThat(after.output()).isEmpty();
  }

  @Test
  void aResultStampedAfterTheDeadlineIsNotAccepted() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    Map<String, Object> late = resultBody(runId, sha256Of(requestFile(runId)));
    late.put("at", "2026-12-15T13:00:00Z");
    writeOutbox(runId, "result.json", sealed(late));
    OmegaHandoffService afterDeadline =
        serviceWith(configured(Duration.ofMinutes(30), 20), at(NOW.plus(Duration.ofHours(2))));

    assertThat(afterDeadline.status(runId.toString()).state()).isEqualTo("TIMED_OUT");
  }

  @Test
  void aResultAboveTheRequestedMaximumNIsRefused() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId()); // max_n 1000
    Map<String, Object> body = resultBody(runId, sha256Of(requestFile(runId)));
    body.put("output", Map.of("engine", OmegaHandoffService.ENGINE, "n", "1001"));
    writeOutbox(runId, "result.json", sealed(body));

    assertThat(service.status(runId.toString()).reason()).isEqualTo("OUTPUT");
  }

  @Test
  void parametersOutsideThePowerDomainAreRefused() {
    assertCode(
        new ExperimentRequest("power.required_n", "0", "2.0", "0.05", "0.8", "upper", 1000),
        "BAD_DOMAIN");
    assertCode(
        new ExperimentRequest("power.required_n", "1.0", "-2", "0.05", "0.8", "upper", 1000),
        "BAD_DOMAIN");
    assertCode(
        new ExperimentRequest("power.required_n", "1.0", "2.0", "1", "0.8", "upper", 1000),
        "BAD_DOMAIN");
    assertCode(
        new ExperimentRequest("power.required_n", "1.0", "2.0", "0.05", "0", "upper", 1000),
        "BAD_DOMAIN");
  }

  @Test
  void aReservedRunWhosePublishLeftAMatchingFileIsAdoptedWithItsAudit() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    jdbc.sql("update omega_handoff_run set state = 'SUBMITTING' where run_id = :id")
        .param("id", runId)
        .update();
    OmegaHandoffService later =
        serviceWith(configured(Duration.ofMinutes(30), 20), at(NOW.plus(Duration.ofMinutes(5))));

    later.submit(golden(), "owner");

    assertThat(stateOf(runId)).isEqualTo("PENDING");
    assertThat(
            jdbc.sql(
                    "select count(*) from audit_event where action = 'OMEGA_RUN_SUBMITTED' and target_id = :id and details->>'recovered' = 'true'")
                .param("id", runId.toString())
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  @Test
  void aReservedRunWithAMismatchedFileIsFailedNotAdopted() throws Exception {
    UUID runId = UUID.fromString(service.submit(golden(), "owner").runId());
    jdbc.sql("update omega_handoff_run set state = 'SUBMITTING' where run_id = :id")
        .param("id", runId)
        .update();
    Files.writeString(requestFile(runId), "{}", StandardCharsets.US_ASCII);
    OmegaHandoffService later =
        serviceWith(configured(Duration.ofMinutes(30), 20), at(NOW.plus(Duration.ofMinutes(5))));

    later.submit(golden(), "owner");

    assertThat(stateOf(runId)).isEqualTo("FAILED");
  }

  @Test
  void configurationRefusesAnyLinkInAConfiguredPath() throws Exception {
    Path real = Files.createDirectory(dir.resolve("real-inbox"));
    Path link = dir.resolve("linked-inbox");
    try {
      Files.createSymbolicLink(link, real);
    } catch (IOException | UnsupportedOperationException e) {
      assumeTrue(false, "symbolic links unavailable on this host");
    }
    var linked =
        new OmegaHandoffProperties(
            true, link, outbox, keyFile, releaseFile, "test-key-1", null, null, null, null);

    assertThat(linked.configurationProblem()).contains("link");
  }

  @Test
  void aWritableInboxIsRefusedOnPosixHosts() throws Exception {
    assumeTrue(
        Files.getFileAttributeView(inbox, PosixFileAttributeView.class) != null,
        "POSIX permissions only");
    Files.setPosixFilePermissions(inbox, PosixFilePermissions.fromString("rwxrwxrwx"));

    assertThat(configured(Duration.ofMinutes(30), 20).configurationProblem())
        .contains("writable by group or others");
  }

  @Test
  void heartbeatAgeBoundsAreEnforcedAtConfiguration() {
    assertThatThrownBy(() ->
            new OmegaHandoffProperties(
                true,
                inbox,
                outbox,
                keyFile,
                releaseFile,
                "test-key-1",
                null,
                null,
                Duration.ZERO,
                null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("heartbeat-max-age");
  }

  @Test
  void healthReflectsTheRunnersSignedHeartbeatAndNeverAssumesOne() throws Exception {
    assertThat(service.health().status()).isEqualTo("NO_RUNNER");

    Path beat = outbox.resolve("heartbeat.json");
    Files.writeString(beat, sealedHeartbeat("2026-12-15T10:00:00Z"), StandardCharsets.US_ASCII);
    assertThat(service.health().status()).isEqualTo("STALE");

    Files.writeString(beat, sealedHeartbeat("2026-12-15T10:59:59Z"), StandardCharsets.US_ASCII);
    assertThat(service.health().status()).isEqualTo("READY");

    Files.writeString(beat, sealedHeartbeat("2026-12-15T11:30:00Z"), StandardCharsets.US_ASCII);
    assertThat(service.health().reason()).isEqualTo("HEARTBEAT_FROM_THE_FUTURE");

    Files.writeString(
        beat,
        "{\"at\":\"2026-12-15T10:59:59Z\",\"rejected_files\":\"0\",\"schema\":\"omega.handoff.heartbeat\",\"version\":\"1\"}",
        StandardCharsets.US_ASCII);
    assertThat(service.health().reason()).isEqualTo("UNSIGNED");
  }
}
