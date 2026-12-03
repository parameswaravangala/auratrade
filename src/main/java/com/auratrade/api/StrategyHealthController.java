package com.auratrade.api;

import com.auratrade.llmgateway.BudgetExceededException;
import com.auratrade.overview.GroundedCopilot;
import com.auratrade.overview.StrategyHealth;
import com.auratrade.overview.StrategyHealthService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Strategy health and the grounded copilot for the Intelligence Center (ADR 0073). Dev profile
 * only, like the paper API, until authentication lands: health shows paper results, and the copilot
 * spends LLM budget. Neither approves, proposes or places anything.
 */
@RestController
@Profile("dev")
class StrategyHealthController {

  private final StrategyHealthService health;
  private final GroundedCopilot copilot;

  StrategyHealthController(StrategyHealthService health, GroundedCopilot copilot) {
    this.health = health;
    this.copilot = copilot;
  }

  @GetMapping("/api/v1/strategies/health")
  StrategyHealth health() {
    return health.health();
  }

  /**
   * JSON only: a "simple" content type could be sent by any web page's form without a CORS
   * preflight and spend budget.
   */
  @PostMapping(path = "/api/v1/copilot/ask", consumes = MediaType.APPLICATION_JSON_VALUE)
  GroundedCopilot.Answer ask(@Valid @RequestBody AskRequest request) {
    return copilot.ask(request.question().strip());
  }

  record AskRequest(@NotBlank @Size(max = 1000) String question) {}

  @ExceptionHandler(BudgetExceededException.class)
  ProblemDetail budgetExceeded(BudgetExceededException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, e.getMessage());
  }
}
