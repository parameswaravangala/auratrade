package com.auratrade.omegabridge;

import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Host-side settings for the Omega handoff, bound from {@code auratrade.omega.handoff.*}. Every
 * path is optional: when one is missing the integration reports NOT_CONFIGURED and refuses to
 * submit. The private key is the integration key only (never the founder or evaluator key), read
 * from a path outside Git.
 */
@ConfigurationProperties(prefix = "auratrade.omega.handoff")
public record OmegaHandoffProperties(
    Path inbox,
    Path outbox,
    Path privateKey,
    String keyId,
    Duration ttl,
    Integer maxPending,
    Duration heartbeatMaxAge) {

  public OmegaHandoffProperties {
    ttl = ttl == null ? Duration.ofMinutes(30) : ttl;
    maxPending = maxPending == null ? 20 : maxPending;
    heartbeatMaxAge = heartbeatMaxAge == null ? Duration.ofSeconds(60) : heartbeatMaxAge;
    if (ttl.isNegative() || ttl.isZero() || ttl.compareTo(Duration.ofHours(2)) > 0) {
      throw new IllegalStateException(
          "auratrade.omega.handoff.ttl must be between 1 second and 2 hours");
    }
    if (maxPending < 1 || maxPending > 1000) {
      throw new IllegalStateException(
          "auratrade.omega.handoff.max-pending must be between 1 and 1000");
    }
  }

  boolean configured() {
    return inbox != null
        && outbox != null
        && privateKey != null
        && keyId != null
        && !keyId.isBlank();
  }
}
