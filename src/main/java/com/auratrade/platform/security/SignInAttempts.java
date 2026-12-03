package com.auratrade.platform.security;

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

  SignInAttempts(AppUserRepository users, Clock clock) {
    this.users = users;
    this.clock = clock;
  }

  @EventListener
  void onFailure(AuthenticationFailureBadCredentialsEvent event) {
    String username = String.valueOf(event.getAuthentication().getName());
    if (users.recordFailure(username, clock.instant().plus(LOCKOUT))) {
      log.warn("Username {} locked for {} after repeated failed sign-ins", safe(username), LOCKOUT);
    }
  }

  @EventListener
  void onSuccess(AuthenticationSuccessEvent event) {
    users.recordSuccess(event.getAuthentication().getName(), clock.instant());
  }

  private static String safe(String s) {
    String cleaned = s.replaceAll("[^a-z0-9._-]", "?");
    return cleaned.length() > 40 ? cleaned.substring(0, 40) : cleaned;
  }
}
