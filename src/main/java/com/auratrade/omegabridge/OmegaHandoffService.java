package com.auratrade.omegabridge;

import com.auratrade.platform.audit.AuditLog;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * OM-36 signed offline handoff to the Omega research runner (ChatGPT-approved Option 1, synthetic
 * demonstrator only). AuraTrade writes a signed request file into the inbox and reads status,
 * heartbeat and results from the outbox. No network, no HTTP into Omega, no evaluator, vault or key
 * access.
 *
 * <p>Files written by the research side are not trusted because they exist or because they copy a
 * request digest. A status, heartbeat or result is used only if it is strictly parsed, carries only
 * allowlisted fields with string values, verifies against the separate release public key, binds to
 * the run and the exact request digest, and falls inside its time window. Anything else is INVALID
 * (or ignored, for a missing file). A signature shows who released the envelope, not that the
 * research is true; the label and the evaluator status are returned with every result.
 */
@Service
public class OmegaHandoffService {

  public static final String LABEL = "SYNTHETIC / NOT SCIENTIFICALLY VALIDATED";
  public static final String EXPERIMENT = "power.required_n";
  static final String ENGINE = "omega.feasibility.power.required_n";
  static final String SCHEMA_REQUEST = "omega.handoff.request";
  static final String SCHEMA_RESULT = "omega.handoff.result";
  static final String SCHEMA_STATUS = "omega.handoff.status";
  static final String SCHEMA_HEARTBEAT = "omega.handoff.heartbeat";
  static final String VERSION = "1";

  /** Same bound as the Python runner's reader (16 KiB). Larger files are refused unread. */
  static final long MAX_FILE_BYTES = 16L * 1024;

  static final int MAX_N = 1_000_000;
  static final int MAX_NUMBER_CHARS = 32;
  static final Duration CLOCK_SKEW = Duration.ofSeconds(60);
  static final Duration SUBMIT_GRACE = Duration.ofSeconds(60);
  static final int REAP_BATCH = 50;
  static final String NO_EVALUATOR_CODE = "NO_EVALUATOR_RELEASE_PATH";

  private static final Set<String> TERMINAL_STATES =
      Set.of("SUCCEEDED", "FAILED", "REJECTED", "EXPIRED");
  private static final Set<String> IN_FLIGHT_STATES = Set.of("ACCEPTED", "RUNNING");
  private static final Set<String> RUNNER_ERRORS =
      Set.of("RUNNER_ERROR", "TIMEOUT", "REJECTED_REQUEST", "EXPIRED");
  private static final Set<String> RESULT_KEYS =
      Set.of(
          "schema",
          "version",
          "run_id",
          "request_sha256",
          "state",
          "provenance",
          "label",
          "at",
          "evaluator",
          "output",
          "error");
  private static final Set<String> STATUS_KEYS =
      Set.of("schema", "version", "run_id", "request_sha256", "state", "at");
  private static final Set<String> HEARTBEAT_KEYS =
      Set.of("schema", "version", "at", "rejected_files");

  private static final Pattern RUN_ID =
      Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");
  private static final Pattern NUMBER = Pattern.compile("^-?\\d+(\\.\\d+)?$");
  private static final Pattern N_VALUE = Pattern.compile("^[1-9][0-9]{0,6}$");
  private static final Pattern COUNT = Pattern.compile("^(0|[1-9][0-9]{0,8})$");
  private static final DateTimeFormatter ISO_UTC =
      DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();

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

  /**
   * Current state of a run. {@code evaluatorStatus} is "NOT_RUN" only on a verified result: the
   * evaluator has not run, so the run is not evidence. Null otherwise.
   */
  public record RunStatus(
      String runId,
      String state,
      String reason,
      String label,
      String provenance,
      Instant expiresAt,
      Map<String, String> output,
      String evaluatorStatus) {}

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

  /** An envelope that failed a check. The reason is a fixed code from this class only. */
  static final class Refused extends Exception {
    private final String reason;

    Refused(String reason) {
      super(reason, null, false, false);
      this.reason = reason;
    }

    String reason() {
      return reason;
    }
  }

  private final OmegaHandoffProperties props;
  private final OmegaRunLedger ledger;
  private final AuditLog audit;
  private final Clock clock;
  private final TransactionTemplate tx;

