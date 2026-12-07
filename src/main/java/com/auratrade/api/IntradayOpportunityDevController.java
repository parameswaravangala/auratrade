package com.auratrade.api;

import com.auratrade.marketdata.IntradayOpportunityRepository;
import com.auratrade.marketdata.IntradayOpportunityService;
import com.auratrade.platform.security.CurrentUser;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Dev-only review workflow. Lifecycle changes are audited and cannot create paper orders. */
@RestController
@Profile("dev")
@RequestMapping("/api/v1/opportunities/intraday")
class IntradayOpportunityDevController {
  private final IntradayOpportunityService service;
  private final com.auratrade.marketdata.IntradayOpportunityContextService contextService;

  IntradayOpportunityDevController(
      IntradayOpportunityService service,
      com.auratrade.marketdata.IntradayOpportunityContextService contextService) {
    this.service = service;
    this.contextService = contextService;
  }

  @GetMapping
  List<IntradayOpportunityRepository.Opportunity> list(
      @RequestParam(required = false) String state,
      @RequestParam(defaultValue = "100") int limit,
      @RequestParam(defaultValue = "false") boolean currentSession) {
    return service.list(state, limit, currentSession);
  }

  record Transition(String expectedState, String targetState, String note) {}

  @GetMapping("/{id}/context")
  com.auratrade.marketdata.IntradayOpportunityContextService.ContextBundle context(
      @PathVariable long id) {
    return contextService.forOpportunity(id);
  }

  @GetMapping("/{id}/transitions")
  List<IntradayOpportunityRepository.TransitionAudit> transitions(@PathVariable long id) {
    return service.transitions(id);
  }

  @PostMapping("/{id}/transition")
  IntradayOpportunityRepository.Opportunity transition(
      @PathVariable long id, @RequestBody Transition request) {
    return service.transition(
        id, request.expectedState(), request.targetState(), CurrentUser.username(), request.note());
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
