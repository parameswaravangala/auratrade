package com.auratrade.platform.security;

import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * Creates the first owner from the environment ({@code AURATRADE_OWNER_USERNAME} and {@code
 * AURATRADE_OWNER_PASSWORD_HASH}, a BCrypt hash) only if no active owner exists. No password or
 * hash is ever in git or in a migration. Without both values nobody can sign in, and a warning says
 * so.
 */
class OwnerBootstrap implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(OwnerBootstrap.class);

  private final AppUserRepository users;
  private final Clock clock;
  private final String username;
  private final String passwordHash;

  OwnerBootstrap(AppUserRepository users, Clock clock, String username, String passwordHash) {
    this.users = users;
    this.clock = clock;
    this.username = username;
    this.passwordHash = passwordHash;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (users.anyActiveOwner()) {
      return;
    }
    String u = PasswordPolicy.normaliseUsername(username);
    if (u.isEmpty() || passwordHash == null || passwordHash.isBlank()) {
      log.warn(
          "No owner account exists and AURATRADE_OWNER_USERNAME / AURATRADE_OWNER_PASSWORD_HASH are"
              + " not set: nobody can sign in. See docs/runbooks/sign-in.md.");
      return;
    }
    if (PasswordPolicy.usernameProblem(u).isPresent()) {
      throw new IllegalStateException(
          "AURATRADE_OWNER_USERNAME is not a valid username: "
              + PasswordPolicy.usernameProblem(u).get());
    }
    // Compose needs the hash single-quoted in .env (it would expand each $); Spring keeps the
    // quotes.
    String hash = passwordHash.trim().replaceAll("^(['\"])(.*)\\1$", "$2");
    if (!hash.matches("^\\$2[aby]?\\$\\d{2}\\$[./A-Za-z0-9]{53}$")) {
      throw new IllegalStateException(
          "AURATRADE_OWNER_PASSWORD_HASH must be a BCrypt hash (see docs/runbooks/sign-in.md),"
              + " never a plain password.");
    }
    if (users.find(u).isPresent()) {
      throw new IllegalStateException(
          "User " + u + " exists but is not an active owner; refusing to change it at startup.");
    }
    // The hash came from the owner, who chose the password: no forced change at first sign-in.
    users.insert(u, u, hash, Role.OWNER, false, clock.instant(), "bootstrap");
    log.info("Created the first owner account {} from the environment", u);
  }
}
