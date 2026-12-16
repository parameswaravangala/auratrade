package com.auratrade.api;

import com.auratrade.marketdata.HistoricalIdentityLoader;
import com.auratrade.marketdata.HistoricalIdentityLoader.ArchiveCheck;
import com.auratrade.marketdata.HistoricalIdentityLoader.Report;
import com.auratrade.marketdata.NseBhavcopyParser.NseBhavcopyException;
import java.nio.file.Path;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Operator command for the OM-27 historical identities (Jira execution order 10955, step 1). Off
 * unless {@code auratrade.marketdata.historical-identity.enabled} is true; dev profile only; the
 * {@code /dev} tree is owner-only. The paths come from configuration, and the ISIN file and archive
 * folder are checked against pinned hashes and counts in {@link HistoricalIdentityLoader}.
 *
 * <p>{@code dryRun} defaults to true: a run that does not say otherwise only reports.
 */
@RestController
@Profile("dev")
@RequestMapping("/dev/marketdata/historical-identities")
class HistoricalIdentityDevController {

  record ProvisionRequest(Boolean dryRun) {}

  private final HistoricalIdentityLoader loader;
  private final boolean enabled;
  private final String isinFile;
  private final String archiveRoot;

  HistoricalIdentityDevController(
      HistoricalIdentityLoader loader,
      @Value("${auratrade.marketdata.historical-identity.enabled:false}") boolean enabled,
      @Value("${auratrade.marketdata.historical-identity.isin-file:}") String isinFile,
      @Value("${auratrade.marketdata.historical-identity.archive-root:}") String archiveRoot) {
    this.loader = loader;
    this.enabled = enabled;
    this.isinFile = isinFile;
    this.archiveRoot = archiveRoot;
  }

  @PostMapping("/provision")
  ResponseEntity<?> provision(@RequestBody(required = false) ProvisionRequest request) {
    if (!enabled) {
      return ResponseEntity.status(403)
          .body(Map.of("error", "historical identity provisioning is disabled"));
    }
    if (isinFile == null || isinFile.isBlank() || archiveRoot == null || archiveRoot.isBlank()) {
      return ResponseEntity.status(409)
          .body(Map.of("error", "historical identity paths are not configured"));
    }
    boolean dryRun = request == null || request.dryRun() == null || request.dryRun();
    try {
      ArchiveCheck archives =
          loader.verifyArchives(Path.of(archiveRoot), HistoricalIdentityLoader.PINNED.archives());
      Report report =
          loader.provision(
              Path.of(isinFile),
              HistoricalIdentityLoader.QUARANTINE_SHA256,
              HistoricalIdentityLoader.PINNED,
              !dryRun);
      return ResponseEntity.ok(
          Map.of(
              "dryRun", dryRun,
              "archives", archives.files(),
              "firstDate", String.valueOf(archives.first()),
              "lastDate", String.valueOf(archives.last()),
              "report", report));
    } catch (NseBhavcopyException e) {
      return ResponseEntity.unprocessableEntity()
          .body(Map.of("dryRun", dryRun, "error", e.getMessage()));
    }
  }
}
