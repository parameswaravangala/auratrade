package com.auratrade.omegabridge;

import com.auratrade.platform.audit.AuditLog;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * OM-36 signed offline handoff to the Omega research runner (ChatGPT-approved Option 1, synthetic
 * demonstrator only). AuraTrade writes a signed request file into the inbox and reads status and
 * results from the outbox. No network, no HTTP into Omega, no evaluator, vault or key access.
 *
 * <p>Results are not trusted because they exist: a result is shown only if it is recorded in this
 * ledger, has the expected schema and version, binds to the run ID, carries the digest of the exact
 * request file AuraTrade wrote, and carries the synthetic label. Anything else is INVALID.
 */
@Service
public class OmegaHandoffService {

  public static final String LABEL = "SYNTHETIC / NOT SCIENTIFICALLY VALIDATED";
  public static final String EXPERIMENT = "power.required_n";
  static final String SCHEMA_REQUEST = "omega.handoff.request";
  static final String SCHEMA_RESULT = "omega.handoff.result";
  static final String SCHEMA_HEARTBEAT = "omega.handoff.heartbeat";
  static final String VERSION = "1";
  static final long MAX_FILE_BYTES = 64L * 1024;
  static final int MAX_N = 1_000_000;

  private static final Pattern RUN_ID =
      Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");
  private static final Pattern NUMBER = Pattern.compile("^-?\\d+(\\.\\d+)?$");
  private static final DateTimeFormatter ISO_UTC =
      DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

  /** The only input a caller supplies. Every number is a string, as in the signed bytes. */
  public record ExperimentRequest(
      String experiment,
      String delta,
      String sigma,
      String alpha,
      String target,
      String direction,
      Integer maxN) {}

  public record Receipt(
      String runId, String state, String label, String provenance, Instant expiresAt) {}

  public record RunStatus(
      String runId,
      String state,
      String reason,
      String label,
      String provenance,
      Instant expiresAt,
      Map<String, String> output) {}

  public record Health(String status, String reason) {}

  /** A refusal with a fixed code. The code is the only text returned to the caller. */
  public static final class HandoffException extends RuntimeException {
    private final String code;

    HandoffException(String code) {
      super(code);
      this.code = code;
    }

    public String code() {
      return code;
    }
  }

  private final OmegaHandoffProperties props;
  private final OmegaRunLedger ledger;
  private final AuditLog audit;
  private final Clock clock;

  public OmegaHandoffService(
      OmegaHandoffProperties props, OmegaRunLedger ledger, AuditLog audit, Clock clock) {
    this.props = props;
    this.ledger = ledger;
    this.audit = audit;
    this.clock = clock;
  }

  public Receipt submit(ExperimentRequest request, String submittedBy) {
    if (!props.configured()) {
      throw new HandoffException("NOT_CONFIGURED");
    }
    Map<String, String> params = validate(request);
    if (pendingCount() >= props.maxPending()) {
      throw new HandoffException("TOO_MANY_PENDING");
    }
    Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
    Instant expires = now.plus(props.ttl());
    UUID runId = UUID.randomUUID();

    Map<String, Object> body = new LinkedHashMap<>();
    body.put("schema", SCHEMA_REQUEST);
    body.put("version", VERSION);
    body.put("run_id", runId.toString());
    body.put("experiment", EXPERIMENT);
    body.put("params", params);
    body.put("provenance", "SYNTHETIC");
    body.put("created_at", ISO_UTC.format(now));
    body.put("expires_at", ISO_UTC.format(expires));
    body.put("key_id", props.keyId());
    String signature = sign(OmegaCanonical.bytes(body));
    body.put("signature", signature);
    byte[] file = OmegaCanonical.bytes(body);
    String digest = sha256(file);

    ledger.record(runId, EXPERIMENT, digest, submittedBy, now, expires);
    publish(runId, file);
    audit.record(
        submittedBy,
        "OMEGA_RUN_SUBMITTED",
        "omega_run",
        runId,
        null,
        Map.of("experiment", EXPERIMENT, "request_sha256", digest));
    return new Receipt(runId.toString(), "QUEUED", LABEL, "SYNTHETIC", expires);
  }

