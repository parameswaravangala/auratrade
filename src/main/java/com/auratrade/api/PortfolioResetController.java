package com.auratrade.api;

import com.auratrade.paperbroker.PortfolioResets;
import com.auratrade.platform.security.CurrentUser;
import com.auratrade.platform.security.SignedInUser;
import com.auratrade.platform.security.UserAccounts;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Transaction reset of paper accounts (ADR 0090): preview, start, then resume, retry, release or
 * restore. Owners only and CSRF-protected like everything under {@code /api/v1/owner}; starting and
 * restoring also ask for the password again.
 */
@RestController
@RequestMapping("/api/v1/owner/portfolio-resets")
class PortfolioResetController {

  private final PortfolioResets resets;
  private final UserAccounts users;

  PortfolioResetController(PortfolioResets resets, UserAccounts users) {
    this.resets = resets;
    this.users = users;
  }

  record Scope(boolean all, List<Long> accountIds) {}

  record StartRequest(
      UUID requestId,
      boolean all,
      List<Long> accountIds,
      String digest,
      String confirmation,
      String reason,
      String password) {
    @Override
    public String toString() {
      return "StartRequest[" + requestId + "]"; // never the password
    }
  }

  record Password(String password) {
    @Override
    public String toString() {
      return "Password[hidden]";
    }
  }

  @GetMapping
  List<PortfolioResets.Operation> recent() {
    return resets.recent(20);
  }

  @GetMapping("/{id}")
  PortfolioResets.Operation one(@PathVariable long id) {
    return resets.operation(id);
  }

  @PostMapping("/preview")
  PortfolioResets.Preview preview(@RequestBody Scope scope) {
    return resets.preview(scope.all(), scope.accountIds());
  }

  @PostMapping
  @ResponseStatus(HttpStatus.ACCEPTED)
  PortfolioResets.Operation start(@RequestBody StartRequest r) {
    SignedInUser owner = confirmed(r.password());
    return resets.start(
        r.requestId(),
        r.all(),
        r.accountIds(),
        r.digest(),
        r.confirmation(),
        r.reason(),
        owner.getUsername());
  }

  @PostMapping("/{id}/resume")
  PortfolioResets.Operation resume(@PathVariable long id) {
    return resets.resume(id, CurrentUser.username());
  }

  @PostMapping("/{id}/retry")
  PortfolioResets.Operation retry(@PathVariable long id) {
    return resets.retry(id, CurrentUser.username());
  }

  @PostMapping("/{id}/release")
  PortfolioResets.Operation release(@PathVariable long id) {
    return resets.release(id, CurrentUser.username());
  }

  @PostMapping("/{id}/restore")
  PortfolioResets.Operation restore(@PathVariable long id, @RequestBody Password body) {
    return resets.restore(id, confirmed(body.password()).getUsername());
  }

  private SignedInUser confirmed(String password) {
    SignedInUser owner = CurrentUser.require();
    users.confirmPassword(owner.id(), password);
    return owner;
  }

  @ExceptionHandler(UserAccounts.NotConfirmedException.class)
  ProblemDetail notConfirmed(UserAccounts.NotConfirmedException e) {
    return coded(HttpStatus.FORBIDDEN, "REAUTHENTICATION_FAILED", e.getMessage());
  }

  @ExceptionHandler(PortfolioResets.StalePreviewException.class)
  ProblemDetail stale(PortfolioResets.StalePreviewException e) {
    return coded(HttpStatus.CONFLICT, "STALE_PREVIEW", e.getMessage());
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail conflict(IllegalStateException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException e) {
    boolean missing =
        e.getMessage() != null
            && (e.getMessage().startsWith("no paper account")
                || e.getMessage().startsWith("no reset operation"));
    return ProblemDetail.forStatusAndDetail(
        missing ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST, e.getMessage());
  }

  private static ProblemDetail coded(HttpStatus status, String code, String detail) {
    ProblemDetail p = ProblemDetail.forStatusAndDetail(status, detail);
    p.setProperty("code", code);
    return p;
  }
}
