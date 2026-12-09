package com.auratrade.api;

import com.auratrade.paperbroker.AccountExecutionPolicy;
import com.auratrade.paperbroker.RecommendationDecisionPreview;
import com.auratrade.platform.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Owner-only staging policy and audited, non-executing decision previews. */
@RestController
@RequestMapping("/api/v1/owner/accounts/{id}/execution-policy")
class AccountExecutionPolicyController {
  private final AccountExecutionPolicy policies;
  private final RecommendationDecisionPreview previews;

  AccountExecutionPolicyController(
      AccountExecutionPolicy policies, RecommendationDecisionPreview previews) {
    this.policies = policies;
    this.previews = previews;
  }

  record Change(
      AccountExecutionPolicy.Style tradingStyle,
      AccountExecutionPolicy.EntrySource entrySource,
      Integer expectedRevision) {}

  @GetMapping
  AccountExecutionPolicy.Policy get(@PathVariable long id) {
    return policies.get(id);
  }

  @PostMapping
  AccountExecutionPolicy.Policy change(@PathVariable long id, @RequestBody Change body) {
    if (body.expectedRevision() == null) {
      throw new IllegalArgumentException("expected revision is required");
    }
    return policies.change(
        id,
        body.tradingStyle(),
        body.entrySource(),
        body.expectedRevision(),
        CurrentUser.username());
  }

  @PostMapping("/preview")
  RecommendationDecisionPreview.Preview preview(@PathVariable long id) {
    return previews.evaluate(id, CurrentUser.username());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail conflict(IllegalStateException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
  }
}