  public RunStatus status(String runIdText) {
    if (runIdText == null || !RUN_ID.matcher(runIdText).matches()) {
      throw new HandoffException("BAD_RUN_ID");
    }
    UUID runId = UUID.fromString(runIdText);
    OmegaRunLedger.Run run =
        ledger.find(runId).orElseThrow(() -> new HandoffException("NOT_FOUND"));
    Instant now = clock.instant();
    if (!props.configured()) {
      return new RunStatus(
          runIdText,
          "UNAVAILABLE",
          "NOT_CONFIGURED",
          LABEL,
          "SYNTHETIC",
          run.expiresAt(),
          Map.of());
    }
    Path result = props.outbox().resolve(runIdText + ".result.json");
    if (exists(result)) {
      return verifyResult(runIdText, run, result);
    }
    Path status = props.outbox().resolve(runIdText + ".status.json");
    if (exists(status)) {
      return readStatus(runIdText, run, status);
    }
    if (now.isAfter(run.expiresAt())) {
      return new RunStatus(
          runIdText, "TIMED_OUT", "NOT_PICKED_UP", LABEL, "SYNTHETIC", run.expiresAt(), Map.of());
    }
    return new RunStatus(runIdText, "QUEUED", null, LABEL, "SYNTHETIC", run.expiresAt(), Map.of());
  }

  /** Readiness from the runner's own heartbeat and the paths, never a fixed green state. */
  public Health health() {
    if (!props.configured()) {
      return new Health("NOT_CONFIGURED", "missing paths, key or key id");
    }
    if (!Files.isDirectory(props.inbox()) || !Files.isWritable(props.inbox())) {
      return new Health("UNAVAILABLE", "inbox missing or not writable");
    }
    if (!Files.isRegularFile(props.privateKey(), LinkOption.NOFOLLOW_LINKS)) {
      return new Health("UNAVAILABLE", "signing key missing");
    }
    Path beat = props.outbox().resolve("heartbeat.json");
    if (!exists(beat)) {
      return new Health("NO_RUNNER", "no heartbeat from the research runner");
    }
    try {
      JsonNode node = JSON.readTree(readBounded(beat));
      if (!SCHEMA_HEARTBEAT.equals(text(node, "schema"))
          || !VERSION.equals(text(node, "version"))) {
        return new Health("INVALID", "heartbeat schema");
      }
      Instant at = parseIso(text(node, "at"));
      if (at == null) {
        return new Health("INVALID", "heartbeat time");
      }
      if (clock.instant().minus(props.heartbeatMaxAge()).isAfter(at)) {
        return new Health(
            "STALE", "heartbeat older than " + props.heartbeatMaxAge().toSeconds() + " seconds");
      }
      return new Health("READY", "runner heartbeat current");
    } catch (IOException | RuntimeException e) {
      return new Health("INVALID", "heartbeat unreadable");
    }
  }

  Map<String, String> validate(ExperimentRequest r) {
    if (r == null) {
      throw new HandoffException("MISSING_BODY");
    }
    if (!EXPERIMENT.equals(r.experiment())) {
      throw new HandoffException("EXPERIMENT_NOT_ALLOWED");
    }
    Map<String, String> params = new LinkedHashMap<>();
    params.put("delta", number(r.delta()));
    params.put("sigma", number(r.sigma()));
    params.put("alpha", number(r.alpha()));
    params.put("target", number(r.target()));
    if (r.direction() == null
        || !java.util.Set.of("upper", "lower", "two_sided").contains(r.direction())) {
      throw new HandoffException("BAD_DIRECTION");
    }
    params.put("direction", r.direction());
    if (r.maxN() == null || r.maxN() < 1 || r.maxN() > MAX_N) {
      throw new HandoffException("BAD_MAX_N");
    }
    params.put("max_n", r.maxN().toString());
    return params;
  }

  private static String number(String value) {
    if (value == null || !NUMBER.matcher(value).matches()) {
      throw new HandoffException("BAD_NUMBER");
    }
    if (!Double.isFinite(new BigDecimal(value).doubleValue())) {
      throw new HandoffException("BAD_NUMBER");
    }
    return value;
  }

