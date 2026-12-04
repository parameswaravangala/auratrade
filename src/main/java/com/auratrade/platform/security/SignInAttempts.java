package com.auratrade.platform.security;

import com.auratrade.platform.audit.AuditLog;
import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;

/**
 * Counts failed sign-ins: after {@value AppUserRepository#MAX_FAILED_ATTEMPTS} in a row a username
 * is locked for 15 minutes (ADR 0079). A good sign-in clears the count.
 */
class SignInAttempts {

  static final Duration LOCKOUT = Duration.ofMinutes(15);
  private static final Logger log = LoggerFactory.getLogger(SignInAttempts.class);

  private final AppUserRepository users;
  private final Clock clock;
  private final AuditLog audit;

  SignInAttempts(AppUserRepository users, Clock clock, AuditLog audit) {
    this.users = users;
    this.clock = clock;
    this.audit = audit;
  }

  @EventListener
  void onFailure(AuthenticationFailureBadCredentialsEvent event) {
    String username = String.valueOf(event.getAuthentication().getName());
    boolean locked = users.recordFailure(username, clock.instant().plus(LOCKOUT));
    audit.record(
        safe(username),
        "SIGN_IN_FAILED",
        "USER",
        null,
        null,
        AuditLog.details("lockedNow", locked));
    if (locked) {
      log.warn("Username {} locked for {} after repeated failed sign-ins", safe(username), LOCKOUT);
    }
  }

  @EventListener
  void onSuccess(AuthenticationSuccessEvent event) {
    String username = event.getAuthentication().getName();
    users.recordSuccess(username, clock.instant());
    audit.record(username, "SIGN_IN", "USER", null, null, null);
  }

  private static String safe(String s) {
    String cleaned = s.replaceAll("[^a-z0-9._-]", "?");
    return cleaned.length() > 40 ? cleaned.substring(0, 40) : cleaned;
  }
}
