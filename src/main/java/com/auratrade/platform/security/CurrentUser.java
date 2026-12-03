package com.auratrade.platform.security;

import java.util.Optional;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Who is acting (ADR 0079). The actor of every change is the signed-in user, never a value from a
 * request body. Scheduled jobs have no user and record their own name (for example {@code
 * autonomous}).
 */
public final class CurrentUser {

  private CurrentUser() {}

  /** The signed-in user, if this thread serves a signed-in request. */
  public static Optional<SignedInUser> get() {
    Authentication a = SecurityContextHolder.getContext().getAuthentication();
    if (a == null || a instanceof AnonymousAuthenticationToken || !a.isAuthenticated()) {
      return Optional.empty();
    }
    return a.getPrincipal() instanceof SignedInUser u ? Optional.of(u) : Optional.empty();
  }

  /** The signed-in user; fails closed if there is none. */
  public static SignedInUser require() {
    return get().orElseThrow(() -> new IllegalStateException("No signed-in user"));
  }

  /** The signed-in user's username, the actor recorded on changes. Fails closed. */
  public static String username() {
    return require().getUsername();
  }
}
