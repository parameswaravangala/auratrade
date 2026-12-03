package com.auratrade.platform.security;

import java.util.Locale;
import java.util.Optional;

/** The rules a new password must meet. Pure, unit tested. */
public final class PasswordPolicy {

  public static final int MIN_LENGTH = 12;
  public static final int MAX_LENGTH = 72; // BCrypt ignores bytes beyond 72

  private PasswordPolicy() {}

  /** Why the password is not acceptable, or empty if it is. */
  public static Optional<String> problem(String username, String password) {
    if (password == null || password.length() < MIN_LENGTH) {
      return Optional.of("The password must have at least " + MIN_LENGTH + " characters.");
    }
    if (password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_LENGTH) {
      return Optional.of("The password must be at most " + MAX_LENGTH + " bytes.");
    }
    if (password.isBlank()) {
      return Optional.of("The password must not be blank.");
    }
    if (username != null
        && password.toLowerCase(Locale.ROOT).contains(username.toLowerCase(Locale.ROOT))) {
      return Optional.of("The password must not contain the username.");
    }
    return Optional.empty();
  }

  /**
   * Normalises a username: trimmed and lower case. Validity is checked by {@link #usernameProblem}.
   */
  public static String normaliseUsername(String username) {
    return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
  }

  /** Why the (normalised) username is not acceptable, or empty if it is. Mirrors the DB CHECK. */
  public static Optional<String> usernameProblem(String normalised) {
    if (!normalised.matches("^[a-z][a-z0-9._-]{2,39}$")) {
      return Optional.of(
          "A username is 3 to 40 characters: a letter first, then letters, digits, '.', '_' or"
              + " '-'.");
    }
    return Optional.empty();
  }
}
