package com.auratrade.api;

import com.auratrade.platform.security.AppUser;
import com.auratrade.platform.security.CurrentUser;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.UserAccounts;
import com.auratrade.platform.security.UserAccounts.UserRuleException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sign-in support (ADR 0079). Sign-in and sign-out themselves are Spring Security's form login and
 * logout at {@code POST /api/v1/auth/login} and {@code /logout}; these are the endpoints around
 * them. All profiles.
 */
@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

  private final UserAccounts accounts;

  AuthController(UserAccounts accounts) {
    this.accounts = accounts;
  }

  /** Where the CSRF token goes. Calling this sets the readable {@code XSRF-TOKEN} cookie. */
  record CsrfInfo(String headerName, String cookieName) {}

  @GetMapping("/csrf")
  CsrfInfo csrf(CsrfToken token) {
    token.getToken(); // loads the deferred token, so the cookie is written on this response
    return new CsrfInfo(token.getHeaderName(), "XSRF-TOKEN");
  }

  record Me(long id, String username, String displayName, Role role, boolean mustChangePassword) {}

  @GetMapping("/me")
  Me me() {
    AppUser u = accounts.find(CurrentUser.require().id()).orElseThrow();
    return new Me(u.id(), u.username(), u.displayName(), u.role(), u.mustChangePassword());
  }

  record PasswordChange(String currentPassword, String newPassword) {}

  @PostMapping("/password")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void changePassword(@RequestBody PasswordChange body) {
    accounts.changeOwnPassword(
        CurrentUser.require().id(), body.currentPassword(), body.newPassword());
  }

  @ExceptionHandler(UserRuleException.class)
  ProblemDetail rule(UserRuleException e) {
    ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    p.setProperty("code", "USER_RULE");
    return p;
  }
}
