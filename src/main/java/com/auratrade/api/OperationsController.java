package com.auratrade.api;

import com.auratrade.operations.OperationsOverview;
import com.auratrade.operations.OperationsService;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The Operations Center (ADR 0082): read-only. Its controls (run now, cancel) are the jobs
 * dashboard's endpoints. Dev profile only until authentication lands.
 */
@RestController
@Profile("dev")
@RequestMapping("/api/v1/operations")
class OperationsController {

  private final OperationsService operations;

  OperationsController(OperationsService operations) {
    this.operations = operations;
  }

  @GetMapping("/overview")
  OperationsOverview overview() {
    return operations.overview();
  }
}
