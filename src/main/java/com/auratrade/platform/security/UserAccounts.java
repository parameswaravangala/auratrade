package com.auratrade.platform.security;

import com.auratrade.platform.audit.AuditLog;
import java.time.Clock;
import java.util.Optional;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

/** Changes to users: create, password changes and resets, enable and disable (ADR 0079). */
public class UserAccounts {

  /** A rule was broken; the message is safe to show. */
  public static class UserRuleException extends RuntimeException {
    public UserRuleException(String message) {
      super(message);
    }
  }

  private final AppUserRepository users;
  private final PasswordEncoder encoder;
  private final Clock clock;
  private final AuditLog audit;

  public UserAccounts(
      AppUserRepository users, PasswordEncoder encoder, Clock clock, AuditLog audit) {
    this.users = users;
    this.encoder = encoder;
    this.clock = clock;
    this.audit = audit;
  }

  /** Creates a user with a one-time password they must change at first sign-in. */
  @Transactional
  public AppUser create(
      String username, String displayName, Role role, String oneTimePassword, String by) {
    String u = PasswordPolicy.normaliseUsername(username);
    PasswordPolicy.usernameProblem(u).ifPresent(p -> fail(p));
    String name = displayName == null ? "" : displayName.trim();
    if (name.isEmpty() || name.length() > 80) {
      fail("A display name is 1 to 80 characters.");
    }
    PasswordPolicy.problem(u, oneTimePassword).ifPresent(p -> fail(p));
    if (users.find(u).isPresent()) {
      fail("That username is taken.");
    }
    long id =
        users.insert(u, name, encoder.encode(oneTimePassword), role, true, clock.instant(), by);
    audit.record(
        by, "USER_CREATED", "USER", id, null, AuditLog.details("username", u, "role", role));
    return users.find(id).orElseThrow();
  }

  /** The user changes their own password; the current one must be right. */
  @Transactional
  public void changeOwnPassword(long userId, String current, String next) {
    AppUser u = users.find(userId).orElseThrow(() -> new UserRuleException("Unknown user."));
    String hash = users.passwordHash(u.username()).orElseThrow();
    if (current == null || !encoder.matches(current, hash)) {
      fail("The current password is not right.");
    }
    PasswordPolicy.problem(u.username(), next).ifPresent(p -> fail(p));
    if (encoder.matches(next, hash)) {
      fail("The new password must differ from the current one.");
    }
    users.setPassword(userId, encoder.encode(next), false, clock.instant());
    audit.record(u.username(), "PASSWORD_CHANGED", "USER", userId, null, null);
  }

  /** The owner sets a one-time password; the user must change it at the next sign-in. */
  @Transactional
  public AppUser resetPassword(long userId, String oneTimePassword, String by) {
    AppUser u = users.find(userId).orElseThrow(() -> new UserRuleException("Unknown user."));
    PasswordPolicy.problem(u.username(), oneTimePassword).ifPresent(p -> fail(p));
    users.setPassword(userId, encoder.encode(oneTimePassword), true, clock.instant());
    audit.record(
        by, "PASSWORD_RESET", "USER", userId, null, AuditLog.details("username", u.username()));
    return users.find(userId).orElseThrow();
  }

  /** Disables or re-enables a user. The last active owner cannot be disabled. */
  @Transactional
  public AppUser setActive(long userId, boolean active, String by) {
    AppUser u = users.find(userId).orElseThrow(() -> new UserRuleException("Unknown user."));
    if (!active && u.role() == Role.OWNER && u.active() && activeOwners() <= 1) {
      fail("The last active owner cannot be disabled.");
    }
    users.setStatus(userId, active);
    audit.record(
        by,
        active ? "USER_ENABLED" : "USER_DISABLED",
        "USER",
        userId,
        null,
        AuditLog.details("username", u.username()));
    return users.find(userId).orElseThrow();
  }

  public Optional<AppUser> find(long id) {
    return users.find(id);
  }

  public java.util.List<AppUser> all() {
    return users.all();
  }

  private long activeOwners() {
    return users.all().stream().filter(x -> x.role() == Role.OWNER && x.active()).count();
  }

  private static void fail(String message) {
    throw new UserRuleException(message);
  }
}
