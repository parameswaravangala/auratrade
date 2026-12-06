package com.auratrade.api;

import com.auratrade.news.MarketIntelligenceAssessmentService;
import com.auratrade.news.MarketIntelligenceAssessmentService.Assessment;
import java.util.NoSuchElementException;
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
@RequestMapping("/api/v1/operations/intelligence/assessments")
class IntelligenceAssessmentController {

  private final MarketIntelligenceAssessmentService assessments;

  IntelligenceAssessmentController(MarketIntelligenceAssessmentService assessments) {
    this.assessments = assessments;
  }

  @PostMapping("/{traceId}/screen")
  Assessment screen(@PathVariable UUID traceId) {
    return assessments.screen(traceId);
  }

  @GetMapping("/{traceId}")
  Assessment find(@PathVariable UUID traceId) {
    return assessments
        .find(traceId)
        .orElseThrow(() -> new NoSuchElementException("No assessment for the event trace"));
  }

  @ExceptionHandler(NoSuchElementException.class)
  ProblemDetail missingAssessment(NoSuchElementException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, error.getMessage());
  }
}
