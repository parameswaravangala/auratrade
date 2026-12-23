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
 * @param track A (default) is the qualification track described above. B is Omega's operational
 *     research (ADR 0090): it gets its own database, keys and key ids, sends forecasts and
 *     recommendations, and is sent no market data from here, so the date limit of Track A stays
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
    String track,
    Duration maxSkew,
    Integer pageSize,
    Integer maxAttempts) {

  /** The last market date Omega's policy accepts from research inputs. */
  static final LocalDate LAST_ALLOWED = LocalDate.of(2019, 12, 31);

  static final String TRACK_B_KEYS = "track-b-";

  private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,64}");

  public OmegaLinkProperties {
    sectors = sectors == null ? Map.of() : new TreeMap<>(sectors);
    track = track == null || track.isBlank() ? "A" : track.strip();
    maxSkew = maxSkew == null ? Duration.ofMinutes(5) : maxSkew;
    pageSize = pageSize == null ? 50 : pageSize;
    maxAttempts = maxAttempts == null ? 5 : maxAttempts;
    if (enabled) {
      require(privateKey != null && peerPublicKey != null, "needs private-key and peer-public-key");
      require(named(keyId) && named(peerKeyId), "needs key-id and peer-key-id");
      require(!keyId.equals(peerKeyId), "needs different key ids for the two sides");
      require(track.equals("A") || track.equals("B"), "needs track A or B");
      if (track.equals("B")) {
        require(
            keyId.startsWith(TRACK_B_KEYS) && peerKeyId.startsWith(TRACK_B_KEYS),
            "needs Track B key ids that start with " + TRACK_B_KEYS);
        require(
            fixtureAccountId == 0 && sectors.isEmpty() && from == null && to == null,
            "takes no fixture-account-id, sectors, from or to in Track B");
      } else {
        require(
            !keyId.startsWith(TRACK_B_KEYS) && !peerKeyId.startsWith(TRACK_B_KEYS),
            "may not use Track B key ids in Track A");
        require(sectors.size() >= 4 && sectors.size() <= 40, "needs 4 to 40 shares in sectors");
        sectors.forEach((s, g) -> require(named(s) && named(g), "has an invalid sectors entry"));
        require(from != null && to != null && !to.isBefore(from), "needs from and to");
        require(
            !to.isAfter(LAST_ALLOWED), "may not send sessions after " + LAST_ALLOWED + " to Omega");
      }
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

  boolean trackB() {
    return "B".equals(track);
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
