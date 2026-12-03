package com.auratrade.platform.security;

import java.time.Instant;

/** A person who signs in. The password hash never leaves the security package's repository. */
public record AppUser(
    long id,
    String username,
    String displayName,
    Role role,
    boolean active,
    boolean mustChangePassword,
    Instant lockedUntil,
    Instant lastSignInAt,
    Instant createdAt,
    String createdBy) {

  /** True while a lockout after failed sign-ins is in force at {@code now}. */
  public boolean lockedAt(Instant now) {
    return lockedUntil != null && lockedUntil.isAfter(now);
  }
}
