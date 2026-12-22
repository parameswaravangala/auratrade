package com.auratrade.omegabridge;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the live Omega link ({@code auratrade.omega.link.*}). Off by default. An enabled but
 * incomplete link fails startup.
 *
 * @param privateKey signs replies; {@code peerPublicKey} verifies Omega's requests (Ed25519, PEM)
 * @param sectors the shares sent to Omega, each with its sector
 * @param from first session to send
 * @param to last session that may ever be sent. Omega's research policy refuses later market dates
 *     (they belong to its evaluation partitions), so they are not sent at all
 * @param assumedSpread a stated bid-ask spread, because AuraTrade stores none. Without it no
 *     liquidity is sent and Omega proposes nothing
 * @param fixtureAccountId the labelled paper-test account that may act on unqualified
 *     recommendations; 0 means none and every recommendation stays research-only
 */
@ConfigurationProperties(prefix = "auratrade.omega.link")
public record OmegaLinkProperties(
    boolean enabled,
    Path privateKey,
    String keyId,
    Path peerPublicKey,
    String peerKeyId,
    Map<String, String> sectors,
    LocalDate from,
    LocalDate to,
    BigDecimal assumedSpread,
    long fixtureAccountId,
    Duration maxSkew,
    Integer pageSize,
    Integer maxAttempts) {

  /** The last market date Omega's policy accepts from research inputs. */
  static final LocalDate LAST_ALLOWED = LocalDate.of(2019, 12, 31);

  private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,64}");

  public OmegaLinkProperties {
    sectors = sectors == null ? Map.of() : new TreeMap<>(sectors);
    maxSkew = maxSkew == null ? Duration.ofMinutes(5) : maxSkew;
    pageSize = pageSize == null ? 50 : pageSize;
    maxAttempts = maxAttempts == null ? 5 : maxAttempts;
    if (enabled) {
      require(privateKey != null && peerPublicKey != null, "needs private-key and peer-public-key");
      require(named(keyId) && named(peerKeyId), "needs key-id and peer-key-id");
      require(!keyId.equals(peerKeyId), "needs different key ids for the two sides");
      require(sectors.size() >= 4 && sectors.size() <= 40, "needs 4 to 40 shares in sectors");
      sectors.forEach((s, g) -> require(named(s) && named(g), "has an invalid sectors entry"));
      require(from != null && to != null && !to.isBefore(from), "needs from and to");
      require(
          !to.isAfter(LAST_ALLOWED), "may not send sessions after " + LAST_ALLOWED + " to Omega");
      require(
          assumedSpread == null
              || assumedSpread.signum() >= 0 && assumedSpread.compareTo(new BigDecimal("0.5")) <= 0,
          "has an invalid assumed-spread");
      require(pageSize > 0 && pageSize <= 200 && maxAttempts > 0, "has invalid limits");
      require(
          !maxSkew.isNegative() && maxSkew.compareTo(Duration.ofMinutes(15)) <= 0,
          "has an invalid max-skew");
    }
  }

  private static boolean named(String value) {
    return value != null && NAME.matcher(value).matches();
  }

  private static void require(boolean ok, String problem) {
    if (!ok) {
      throw new IllegalStateException("auratrade.omega.link " + problem);
    }
  }
}
