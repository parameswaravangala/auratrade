package com.auratrade.api;

import com.auratrade.news.MarketIntelligenceShadowReview;
import com.auratrade.news.MarketIntelligenceShadowReview.Review;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "auratrade.news.shadow-review.enabled", havingValue = "true")
@RequestMapping("/api/v1/operations/intelligence/assessments/{traceId}/shadow")
class IntelligenceShadowReviewController {

  private final MarketIntelligenceShadowReview reviews;

  IntelligenceShadowReviewController(MarketIntelligenceShadowReview reviews) {
    this.reviews = reviews;
  }

  @PostMapping
  Review review(@PathVariable UUID traceId) {
    return reviews.review(traceId);
  }

  @GetMapping
  Review find(@PathVariable UUID traceId) {
    return reviews.find(traceId).orElseThrow(() -> new NoSuchElementException("No shadow review"));
  }

  @ExceptionHandler(NoSuchElementException.class)
  ProblemDetail missing(NoSuchElementException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, error.getMessage());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail rejected(IllegalArgumentException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, error.getMessage());
  }
}
