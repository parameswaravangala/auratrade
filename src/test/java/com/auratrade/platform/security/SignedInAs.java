package com.auratrade.platform.security;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/** Test helper: puts a signed-in user on the current thread, as the session would. */
public final class SignedInAs {

  private SignedInAs() {}

  public static void user(String username, Role role) {
    SignedInUser u = SignedInUser.of(1, username, role);
    SecurityContextHolder.getContext()
        .setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(u, null, u.getAuthorities()));
  }

  public static void clear() {
    SecurityContextHolder.clearContext();
  }
}
