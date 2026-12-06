package com.auratrade.api;

import com.auratrade.news.SpecialistOperatorReview;
import com.auratrade.news.SpecialistOperatorReview.Decision;
import com.auratrade.news.SpecialistOperatorReview.Draft;
import java.security.Principal;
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
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/operations/intelligence/operator-reviews")
class SpecialistOperatorReviewController {
  record Claim(UUID draftVersion) {}

  record DecisionInput(UUID draftVersion, Decision decision, String reason) {}

  record Queue(String viewer, List<Draft> drafts) {}

  private final SpecialistOperatorReview reviews;

  SpecialistOperatorReviewController(SpecialistOperatorReview reviews) {
    this.reviews = reviews;
  }

  @GetMapping
  Queue queue(Principal caller) {
    return new Queue(caller.getName(), reviews.queue());
  }

  @PostMapping("/{trace}/claim")
  Draft claim(@PathVariable UUID trace, @RequestBody Claim request, Principal caller) {
    return reviews.claim(trace, request.draftVersion(), caller.getName());
  }

  @PostMapping("/{trace}/decision")
  Draft decide(@PathVariable UUID trace, @RequestBody DecisionInput request, Principal caller) {
    return reviews.decide(
        trace, request.draftVersion(), caller.getName(), request.decision(), request.reason());
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail conflict(IllegalStateException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, error.getMessage());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail invalid(IllegalArgumentException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, error.getMessage());
  }
}
