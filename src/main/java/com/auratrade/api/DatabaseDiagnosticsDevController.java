package com.auratrade.api;

import com.auratrade.platform.diagnostics.DatabaseDiagnosticsService;
import com.auratrade.platform.diagnostics.DatabaseDiagnosticsService.Report;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Local development diagnostics. This endpoint is intentionally GET-only and reports metadata,
 * aggregate counts and date ranges; it never returns credentials, candle rows or trading details.
 */
@RestController
@Profile("dev")
@RequestMapping("/dev/database")
class DatabaseDiagnosticsDevController {

  private final DatabaseDiagnosticsService diagnostics;

  DatabaseDiagnosticsDevController(DatabaseDiagnosticsService diagnostics) {
    this.diagnostics = diagnostics;
  }

  @GetMapping("/diagnostics")
  Report diagnostics() {
    return diagnostics.inspect();
  }
}
