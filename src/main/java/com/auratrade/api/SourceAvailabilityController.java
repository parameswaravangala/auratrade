package com.auratrade.api;

import com.auratrade.news.SourceAvailabilityVerification;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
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
@RequestMapping("/api/v1/operations/intelligence/availability")
class SourceAvailabilityController {
  record Verification(Instant availableAt, String evidenceUrl, String reason) {}

  private final SourceAvailabilityVerification verification;

  SourceAvailabilityController(SourceAvailabilityVerification verification) {
    this.verification = verification;
  }

  @GetMapping("/pending")
  List<SourceAvailabilityVerification.Candidate> pending() {
    return verification.pending();
  }

  @PostMapping("/{traceId}/verify")
  SourceAvailabilityVerification.Result verify(
      @PathVariable UUID traceId, @RequestBody Verification request, Principal owner) {
    return verification.verify(
        traceId, request.availableAt(), request.evidenceUrl(), request.reason(), owner.getName());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail invalid(IllegalArgumentException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, error.getMessage());
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail conflict(IllegalStateException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, error.getMessage());
  }

  @ExceptionHandler(NoSuchElementException.class)
  ProblemDetail missing(NoSuchElementException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, error.getMessage());
  }
}
