package com.auratrade.api;

import com.auratrade.marketdata.HistoricalIdentityLoader;
import com.auratrade.marketdata.HistoricalIdentityLoader.ArchiveCheck;
import com.auratrade.marketdata.HistoricalIdentityLoader.Report;
import com.auratrade.marketdata.NseBhavcopyImporter;
import com.auratrade.marketdata.NseBhavcopyImporter.FileResult;
import com.auratrade.marketdata.NseBhavcopyParser.NseBhavcopyException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Operator commands for the OM-27 historical identities (Jira execution order 10955). Off unless
 * {@code auratrade.marketdata.historical-identity.enabled} is true; dev profile only; the {@code
 * /dev} tree is owner-only. The paths come from configuration. Every route goes through {@link
 * HistoricalIdentityLoader}, which runs the pinned checks before it reads or writes a row.
 *
 * <p>{@code /provision} defaults to a dry run. {@code /import} writes candles, so it needs {@code
 * "confirm": true} in the body and never runs on a dry-run default.
 */
@RestController
@Profile("dev")
@RequestMapping("/dev/marketdata/historical-identities")
class HistoricalIdentityDevController {

  record ProvisionRequest(Boolean dryRun) {}

  record ImportRequest(Boolean confirm) {}

  private final HistoricalIdentityLoader loader;
  private final NseBhavcopyImporter importer;
  private final boolean enabled;
  private final String isinFile;
  private final String archiveRoot;

  HistoricalIdentityDevController(
      HistoricalIdentityLoader loader,
      NseBhavcopyImporter importer,
      @Value("${auratrade.marketdata.historical-identity.enabled:false}") boolean enabled,
      @Value("${auratrade.marketdata.historical-identity.isin-file:}") String isinFile,
      @Value("${auratrade.marketdata.historical-identity.archive-root:}") String archiveRoot) {
    this.loader = loader;
    this.importer = importer;
    this.enabled = enabled;
    this.isinFile = isinFile;
    this.archiveRoot = archiveRoot;
  }

  @PostMapping("/provision")
  ResponseEntity<?> provision(@RequestBody(required = false) ProvisionRequest request) {
    if (!enabled) {
      return disabled();
    }
    if (paths()) {
      return unconfigured();
    }
    boolean dryRun = request == null || request.dryRun() == null || request.dryRun();
    try {
      Report report = loader.provision(Path.of(archiveRoot), Path.of(isinFile), !dryRun);
      ArchiveCheck archives = report.archives();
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

  @PostMapping("/import")
  ResponseEntity<?> importArchives(@RequestBody(required = false) ImportRequest request) {
    if (!enabled) {
      return disabled();
    }
    if (paths()) {
      return unconfigured();
    }
    if (request == null || !Boolean.TRUE.equals(request.confirm())) {
      return ResponseEntity.unprocessableEntity()
          .body(Map.of("error", "confirm:true is required: this import writes candle rows"));
    }
    try {
      List<FileResult> files =
          loader.importArchives(Path.of(archiveRoot), Path.of(isinFile), importer);
      Map<String, Integer> outcomes = new TreeMap<>();
      long inserted = 0;
      long alreadyPresent = 0;
      long noEq = 0;
      for (FileResult f : files) {
        outcomes.merge(f.outcome(), 1, Integer::sum);
        inserted += f.inserted();
        alreadyPresent += f.alreadyPresent();
        noEq += f.noEqObservations();
      }
      return ResponseEntity.ok(
          Map.of(
              "files", files.size(),
              "outcomes", outcomes,
              "inserted", inserted,
              "alreadyPresent", alreadyPresent,
              "noEqObservations", noEq));
    } catch (NseBhavcopyException e) {
      return ResponseEntity.unprocessableEntity().body(Map.of("error", e.getMessage()));
    }
  }

  private boolean paths() {
    return isinFile == null || isinFile.isBlank() || archiveRoot == null || archiveRoot.isBlank();
  }

  private static ResponseEntity<Map<String, String>> disabled() {
    return ResponseEntity.status(403)
        .body(Map.of("error", "historical identity commands are disabled"));
  }

  private static ResponseEntity<Map<String, String>> unconfigured() {
    return ResponseEntity.status(409)
        .body(Map.of("error", "historical identity paths are not configured"));
  }
}
