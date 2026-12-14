package com.auratrade.api;

import com.auratrade.marketdata.NseBhavcopyCampaign;
import com.auratrade.marketdata.NseBhavcopyCampaign.Registration;
import com.auratrade.marketdata.NseBhavcopyCampaign.RunReport;
import com.auratrade.marketdata.NseBhavcopyCampaign.StatusSummary;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Date-wise NSE bhavcopy campaign over the configured local import root (OM-27 item 2). Dev
 * profile, owner only. The folder comes only from {@code
 * auratrade.marketdata.nse-bhavcopy.import-root}; no request can name a path. Nothing is fetched
 * from the network and nothing is scheduled.
 */
@RestController
@Profile("dev")
@RequestMapping("/dev/marketdata/nse-bhavcopy/campaign")
class NseBhavcopyCampaignDevController {

  static final int MAX_ISINS = 50;
  static final int DEFAULT_BATCH = 10;

  record SeedRequest(LocalDate from, LocalDate to) {}

  record RunRequest(Set<String> isins, Integer maxDates) {}

  record ExpectedHashRequest(LocalDate date, String sha256, String sourceRef) {}

  record RetryRequest(Set<String> isins) {}

  private final NseBhavcopyCampaign campaign;
  private final String importRoot;

  NseBhavcopyCampaignDevController(
      NseBhavcopyCampaign campaign,
      @Value("${auratrade.marketdata.nse-bhavcopy.import-root:}") String importRoot) {
    this.campaign = campaign;
    this.importRoot = importRoot;
  }

  @GetMapping("/status")
  StatusSummary status() {
    return campaign.summary();
  }

  @PostMapping("/seed")
  ResponseEntity<?> seed(@RequestBody SeedRequest request) {
    if (request == null || request.from() == null || request.to() == null) {
      return ResponseEntity.badRequest().body(Map.of("error", "from and to are required"));
    }
    try {
      int added = campaign.seed(request.from(), request.to());
      return ResponseEntity.ok(Map.of("added", added));
    } catch (IllegalArgumentException e) {
      return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }
  }

  /**
   * Registers the SHA-256 a session's file must match, from an independent source. Registering the
   * same value again changes nothing; a different value is refused.
   */
  @PostMapping("/expected-hash")
  ResponseEntity<?> expectedHash(@RequestBody ExpectedHashRequest request) {
    if (request == null
        || request.date() == null
        || request.sha256() == null
        || request.sourceRef() == null) {
      return ResponseEntity.badRequest()
          .body(Map.of("error", "date, sha256 and sourceRef are required"));
    }
    try {
      Registration registration =
          campaign.registerExpectedHash(request.date(), request.sha256(), request.sourceRef());
      return ResponseEntity.ok(
          Map.of(
              "newlyRegistered", registration.newlyRegistered(),
              "verification", registration.verification().name()));
    } catch (IllegalArgumentException e) {
      return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }
  }

  /** Verification of one session: derived from the archive and the registered hash. */
  @GetMapping("/verification")
  ResponseEntity<?> verification(@RequestParam LocalDate date) {
    return ResponseEntity.ok(Map.of("verification", campaign.verificationOf(date).name()));
  }

  /** Owner action: resets this allowlist's FAILED sessions so they are retried. */
  @PostMapping("/retry")
  ResponseEntity<?> retry(@RequestBody RetryRequest request) {
    if (request == null || request.isins() == null || request.isins().isEmpty()) {
      return ResponseEntity.badRequest()
          .body(Map.of("error", "an explicit ISIN allowlist is required"));
    }
    try {
      return ResponseEntity.ok(campaign.retryFailed(request.isins()));
    } catch (IllegalArgumentException e) {
      return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }
  }

  @PostMapping("/run")
  ResponseEntity<?> run(@RequestBody RunRequest request) {
    String problem = validateRun(request);
    if (problem != null) {
      return ResponseEntity.badRequest().body(Map.of("error", problem));
    }
    try {
      RunReport report =
          campaign.run(
              Path.of(importRoot),
              request.isins(),
              request.maxDates() == null ? DEFAULT_BATCH : request.maxDates());
      return ResponseEntity.ok(report);
    } catch (IllegalArgumentException e) {
      return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }
  }

  /** Null when the request can run; otherwise a short reason. */
  String validateRun(RunRequest request) {
    if (importRoot == null || importRoot.isBlank()) {
      return "NSE bhavcopy import root is not configured";
    }
    if (request == null || request.isins() == null || request.isins().isEmpty()) {
      return "an explicit ISIN allowlist is required";
    }
    if (request.isins().size() > MAX_ISINS) {
      return "at most " + MAX_ISINS + " ISINs per request";
    }
    return null;
  }
}
