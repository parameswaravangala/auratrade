package com.auratrade.api;

import com.auratrade.marketdata.PriceAdjustmentRepository;
import com.auratrade.marketdata.PriceAdjustmentService;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Dev-only: run split and bonus detection and review its findings (ADR 0068). */
@RestController
@Profile("dev")
@RequestMapping("/dev/marketdata/adjustments")
class PriceAdjustmentDevController {

  private final PriceAdjustmentService service;
  private final PriceAdjustmentRepository adjustments;

  PriceAdjustmentDevController(
      PriceAdjustmentService service, PriceAdjustmentRepository adjustments) {
    this.service = service;
    this.adjustments = adjustments;
  }

  /** Scans every active share's history; about a minute. */
  @PostMapping("/detect")
  PriceAdjustmentService.Result detect() {
    return service.detectAll();
  }

  /** Example: /dev/marketdata/adjustments?status=UNCONFIRMED (empty for all). */
  @GetMapping
  List<PriceAdjustmentRepository.Row> list(@RequestParam(defaultValue = "") String status) {
    return adjustments.list(status);
  }

  /**
   * A human decision that detection never overwrites, for example
   * ?instrumentId=42&source=UPSTOX&exDate=2026-11-27&status=REJECTED&note=demerger, not a split.
   */
  @PostMapping("/review")
  Map<String, Object> review(
      @RequestParam long instrumentId,
      @RequestParam String source,
      @RequestParam LocalDate exDate,
      @RequestParam String status,
      @RequestParam String note) {
    boolean updated = adjustments.review(instrumentId, source, exDate, status, note);
    if (!updated) throw new IllegalArgumentException("no such adjustment");
    return Map.of("updated", true, "status", status);
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
  }
}
