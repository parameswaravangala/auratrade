package com.auratrade.api;

import com.auratrade.platform.lifecycle.StrategyLifecycleService;
import com.auratrade.platform.lifecycle.StrategyLifecycleService.Lifecycle;
import com.auratrade.platform.security.CurrentUser;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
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

/** Dev-only human approval and paper-deployment registration endpoints. */
@RestController
@Profile("dev")
@RequestMapping("/dev/strategies")
class StrategyLifecycleDevController {
  private final StrategyLifecycleService lifecycle;

  StrategyLifecycleDevController(StrategyLifecycleService lifecycle) {
    this.lifecycle = lifecycle;
  }

  @GetMapping("/{id}/lifecycle")
  List<Lifecycle> list(@PathVariable String id) {
    return lifecycle.list(id);
  }

  record ApprovalRequest(UUID validationJobId, String note) {}

  @PostMapping("/{id}/approve")
  @ResponseStatus(HttpStatus.CREATED)
  Lifecycle approve(@PathVariable String id, @RequestBody ApprovalRequest request) {
    return lifecycle.approve(id, request.validationJobId(), CurrentUser.username(), request.note());
  }

  record PaperDeploymentRequest(Long paperAccountId, String note) {}

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, error.getMessage());
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail conflict(IllegalStateException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, error.getMessage());
  }

  @PostMapping("/lifecycle/{lifecycleId}/paper-deploy")
  Lifecycle deploy(@PathVariable UUID lifecycleId, @RequestBody PaperDeploymentRequest request) {
    if (request.paperAccountId() == null) {
      throw new IllegalArgumentException(
          "paperAccountId is required; choose an existing paper account explicitly.");
    }
    return lifecycle.deploy(
        lifecycleId, request.paperAccountId(), CurrentUser.username(), request.note());
  }
}
