package com.auratrade.omegabridge;

import com.auratrade.omegabridge.OmegaHandoffService.ExperimentRequest;
import com.auratrade.omegabridge.OmegaHandoffService.HandoffException;
import com.auratrade.omegabridge.OmegaHandoffService.Health;
import com.auratrade.omegabridge.OmegaHandoffService.Receipt;
import com.auratrade.omegabridge.OmegaHandoffService.RunStatus;
import com.auratrade.platform.security.CurrentUser;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Synthetic Omega research runs (OM-36 demonstrator). Owners only: the {@code /api/v1/owner/**}
 * rule in the security configuration applies. Responses carry the synthetic label and provenance.
 */
@RestController
@RequestMapping("/api/v1/owner/omega")
class OmegaHandoffController {

  private final OmegaHandoffService service;

  OmegaHandoffController(OmegaHandoffService service) {
    this.service = service;
  }

  @GetMapping("/health")
  Health health() {
    return service.health();
  }

  @PostMapping("/runs")
  ResponseEntity<Receipt> submit(@RequestBody ExperimentRequest request) {
    return ResponseEntity.accepted().body(service.submit(request, CurrentUser.username()));
  }

  @GetMapping("/runs/{runId}")
  RunStatus status(@PathVariable String runId) {
    return service.status(runId);
  }

  @ExceptionHandler(HandoffException.class)
  ResponseEntity<Map<String, String>> refused(HandoffException failure) {
    HttpStatus status =
        switch (failure.code()) {
          case "NOT_FOUND" -> HttpStatus.NOT_FOUND;
          case "SUBMISSION_CONFLICT" -> HttpStatus.CONFLICT;
          case "SUBMISSION_NOT_RECORDED" -> HttpStatus.SERVICE_UNAVAILABLE;
          case "TOO_MANY_PENDING" -> HttpStatus.TOO_MANY_REQUESTS;
          case "NOT_CONFIGURED", "INBOX_UNAVAILABLE", "SIGNING_KEY_UNAVAILABLE" ->
              HttpStatus.SERVICE_UNAVAILABLE;
          default -> HttpStatus.BAD_REQUEST;
        };
    return ResponseEntity.status(status).body(Map.of("error", failure.code()));
  }
}
