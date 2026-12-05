package com.auratrade.api;

import com.auratrade.platform.jobs.ExecutionJobService;
import com.auratrade.regime.RegimeSnapshotRepository;
import com.auratrade.regime.RegimeSnapshotService;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read APIs and owner-only, preview-bound regime snapshot backfill. No consumer is switched here.
 */
@RestController
@RequestMapping("/api/v1/regime")
class RegimeController {
  private final RegimeSnapshotService service;
  private final RegimeSnapshotRepository repository;
  private final ExecutionJobService executions;

  RegimeController(
      RegimeSnapshotService service,
      RegimeSnapshotRepository repository,
      ExecutionJobService executions) {
    this.service = service;
    this.repository = repository;
    this.executions = executions;
  }

  @GetMapping("/methodologies")
  List<RegimeSnapshotService.MethodologyView> methodologies() {
    return service.listMethodologies();
  }

  @GetMapping("/snapshots/current")
  RegimeSnapshotService.Current current(
      @RequestParam String methodology,
      @RequestParam String version,
      @RequestParam LocalDate session,
      @RequestParam(required = false) String source) {
    return service.current(methodology, version, session, source);
  }

  @GetMapping("/snapshots")
  RegimeSnapshotService.HistoryPage history(
      @RequestParam String methodology,
      @RequestParam String version,
      @RequestParam LocalDate from,
      @RequestParam LocalDate to,
      @RequestParam(defaultValue = "100") int limit,
      @RequestParam(required = false) LocalDate after,
      @RequestParam(required = false) String source) {
    return service.history(methodology, version, from, to, source, limit, after);
  }

  @GetMapping("/snapshots/{id}/revisions")
  List<RegimeSnapshotRepository.Snapshot> revisions(@PathVariable long id) {
    return service.revisions(id);
  }

  @PostMapping("/fills/previews")
  RegimeSnapshotRepository.Preview preview(
      @RequestParam LocalDate from, @RequestParam LocalDate to, Authentication authentication) {
    return service.createPreview(from, to, authentication.getName());
  }

  @PostMapping("/fills")
  RegimeSnapshotService.FillStarted fill(
      @RequestBody RegimeSnapshotService.FillRequest request, Authentication authentication) {
    return service.startFill(request, authentication.getName());
  }

  @GetMapping("/fills/{executionId}")
  Object fillStatus(@PathVariable UUID executionId) {
    return executions.get(executionId);
  }

  @ExceptionHandler(RegimeSnapshotService.Busy.class)
  ProblemDetail busy(RegimeSnapshotService.Busy e) {
    ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    p.setProperty("code", "REGIME_FILL_BUSY");
    return p;
  }

  @ExceptionHandler(RegimeSnapshotService.PreviewStale.class)
  ProblemDetail stale(RegimeSnapshotService.PreviewStale e) {
    ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    p.setProperty("code", "REGIME_PREVIEW_STALE");
    return p;
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
  }
}
