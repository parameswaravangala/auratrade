package com.auratrade.api;

import com.auratrade.llmgateway.BudgetExceededException;
import com.auratrade.llmgateway.LlmCallFailedException;
import com.auratrade.operations.OperationsOverview;
import com.auratrade.operations.OperationsService;
import com.auratrade.operations.OpsCopilot;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.NoSuchElementException;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The Operations Center (ADR 0082): read-only. Its controls (run now, cancel) are the jobs
 * dashboard's endpoints. Explain and the ops copilot return text only; they never act. Dev profile
 * only until authentication lands.
 */
@RestController
@Profile("dev")
@RequestMapping("/api/v1/operations")
class OperationsController {

  private final OperationsService operations;
  private final OpsCopilot copilot;

  OperationsController(OperationsService operations, OpsCopilot copilot) {
    this.operations = operations;
    this.copilot = copilot;
  }

  @GetMapping("/overview")
  OperationsOverview overview() {
    return operations.overview();
  }

  @GetMapping("/historical-coverage")
  OperationsService.HistoricalCoverage historicalCoverage() {
    return operations.historicalCoverage();
  }

  /**
   * JSON only: a "simple" content type could be sent by any web page's form without a CORS
   * preflight and spend budget.
   */
  @PostMapping(path = "/explain", consumes = MediaType.APPLICATION_JSON_VALUE)
  OpsCopilot.Answer explain(@Valid @RequestBody ExplainRequest request) {
    return copilot.explain(request.job());
  }

  @PostMapping(path = "/ask", consumes = MediaType.APPLICATION_JSON_VALUE)
  OpsCopilot.Answer ask(@Valid @RequestBody AskRequest request) {
    return copilot.ask(request.question().strip());
  }

  record ExplainRequest(@NotBlank @Size(max = 64) @Pattern(regexp = "[a-z0-9-]+") String job) {}

  record AskRequest(@NotBlank @Size(max = 1000) String question) {}

  @ExceptionHandler(NoSuchElementException.class)
  ProblemDetail unknownJob(NoSuchElementException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
  }

  @ExceptionHandler(BudgetExceededException.class)
  ProblemDetail budgetExceeded(BudgetExceededException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, e.getMessage());
  }

  @ExceptionHandler(LlmCallFailedException.class)
  ProblemDetail llmFailed(LlmCallFailedException e) {
    return ProblemDetail.forStatusAndDetail(
        HttpStatus.SERVICE_UNAVAILABLE,
        "The language model did not answer. Is Ollama running? " + e.getMessage());
  }
}
