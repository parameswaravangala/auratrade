package com.auratrade.omegabridge;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * One signed request or reply of the Omega link. The body is the OM-36 canonical form ({@link
 * OmegaCanonical}); the bytes received must equal the canonical bytes, so duplicate keys or other
 * spellings of the same JSON are refused before the signature is looked at.
 */
record OmegaEnvelope(String type, String nonce, Instant createdAt, Map<String, Object> payload) {

  static final String SCHEMA = "auratrade-omega.link";
  static final String VERSION = "1";
  static final String AURATRADE = "auratrade";
  static final String OMEGA = "omega";
  static final int MAX_BYTES = 4 << 20;

  private static final Set<String> FIELDS =
      Set.of(
          "schema",
          "version",
          "type",
          "nonce",
          "sender",
          "recipient",
          "key_id",
          "created_at",
          "payload",
          "signature");
  private static final Pattern HEX64 = Pattern.compile("[0-9a-f]{64}");
  private static final Pattern ISO =
      Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z");
  private static final ObjectMapper JSON = JsonMapper.builder().build();

  /** A refused envelope or message; the code is the only text that leaves the link. */
  static final class Refused extends RuntimeException {
    private static final long serialVersionUID = 1L;

    Refused(String code) {
      super(code, null, false, false);
    }

    String code() {
      return getMessage();
    }
  }

  static byte[] seal(
      String type,
      String nonce,
      String sender,
      String recipient,
      String keyId,
      PrivateKey key,
      Instant now,
      Map<String, ?> payload) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("schema", SCHEMA);
    body.put("version", VERSION);
    body.put("type", type);
    body.put("nonce", nonce);
    body.put("sender", sender);
    body.put("recipient", recipient);
    body.put("key_id", keyId);
    body.put("created_at", iso(now));
    body.put("payload", payload);
    try {
      Signature signer = Signature.getInstance("Ed25519");
      signer.initSign(key);
      signer.update(OmegaCanonical.bytes(body));
      body.put("signature", Base64.getEncoder().encodeToString(signer.sign()));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("cannot sign the Omega link reply", e);
    }
    return OmegaCanonical.bytes(body);
  }

  static OmegaEnvelope open(
      byte[] raw,
      String sender,
      String recipient,
      String keyId,
      PublicKey key,
      Instant now,
      Duration maxSkew) {
    if (raw.length > MAX_BYTES) {
      throw new Refused("TOO_LARGE");
    }
    Map<String, Object> body = parse(new String(raw, StandardCharsets.ISO_8859_1));
    if (!body.keySet().equals(FIELDS) || !(body.get("payload") instanceof Map<?, ?>)) {
      throw new Refused("FIELDS");
    }
    if (!MessageDigest.isEqual(raw, OmegaCanonical.bytes(body))) {
      throw new Refused("NOT_CANONICAL");
    }
    String signature = text(body, "signature");
    body.remove("signature");
    try {
      Signature verifier = Signature.getInstance("Ed25519");
      verifier.initVerify(key);
      verifier.update(OmegaCanonical.bytes(body));
      if (!verifier.verify(Base64.getDecoder().decode(signature))) {
        throw new Refused("BAD_SIGNATURE");
      }
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      throw new Refused("BAD_SIGNATURE");
    }
    if (!SCHEMA.equals(body.get("schema")) || !VERSION.equals(body.get("version"))) {
      throw new Refused("VERSION");
    }
    if (!sender.equals(body.get("sender"))
        || !recipient.equals(body.get("recipient"))
        || !keyId.equals(body.get("key_id"))) {
      throw new Refused("WRONG_PARTY");
    }
    Instant created = instant(text(body, "created_at"));
    if (Duration.between(created, now).abs().compareTo(maxSkew) > 0) {
      throw new Refused("STALE_ENVELOPE");
    }
    return new OmegaEnvelope(
        text(body, "type"), hex64(text(body, "nonce")), created, map(body, "payload"));
  }

  /** The idempotency key of a message: a digest of its content, never of its delivery. */
  static String messageId(
      String type, String correlation, String causation, Map<String, ?> payload) {
    // Python: digest([type, correlation, causation, payload]) over the same canonical JSON.
    return sha256(
        "[\""
            + type
            + "\",\""
            + correlation
            + "\",\""
            + causation
            + "\","
            + OmegaCanonical.of(payload)
            + "]");
  }

  static Map<String, Object> parse(String json) {
    JsonNode root;
    try {
      root = JSON.readTree(json);
    } catch (RuntimeException e) {
      throw new Refused("MALFORMED");
    }
    if (root == null || !root.isObject()) {
      throw new Refused("MALFORMED");
    }
    try {
      Map<String, Object> out = plain(root, 0);
      OmegaCanonical.of(out);
      return out;
    } catch (IllegalArgumentException e) {
      throw new Refused("NOT_CANONICAL");
    }
  }

  private static Map<String, Object> plain(JsonNode node, int depth) {
    if (depth > 8) {
      throw new Refused("NOT_CANONICAL");
    }
    Map<String, Object> out = new LinkedHashMap<>();
    for (Map.Entry<String, JsonNode> e : node.properties()) {
      JsonNode v = e.getValue();
      if (v.isObject()) {
        out.put(e.getKey(), plain(v, depth + 1));
      } else if (v.isString()) {
        out.put(e.getKey(), v.stringValue());
      } else {
        throw new Refused("NOT_CANONICAL");
      }
    }
    return out;
  }

  static String text(Map<String, ?> body, String key) {
    if (body.get(key) instanceof String s) {
      return s;
    }
    throw new Refused("FIELDS");
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> map(Map<String, ?> body, String key) {
    if (body.get(key) instanceof Map<?, ?> m) {
      return (Map<String, Object>) m;
    }
    throw new Refused("FIELDS");
  }

  static String hex64(String value) {
    if (!HEX64.matcher(value).matches()) {
      throw new Refused("ID");
    }
    return value;
  }

  static Instant instant(String value) {
    if (!ISO.matcher(value).matches()) {
      throw new Refused("BAD_TIMESTAMP");
    }
    try {
      return Instant.parse(value);
    } catch (java.time.DateTimeException e) {
      throw new Refused("BAD_TIMESTAMP");
    }
  }

  static String iso(Instant at) {
    return at.truncatedTo(ChronoUnit.SECONDS).toString();
  }

  static String sha256(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(text.getBytes(StandardCharsets.US_ASCII)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Python's digest of a list of ids. */
  static String digest(List<String> ids) {
    return sha256(ids.isEmpty() ? "[]" : "[\"" + String.join("\",\"", ids) + "\"]");
  }
}
