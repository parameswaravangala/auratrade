package com.auratrade.omegabridge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Host-side settings for the Omega handoff, bound from {@code auratrade.omega.handoff.*}. The
 * integration is off unless {@code enabled} is true; enabling it never depends on paths alone.
 * Every path must be set and pass {@link #configurationProblem()}, otherwise the integration
 * reports NOT_CONFIGURED and refuses to submit.
 *
 * <p>Two keys, never shared: {@code privateKey} signs requests (integration key, outside Git);
 * {@code releasePublicKey} verifies the runner's results, status and heartbeat. The research side
 * never holds the release private key.
 *
 * <p>File security is checked where the OS can check it. On systems without POSIX permissions the
 * check fails closed: the handoff cannot be verified there and must run on a POSIX host with the
 * mounts set up as in the runbook.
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
  private static final Set<PosixFilePermission> GROUP_OR_OTHER =
      Set.of(
          PosixFilePermission.GROUP_READ,
          PosixFilePermission.GROUP_WRITE,
          PosixFilePermission.GROUP_EXECUTE,
          PosixFilePermission.OTHERS_READ,
          PosixFilePermission.OTHERS_WRITE,
          PosixFilePermission.OTHERS_EXECUTE);
  private static final Set<PosixFilePermission> GROUP_OR_OTHER_WRITE =
      Set.of(PosixFilePermission.GROUP_WRITE, PosixFilePermission.OTHERS_WRITE);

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
    if (heartbeatMaxAge.compareTo(Duration.ofSeconds(1)) < 0
        || heartbeatMaxAge.compareTo(Duration.ofHours(1)) > 0) {
      throw new IllegalStateException(
          "auratrade.omega.handoff.heartbeat-max-age must be between 1 second and 1 hour");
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
    for (Path p : List.of(inbox, outbox, privateKey, releasePublicKey)) {
      String problem = locationProblem(p);
      if (problem != null) {
        return problem;
      }
    }
    Path in = inbox.toAbsolutePath().normalize();
    Path out = outbox.toAbsolutePath().normalize();
    Path sign = privateKey.toAbsolutePath().normalize();
    Path verify = releasePublicKey.toAbsolutePath().normalize();
    if (in.equals(out) || in.startsWith(out) || out.startsWith(in)) {
      return "inbox and outbox must be separate, non-nested folders";
    }
    if (sign.equals(verify)) {
      return "signing and release keys must be different files";
    }
    for (Path key : List.of(sign, verify)) {
      if (key.startsWith(in) || key.startsWith(out)) {
        return "keys must live outside the inbox and outbox";
      }
    }
    return permissionProblem(in, out, verify, sign);
  }

  boolean configured() {
    return configurationProblem() == null;
  }

  /**
   * The path itself and every ancestor must be a real folder or file, not a link. An existing path
   * must resolve to itself; a link or junction anywhere above it changes the real path.
   */
  private static String locationProblem(Path p) {
    if (!p.isAbsolute()) {
      return "paths must be absolute";
    }
    Path abs = p.normalize();
    for (Path cur = abs; cur != null; cur = cur.getParent()) {
      if (Files.isSymbolicLink(cur)) {
        return "symbolic links in a configured path are refused";
      }
    }
    if (Files.exists(abs, LinkOption.NOFOLLOW_LINKS)) {
      try {
        if (!abs.toRealPath().toString().equalsIgnoreCase(abs.toString())) {
          return "a configured path resolves through a link or junction";
        }
      } catch (IOException e) {
        return "a configured path cannot be resolved";
      }
    }
    return null;
  }

  private static String permissionProblem(
      Path inbox, Path outbox, Path releasePublic, Path signing) {
    String unverifiable =
        "file permissions cannot be verified on this OS; run the handoff on a POSIX host";
    if (Files.getFileAttributeView(inbox, PosixFileAttributeView.class) == null) {
      return unverifiable;
    }
    // Every folder above a configured path must not be writable by group or others (a sticky folder
    // such as /tmp is accepted: only the owner of an entry can replace it). Otherwise another
    // account
    // could replace a folder that a configured path runs through, which no-follow opens cannot
    // stop.
    for (Path p : List.of(inbox, outbox, releasePublic, signing)) {
      String ancestor = ancestorProblem(p);
      if (ancestor != null) {
        return ancestor;
      }
    }
    // The inbox and the release key must not be writable by anyone but their owner, so the research
    // side cannot replace requests or the public key. The signing key must not be readable by
    // others.
    String inboxProblem = writableByOthers(inbox, "inbox");
    if (inboxProblem != null) {
      return inboxProblem;
    }
    String releaseProblem = writableByOthers(releasePublic, "release public key");
    if (releaseProblem != null) {
      return releaseProblem;
    }
    return accessibleByOthers(signing);
  }

  private static String ancestorProblem(Path p) {
    for (Path cur = p.getParent(); cur != null; cur = cur.getParent()) {
      if (!Files.isDirectory(cur, LinkOption.NOFOLLOW_LINKS)) {
        continue;
      }
      try {
        Set<PosixFilePermission> perms =
            Files.getPosixFilePermissions(cur, LinkOption.NOFOLLOW_LINKS);
        int mode = (Integer) Files.getAttribute(cur, "unix:mode", LinkOption.NOFOLLOW_LINKS);
        boolean sticky = (mode & 01000) != 0;
        if (!sticky
            && (perms.contains(PosixFilePermission.GROUP_WRITE)
                || perms.contains(PosixFilePermission.OTHERS_WRITE))) {
          return "a folder above a configured path is writable by group or others";
        }
      } catch (IOException | UnsupportedOperationException e) {
        return "a folder above a configured path cannot be checked";
      }
    }
    return null;
  }

  private static String writableByOthers(Path p, String role) {
    if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    try {
      Set<PosixFilePermission> perms = Files.getPosixFilePermissions(p, LinkOption.NOFOLLOW_LINKS);
      for (PosixFilePermission perm : perms) {
        if (GROUP_OR_OTHER_WRITE.contains(perm)) {
          return "the " + role + " must not be writable by group or others";
        }
      }
      return null;
    } catch (IOException e) {
      return "the " + role + " permissions cannot be read";
    }
  }

  private static String accessibleByOthers(Path p) {
    if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    try {
      for (PosixFilePermission perm : Files.getPosixFilePermissions(p, LinkOption.NOFOLLOW_LINKS)) {
        if (GROUP_OR_OTHER.contains(perm)) {
          return "the signing key must be readable by its owner only";
        }
      }
      return null;
    } catch (IOException e) {
      return "the signing key permissions cannot be read";
    }
  }
}