  private RunStatus verifyResult(String runIdText, OmegaRunLedger.Run run, Path path) {
    try {
      JsonNode node = JSON.readTree(readBounded(path));
      String state = text(node, "state");
      boolean terminal =
          state != null
              && java.util.Set.of("SUCCEEDED", "FAILED", "REJECTED", "EXPIRED").contains(state);
      if (!SCHEMA_RESULT.equals(text(node, "schema"))
          || !VERSION.equals(text(node, "version"))
          || !runIdText.equals(text(node, "run_id"))
          || !run.requestSha256().equals(text(node, "request_sha256"))
          || !"SYNTHETIC".equals(text(node, "provenance"))
          || !LABEL.equals(text(node, "label"))
          || !terminal
          || !"NOT_RUN".equals(text(node.path("evaluator"), "status"))) {
        return invalid(runIdText, run, "RESULT_DOES_NOT_BIND");
      }
      Map<String, String> output = new LinkedHashMap<>();
      if ("SUCCEEDED".equals(state)) {
        JsonNode out = node.path("output");
        String n = text(out, "n");
        if (n == null || !n.matches("^[0-9]{1,7}$")) {
          return invalid(runIdText, run, "RESULT_OUTPUT_INVALID");
        }
        output.put("n", n);
        output.put("engine", text(out, "engine"));
      }
      String reason = state.equals("SUCCEEDED") ? null : text(node, "error");
      return new RunStatus(runIdText, state, reason, LABEL, "SYNTHETIC", run.expiresAt(), output);
    } catch (IOException | RuntimeException e) {
      return invalid(runIdText, run, "RESULT_UNREADABLE");
    }
  }

  private RunStatus readStatus(String runIdText, OmegaRunLedger.Run run, Path path) {
    try {
      JsonNode node = JSON.readTree(readBounded(path));
      String state = text(node, "state");
      if (!runIdText.equals(text(node, "run_id"))
          || !java.util.Set.of("ACCEPTED", "RUNNING").contains(state)) {
        return invalid(runIdText, run, "STATUS_DOES_NOT_BIND");
      }
      return new RunStatus(runIdText, state, null, LABEL, "SYNTHETIC", run.expiresAt(), Map.of());
    } catch (IOException | RuntimeException e) {
      return invalid(runIdText, run, "STATUS_UNREADABLE");
    }
  }

  private static RunStatus invalid(String runIdText, OmegaRunLedger.Run run, String reason) {
    return new RunStatus(
        runIdText, "INVALID", reason, LABEL, "SYNTHETIC", run.expiresAt(), Map.of());
  }

  private long pendingCount() {
    try (DirectoryStream<Path> files = Files.newDirectoryStream(props.inbox(), "*.request.json")) {
      long count = 0;
      for (Path ignored : files) {
        count++;
      }
      return count;
    } catch (IOException e) {
      throw new HandoffException("INBOX_UNAVAILABLE");
    }
  }

  private void publish(UUID runId, byte[] file) {
    Path tmp = props.inbox().resolve("." + runId + ".tmp");
    Path target = props.inbox().resolve(runId + ".request.json");
    try {
      Files.write(tmp, file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
      Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      throw new HandoffException("INBOX_UNAVAILABLE");
    }
  }

  private String sign(byte[] message) {
    try {
      PrivateKey key = loadKey(props.privateKey());
      Signature signer = Signature.getInstance("Ed25519");
      signer.initSign(key);
      signer.update(message);
      return Base64.getEncoder().encodeToString(signer.sign());
    } catch (Exception e) {
      throw new HandoffException("SIGNING_KEY_UNAVAILABLE");
    }
  }

  static PrivateKey loadKey(Path pem) throws Exception {
    String text = Files.readString(pem, StandardCharsets.US_ASCII);
    String body = text.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
    byte[] der = Base64.getDecoder().decode(body);
    return KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(der));
  }

  private static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static boolean exists(Path path) {
    try {
      BasicFileAttributes a =
          Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      return a.isRegularFile();
    } catch (IOException e) {
      return false;
    }
  }

  private static byte[] readBounded(Path path) throws IOException {
    BasicFileAttributes a =
        Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    if (!a.isRegularFile() || a.size() > MAX_FILE_BYTES) {
      throw new IOException("refused");
    }
    return Files.readAllBytes(path);
  }

  private static String text(JsonNode node, String field) {
    JsonNode value = node == null ? null : node.get(field);
    return value != null && value.isString() ? value.stringValue() : null;
  }

  private static Instant parseIso(String value) {
    if (value == null) {
      return null;
    }
    try {
      return OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant();
    } catch (RuntimeException e) {
      return null;
    }
  }
}
