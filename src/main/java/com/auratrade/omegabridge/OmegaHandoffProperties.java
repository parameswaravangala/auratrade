package com.auratrade.omegabridge;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Host-side settings for the Omega handoff, bound from {@code auratrade.omega.handoff.*}. The
 * integration is off unless {@code enabled} is true (demo enablement is explicit, never implied by
 * paths). Every path must be set and pass {@link #configurationProblem()}, otherwise the
 * integration reports NOT_CONFIGURED and refuses to submit.
 *
 * <p>Two keys, never shared: {@code privateKey} signs requests (integration key, outside Git);
 * {@code releasePublicKey} verifies the runner's results, heartbeat and status. The research side
 * never holds the release private key.
 */
@ConfigurationProperties(prefix = "auratrade.omega.handoff")
public record OmegaHandoffProperties(
    boolean enabled,
    Path inbox,
    Path outbox,
    Path privateKey,
    Path releasePublicKey,
    String keyId,
    Duration ttl,
    Integer maxPending,
    Duration heartbeatMaxAge,
    Duration retention) {

  private static final Pattern KEY_ID = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,63}$");

  public OmegaHandoffProperties {
    ttl = ttl == null ? Duration.ofMinutes(30) : ttl;
    maxPending = maxPending == null ? 20 : maxPending;
    heartbeatMaxAge = heartbeatMaxAge == null ? Duration.ofSeconds(60) : heartbeatMaxAge;
    retention = retention == null ? Duration.ofHours(24) : retention;
    if (ttl.isNegative() || ttl.isZero() || ttl.compareTo(Duration.ofHours(2)) > 0) {
      throw new IllegalStateException(
          "auratrade.omega.handoff.ttl must be between 1 second and 2 hours");
    }
    if (maxPending < 1 || maxPending > 1000) {
      throw new IllegalStateException(
          "auratrade.omega.handoff.max-pending must be between 1 and 1000");
    }
    if (retention.compareTo(Duration.ofHours(1)) < 0
        || retention.compareTo(Duration.ofDays(30)) > 0) {
      throw new IllegalStateException(
          "auratrade.omega.handoff.retention must be between 1 hour and 30 days");
    }
    if (keyId != null && !KEY_ID.matcher(keyId).matches()) {
      throw new IllegalStateException(
          "auratrade.omega.handoff.key-id must be 1 to 64 characters: a-z, 0-9, dot, dash, underscore");
    }
  }

  /** Null when the configuration is usable; otherwise a fixed, human-readable reason. */
  String configurationProblem() {
    if (!enabled) {
      return "integration disabled (auratrade.omega.handoff.enabled=false)";
    }
    if (inbox == null
        || outbox == null
        || privateKey == null
        || releasePublicKey == null
        || keyId == null
        || keyId.isBlank()) {
      return "missing paths, keys or key id";
    }
    List<Path> paths = List.of(inbox, outbox, privateKey, releasePublicKey);
    for (Path p : paths) {
      if (!p.isAbsolute()) {
        return "paths must be absolute";
      }
      if (Files.isSymbolicLink(p)) {
        return "symbolic links are refused";
      }
    }
    Path in = inbox.normalize();
    Path out = outbox.normalize();
    if (in.equals(out) || in.startsWith(out) || out.startsWith(in)) {
      return "inbox and outbox must be separate, non-nested folders";
    }
    Path sign = privateKey.normalize();
    Path verify = releasePublicKey.normalize();
    if (sign.equals(verify)) {
      return "signing and release keys must be different files";
    }
    for (Path key : List.of(sign, verify)) {
      if (key.startsWith(in) || key.startsWith(out)) {
        return "keys must live outside the inbox and outbox";
      }
    }
    return null;
  }

  boolean configured() {
    return configurationProblem() == null;
  }
}