  public OmegaHandoffService(
      OmegaHandoffProperties props,
      OmegaRunLedger ledger,
      AuditLog audit,
      Clock clock,
      PlatformTransactionManager transactions) {
    this.props = props;
    this.ledger = ledger;
    this.audit = audit;
    this.clock = clock;
    this.tx = new TransactionTemplate(transactions);
  }

  public Receipt submit(ExperimentRequest request, String submittedBy) {
    if (!props.configured()) {
      throw new HandoffException("NOT_CONFIGURED");
    }
    Map<String, String> params = validate(request);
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
    body.put("signature", sign(OmegaCanonical.bytes(body)));
    byte[] file = OmegaCanonical.bytes(body);
    String digest = sha256(file);

    reap(now);
    // Reserve capacity and record the run before anything is published. Counting is done under a
    // transaction-scoped lock, so concurrent submits cannot both take the last slot.
    tx.executeWithoutResult(s -> {
      ledger.lockCapacity();
      if (ledger.activeCount(now) >= props.maxPending()) {
        throw new HandoffException("TOO_MANY_PENDING");
      }
      ledger.insert(
          runId, EXPERIMENT, digest, submittedBy, OmegaRunLedger.SUBMITTING, now, expires);
    });
    try {
      publish(runId, file);
    } catch (HandoffException e) {
      tx.executeWithoutResult(s -> ledger.setState(runId, OmegaRunLedger.FAILED));
      throw e;
    }
    // Mark the run pending and audit it in one transaction. If this fails the run stays SUBMITTING
    // with its file in place; reap() adopts it as PENDING later, so no run is left unrecorded.
    tx.executeWithoutResult(s -> {
      ledger.setState(runId, OmegaRunLedger.PENDING);
      audit.record(
          submittedBy,
          "OMEGA_RUN_SUBMITTED",
          "omega_run",
          runId,
          null,
          Map.of("experiment", EXPERIMENT, "request_sha256", digest));
    });
    return new Receipt(runId.toString(), "QUEUED", LABEL, "SYNTHETIC", expires);
  }

  public RunStatus status(String runIdText) {
    if (runIdText == null || !RUN_ID.matcher(runIdText).matches()) {
      throw new HandoffException("BAD_RUN_ID");
    }
    UUID runId = UUID.fromString(runIdText);
    OmegaRunLedger.Run run =
        ledger.find(runId).orElseThrow(() -> new HandoffException("NOT_FOUND"));
    if (OmegaRunLedger.CLOSED.equals(run.state())) {
      return plain(runIdText, "CLOSED", "RETENTION_ELAPSED", run);
    }
    if (OmegaRunLedger.FAILED.equals(run.state())) {
      return plain(runIdText, "NOT_ACCEPTED", "INBOX_UNAVAILABLE", run);
    }
    if (props.configurationProblem() != null) {
      return plain(runIdText, "UNAVAILABLE", "NOT_CONFIGURED", run);
    }
    Instant now = clock.instant();

    Path result = props.outbox().resolve(runIdText + ".result.json");
    if (exists(result)) {
      RunStatus verified = verifyResult(runIdText, run, result, now);
      if (!"INVALID".equals(verified.state())) {
        ledger.closeOpen(runId);
      }
      return verified;
    }
    // Deadline first: a run with no verified result after its deadline is over, whatever a status
    // file says. A late verified result, above, is still shown because it is bound to the request.
    if (now.isAfter(run.expiresAt())) {
      ledger.closeOpen(runId);
      return plain(runIdText, "TIMED_OUT", "DEADLINE_PASSED", run);
    }
    Path status = props.outbox().resolve(runIdText + ".status.json");
    if (exists(status)) {
      return readStatus(runIdText, run, status, now);
    }
    return plain(runIdText, "QUEUED", null, run);
  }

