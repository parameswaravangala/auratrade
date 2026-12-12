package com.auratrade.api;

import com.auratrade.news.ValidatedIntelligenceRelease;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/operations/intelligence/publication/validated")
class ValidatedIntelligenceReleaseController {
  private final ValidatedIntelligenceRelease releases;

  ValidatedIntelligenceReleaseController(ValidatedIntelligenceRelease releases) {
    this.releases = releases;
  }

  @GetMapping
  List<ValidatedIntelligenceRelease.Release> recent() {
    return releases.recent();
  }

  @PostMapping("/{traceId}/{draftVersion}")
  ValidatedIntelligenceRelease.Release release(
      @PathVariable UUID traceId, @PathVariable UUID draftVersion, Principal actor) {
    return releases.release(traceId, draftVersion, actor.getName());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail invalid(IllegalArgumentException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, error.getMessage());
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail blocked(IllegalStateException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, error.getMessage());
  }
}
