package com.auratrade.platform.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.Optional;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Re-reads the signed-in user on every request, so a change takes effect at once rather than at the
 * next sign-in: a disabled or removed user is signed out (401), and a user who must change their
 * password may only reach the sign-in endpoints until they do (403, code PASSWORD_CHANGE_REQUIRED).
 * One indexed lookup per request.
 */
class ActiveUserFilter extends OncePerRequestFilter {

  static final String AUTH_PATHS = "/api/v1/auth/";

  private final AppUserRepository users;

  ActiveUserFilter(AppUserRepository users) {
    this.users = users;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Optional<SignedInUser> signedIn = CurrentUser.get();
    if (signedIn.isPresent()) {
      Optional<AppUser> user = users.find(signedIn.get().id());
      if (user.isEmpty() || !user.get().active()) {
        HttpSession session = request.getSession(false);
        if (session != null) {
          session.invalidate();
        }
        SecurityContextHolder.clearContext();
        ProblemResponses.write(
            response, 401, "Unauthorized", "Your account is disabled.", "ACCOUNT_DISABLED");
        return;
      }
      if (user.get().mustChangePassword() && !isAuthPath(request)) {
        ProblemResponses.write(
            response,
            403,
            "Forbidden",
            "Change your password before you continue.",
            "PASSWORD_CHANGE_REQUIRED");
        return;
      }
    }
    chain.doFilter(request, response);
  }

  private static boolean isAuthPath(HttpServletRequest request) {
    String path = request.getRequestURI().substring(request.getContextPath().length());
    return path.startsWith(AUTH_PATHS);
  }
}