  /** Readiness from the runner's signed heartbeat and the paths, never a fixed green state. */
  public Health health() {
    String problem = props.configurationProblem();
    if (problem != null) {
      return new Health("NOT_CONFIGURED", problem);
    }
    if (!Files.isDirectory(props.inbox()) || !Files.isWritable(props.inbox())) {
      return new Health("UNAVAILABLE", "inbox missing or not writable");
    }
    if (!Files.isRegularFile(props.privateKey(), LinkOption.NOFOLLOW_LINKS)) {
      return new Health("UNAVAILABLE", "signing key missing");
    }
    if (!Files.isRegularFile(props.releasePublicKey(), LinkOption.NOFOLLOW_LINKS)) {
      return new Health("UNAVAILABLE", "release key missing");
    }
    Path beat = props.outbox().resolve("heartbeat.json");
    if (!exists(beat)) {
      return new Health("NO_RUNNER", "no heartbeat from the research runner");
    }
    Instant now = clock.instant();
    try {
      Map<String, Object> env = verified(readBounded(beat), HEARTBEAT_KEYS, releaseKey());
      if (!SCHEMA_HEARTBEAT.equals(env.get("schema")) || !VERSION.equals(env.get("version"))) {
        return new Health("INVALID", "SCHEMA");
      }
      if (!COUNT.matcher(str(env, "rejected_files")).matches()) {
        return new Health("INVALID", "HEARTBEAT_FIELDS");
      }
      Instant at = instant(env.get("at"));
      if (at.isAfter(now.plus(CLOCK_SKEW))) {
        return new Health("INVALID", "HEARTBEAT_FROM_THE_FUTURE");
      }
      if (now.minus(props.heartbeatMaxAge()).isAfter(at)) {
        return new Health(
            "STALE", "heartbeat older than " + props.heartbeatMaxAge().toSeconds() + " seconds");
      }
      return new Health("READY", "runner heartbeat current");
    } catch (Refused r) {
      return new Health("INVALID", r.reason());
    } catch (IOException | RuntimeException e) {
      return new Health("INVALID", "HEARTBEAT_UNREADABLE");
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
    if (value == null || value.length() > MAX_NUMBER_CHARS || !NUMBER.matcher(value).matches()) {
      throw new HandoffException("BAD_NUMBER");
    }
    if (!Double.isFinite(new BigDecimal(value).doubleValue())) {
      throw new HandoffException("BAD_NUMBER");
    }
    return value;
  }

  private RunStatus plain(String runIdText, String state, String reason, OmegaRunLedger.Run run) {
    return new RunStatus(
        runIdText, state, reason, LABEL, "SYNTHETIC", run.expiresAt(), Map.of(), null);
  }

  private RunStatus invalid(String runIdText, OmegaRunLedger.Run run, String reason) {
    return plain(runIdText, "INVALID", reason, run);
  }

  private RunStatus verifyResult(String runIdText, OmegaRunLedger.Run run, Path path, Instant now) {
    try {
      Map<String, Object> env = verified(readBounded(path), RESULT_KEYS, releaseKey());
      bind(env, SCHEMA_RESULT, runIdText, run, now);
      if (!"SYNTHETIC".equals(env.get("provenance")) || !LABEL.equals(env.get("label"))) {
        throw new Refused("LABEL");
      }
      String state = str(env, "state");
      if (!TERMINAL_STATES.contains(state)) {
        throw new Refused("NOT_TERMINAL");
      }
      Map<String, Object> evaluator = map(env, "evaluator");
      if (!Set.of("status", "reason").equals(evaluator.keySet())
          || !"NOT_RUN".equals(evaluator.get("status"))
          || !NO_EVALUATOR_CODE.equals(evaluator.get("reason"))) {
        throw new Refused("EVALUATOR");
      }
      Map<String, String> output = new LinkedHashMap<>();
      String reason = null;
      if ("SUCCEEDED".equals(state)) {
        if (env.containsKey("error")) {
          throw new Refused("ERROR_CODE");
        }
        Map<String, Object> out = map(env, "output");
        if (!Set.of("n", "engine").equals(out.keySet())
            || !N_VALUE.matcher(str(out, "n")).matches()
            || Integer.parseInt(str(out, "n")) > MAX_N
            || !ENGINE.equals(out.get("engine"))) {
          throw new Refused("OUTPUT");
        }
        output.put("n", str(out, "n"));
        output.put("engine", ENGINE);
      } else {
        if (env.containsKey("output")) {
          throw new Refused("OUTPUT");
        }
        reason = str(env, "error");
        if (!RUNNER_ERRORS.contains(reason)) {
          throw new Refused("ERROR_CODE");
        }
      }
      return new RunStatus(
          runIdText, state, reason, LABEL, "SYNTHETIC", run.expiresAt(), output, "NOT_RUN");
    } catch (Refused r) {
      return invalid(runIdText, run, r.reason());
    } catch (IOException | RuntimeException e) {
      return invalid(runIdText, run, "RESULT_UNREADABLE");
    }
  }

  private RunStatus readStatus(String runIdText, OmegaRunLedger.Run run, Path path, Instant now) {
    try {
      Map<String, Object> env = verified(readBounded(path), STATUS_KEYS, releaseKey());
      bind(env, SCHEMA_STATUS, runIdText, run, now);
      String state = str(env, "state");
      if (IN_FLIGHT_STATES.contains(state)) {
        return plain(runIdText, state, null, run);
      }
      if (TERMINAL_STATES.contains(state)) {
        // A terminal status before its result is not a result. Keep waiting for a verified result,
        // bounded by the deadline checked in status().
        return plain(runIdText, "RUNNING", "RESULT_NOT_VERIFIED_YET", run);
      }
      throw new Refused("STATE");
    } catch (Refused r) {
      return invalid(runIdText, run, r.reason());
    } catch (IOException | RuntimeException e) {
      return invalid(runIdText, run, "STATUS_UNREADABLE");
    }
  }

  /** Common binding: schema, version, run, exact request digest and a time inside the window. */
  private static void bind(
      Map<String, Object> env, String schema, String runIdText, OmegaRunLedger.Run run, Instant now)
      throws Refused {
    if (!schema.equals(env.get("schema"))) {
      throw new Refused("SCHEMA");
    }
    if (!VERSION.equals(env.get("version"))) {
      throw new Refused("VERSION");
    }
    if (!runIdText.equals(env.get("run_id"))) {
      throw new Refused("RUN_ID");
    }
    if (!run.requestSha256().equals(env.get("request_sha256"))) {
      throw new Refused("REQUEST_DIGEST");
    }
    Instant at = instant(env.get("at"));
    if (at.isBefore(run.createdAt()) || at.isAfter(now.plus(CLOCK_SKEW))) {
      throw new Refused("TIME_OUT_OF_WINDOW");
    }
  }

  /**
   * Strict envelope check: parse once (no duplicate keys, no trailing tokens), accept only string
   * values and nested objects, allowlist the field names, then verify the release signature over
   * the canonical bytes of everything except {@code signature}.
   */
  private Map<String, Object> verified(byte[] bytes, Set<String> allowed, PublicKey key)
      throws Refused {
    JsonNode root;
    try {
      root = JSON.readTree(bytes);
    } catch (RuntimeException e) {
      throw new Refused("MALFORMED");
    }
    if (root == null || !root.isObject()) {
      throw new Refused("MALFORMED");
    }
    Map<String, Object> body = toPlain(root);
    if (!(body.remove("signature") instanceof String signature)) {
      throw new Refused("UNSIGNED");
    }
    for (String field : body.keySet()) {
      if (!allowed.contains(field)) {
        throw new Refused("UNKNOWN_FIELD");
      }
    }
    byte[] message;
    try {
      message = OmegaCanonical.bytes(body);
    } catch (IllegalArgumentException e) {
      throw new Refused("NON_CANONICAL");
    }
    try {
      Signature verifier = Signature.getInstance("Ed25519");
      verifier.initVerify(key);
      verifier.update(message);
      if (!verifier.verify(Base64.getDecoder().decode(signature))) {
        throw new Refused("BAD_SIGNATURE");
      }
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      throw new Refused("BAD_SIGNATURE");
    }
    return body;
  }

  private static Map<String, Object> toPlain(JsonNode node) throws Refused {
    Map<String, Object> out = new LinkedHashMap<>();
    for (Map.Entry<String, JsonNode> entry : node.properties()) {
      JsonNode child = entry.getValue();
      if (child.isString()) {
        out.put(entry.getKey(), child.stringValue());
      } else if (child.isObject()) {
        out.put(entry.getKey(), toPlain(child));
      } else {
        throw new Refused("NON_STRING_VALUE");
      }
    }
    return out;
  }

  private static String str(Map<String, Object> env, String field) throws Refused {
    if (env.get(field) instanceof String value) {
      return value;
    }
    throw new Refused("FIELD_" + field.toUpperCase(java.util.Locale.ROOT));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(Map<String, Object> env, String field) throws Refused {
    if (env.get(field) instanceof Map<?, ?> value) {
      return (Map<String, Object>) value;
    }
    throw new Refused("FIELD_" + field.toUpperCase(java.util.Locale.ROOT));
  }

  private static Instant instant(Object value) throws Refused {
    Instant at = value instanceof String text ? parseIso(text) : null;
    if (at == null) {
      throw new Refused("TIME");
    }
    return at;
  }

  private static Instant parseIso(String value) {
    try {
      return OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant();
    } catch (RuntimeException e) {
      return null;
    }
  }

  private Path requestFile(UUID runId) {
    return props.inbox().resolve(runId + ".request.json");
  }

  /**
   * Host-side housekeeping, run on each submit: adopt reserved runs whose publish finished but
   * whose record did not (or fail them), and remove request files after retention. Bounded per
   * call.
   */
  private void reap(Instant now) {
    for (OmegaRunLedger.Run run : ledger.submittingBefore(now.minus(SUBMIT_GRACE), REAP_BATCH)) {
      String next =
          exists(requestFile(run.runId())) ? OmegaRunLedger.PENDING : OmegaRunLedger.FAILED;
      tx.executeWithoutResult(s -> ledger.setState(run.runId(), next));
    }
    for (OmegaRunLedger.Run run : ledger.closableBefore(now.minus(props.retention()), REAP_BATCH)) {
      deleteRequest(run.runId());
      tx.executeWithoutResult(s -> ledger.setState(run.runId(), OmegaRunLedger.CLOSED));
    }
  }

  private void deleteRequest(UUID runId) {
    Path file = requestFile(runId);
    try {
      if (exists(file)) {
        Files.delete(file);
      }
    } catch (IOException e) {
      // Left for the next pass; the run is already past its deadline and cannot be picked up.
    }
  }

  private void publish(UUID runId, byte[] file) {
    Path tmp = props.inbox().resolve("." + runId + ".tmp");
    Path target = requestFile(runId);
    try {
      Files.write(tmp, file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
      Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      try {
        Files.deleteIfExists(tmp);
      } catch (IOException ignored) {
        // best effort
      }
      throw new HandoffException("INBOX_UNAVAILABLE");
    }
  }

  private String sign(byte[] message) {
    try {
      PrivateKey key = loadPrivateKey(props.privateKey());
      Signature signer = Signature.getInstance("Ed25519");
      signer.initSign(key);
      signer.update(message);
      return Base64.getEncoder().encodeToString(signer.sign());
    } catch (Exception e) {
      throw new HandoffException("SIGNING_KEY_UNAVAILABLE");
    }
  }

  private PublicKey releaseKey() throws Refused {
    try {
      byte[] der = keyDer(props.releasePublicKey());
      return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(der));
    } catch (Exception e) {
      throw new Refused("RELEASE_KEY_UNAVAILABLE");
    }
  }

  static PrivateKey loadPrivateKey(Path pem) throws Exception {
    byte[] der = keyDer(pem);
    return KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(der));
  }

  /** Key files hold base64 DER, with or without PEM armour, and are read with the same bound. */
  private static byte[] keyDer(Path file) throws IOException {
    String text = new String(readBounded(file), StandardCharsets.US_ASCII);
    String body = text.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
    return Base64.getDecoder().decode(body);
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
      return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
    } catch (RuntimeException e) {
      return false;
    }
  }

  /**
   * Reads at most MAX_FILE_BYTES from a regular file that is not a link. The no-follow open and the
   * size check are on the same open channel, so a file replaced between check and read is refused
   * rather than followed or read unbounded.
   */
  static byte[] readBounded(Path path) throws IOException {
    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("not a regular file");
    }
    try (SeekableByteChannel channel =
        Files.newByteChannel(path, LinkOption.NOFOLLOW_LINKS, StandardOpenOption.READ)) {
      // One byte past the bound: reading it proves the file is too large without reading more.
      ByteBuffer buffer = ByteBuffer.allocate((int) MAX_FILE_BYTES + 1);
      while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
        // read until end of file or the buffer is full
      }
      if (buffer.position() > MAX_FILE_BYTES) {
        throw new IOException("too large");
      }
      buffer.flip();
      byte[] out = new byte[buffer.remaining()];
      buffer.get(out);
      return out;
    }
  }
}
