package com.auratrade.intelligence;

import com.auratrade.news.OfficialSourceCoverageAudit;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/operations/intelligence/eod-report")
final class EodIntelligenceReportController {
  private final EodReportLatency latency;

  private final EodEventCoverage coverage;
  private final EodExecutionEvidence execution;
  private final OfficialSourceCoverageAudit officialCoverage;

  EodIntelligenceReportController(
      EodReportLatency latency,
      EodEventCoverage coverage,
      EodExecutionEvidence execution,
      OfficialSourceCoverageAudit officialCoverage) {
    this.latency = latency;
    this.coverage = coverage;
    this.execution = execution;
    this.officialCoverage = officialCoverage;
  }

  @GetMapping("/coverage")
  EodEventCoverage.Report coverage(
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate session) {
    return coverage.forSession(session);
  }

  @GetMapping("/qualified-coverage")
  OfficialSourceCoverageAudit.QualifiedCoverage qualifiedCoverage(
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate session) {
    return officialCoverage.qualifiedCoverage(session);
  }

  @GetMapping("/execution")
  List<EodExecutionEvidence.Plan> execution(
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate session) {
    return latency.latestReportId(session).map(execution::find).orElse(List.of());
  }

  @GetMapping("/latency")
  EodReportLatency.Report latency(
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate session) {
    return latency
        .latest(session)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
  }
}
