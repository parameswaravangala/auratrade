package com.auratrade.api;

import com.auratrade.marketdata.BackfillCoverage;
import com.auratrade.marketdata.BackfillService;
import com.auratrade.marketdata.CalendarNotCoveredException;
import com.auratrade.marketdata.ExchangeCalendars;
import com.auratrade.paperbroker.PaperScopeGuard;
import com.auratrade.platform.security.CurrentUser;
import java.util.List;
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

/**
 * Market data administration (ADR 0090): candle coverage and missing-candle backfills, and imports
 * of the exchange's holiday circular. Owners only, like everything under {@code /api/v1/owner}.
 */
@RestController
@RequestMapping("/api/v1/owner/market-data")
class MarketDataAdminController {

  private final BackfillCoverage coverage;
  private final BackfillService backfills;
  private final ExchangeCalendars calendars;
  private final PaperScopeGuard scopeGuard;

  MarketDataAdminController(
      BackfillCoverage coverage,
      BackfillService backfills,
      ExchangeCalendars calendars,
      PaperScopeGuard scopeGuard) {
    this.coverage = coverage;
    this.backfills = backfills;
    this.calendars = calendars;
    this.scopeGuard = scopeGuard;
  }

  record StartBackfill(BackfillCoverage.Scope scope, String digest) {}

  record ImportCalendar(ExchangeCalendars.Draft draft, String digest, boolean attested) {}

  @PostMapping("/coverage")
  BackfillCoverage.Coverage coverage(@RequestBody BackfillCoverage.Scope scope) {
    return coverage.coverage(scope);
  }

  @PostMapping("/backfills/preview")
  BackfillCoverage.Plan preview(@RequestBody BackfillCoverage.Scope scope) {
    return coverage.plan(scope);
  }

  @GetMapping("/backfills")
  List<BackfillService.Status> recent() {
    return backfills.recent(20);
  }

  @GetMapping("/backfills/{id}/reconciliation")
  BackfillCoverage.Reconciliation reconciliation(@PathVariable long id) {
    return coverage.reconcile(id);
  }

  @PostMapping("/backfills")
  @ResponseStatus(HttpStatus.ACCEPTED)
  List<BackfillService.Status> start(@RequestBody StartBackfill r) {
    scopeGuard.refuseWhileScoped("a market data backfill");
    if (r.scope() == null) {
      throw new IllegalArgumentException("scope is required");
    }
    return coverage.start(r.scope(), r.digest(), CurrentUser.username());
  }

  @PostMapping("/backfills/{id}/cancel")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void cancel(@PathVariable long id) {
    coverage.cancel(id, CurrentUser.username());
  }

  @PostMapping("/backfills/{id}/retry")
  BackfillService.Status retry(@PathVariable long id) {
    scopeGuard.refuseWhileScoped("a market data backfill");
    return coverage.retry(id, CurrentUser.username());
  }

  @GetMapping("/calendar/versions")
  List<ExchangeCalendars.Version> versions() {
    return calendars.versions();
  }

  @PostMapping("/calendar/preview")
  ExchangeCalendars.Preview previewCalendar(@RequestBody ExchangeCalendars.Draft draft) {
    return calendars.preview(draft);
  }

  @PostMapping("/calendar/versions")
  @ResponseStatus(HttpStatus.CREATED)
  ExchangeCalendars.Version importCalendar(@RequestBody ImportCalendar r) {
    scopeGuard.refuseWhileScoped("a calendar change");
    if (r.draft() == null) {
      throw new IllegalArgumentException("draft is required");
    }
    return calendars.importVersion(r.draft(), r.digest(), r.attested(), CurrentUser.username());
  }

  @ExceptionHandler(CalendarNotCoveredException.class)
  ProblemDetail notCovered(CalendarNotCoveredException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail conflict(IllegalStateException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException e) {
    boolean missing = e.getMessage() != null && e.getMessage().startsWith("no backfill");
    return ProblemDetail.forStatusAndDetail(
        missing ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST, e.getMessage());
  }
}
