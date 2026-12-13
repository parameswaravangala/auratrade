package com.auratrade.api;

import com.auratrade.marketdata.NseBhavcopyImporter;
import com.auratrade.marketdata.NseBhavcopyImporter.FileResult;
import com.auratrade.marketdata.NseBhavcopyImporter.Source;
import com.auratrade.marketdata.NseBhavcopyParser.NseBhavcopyException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Local, owner-only import of founder-downloaded NSE raw bhavcopy ZIPs (OM-27). Dry run by default:
 * the plan is computed and nothing is written unless the request sets {@code dryRun} to {@code
 * false} explicitly. The caller names every file, its trading date and its SHA256, and the ISIN
 * allowlist. Nothing is scheduled and nothing is fetched from the network.
 */
@RestController
@RequestMapping("/dev/marketdata/nse-bhavcopy")
class NseBhavcopyDevController {

  record FileEntry(String path, LocalDate tradingDate, String sha256) {}

  record ImportRequest(Set<String> isins, List<FileEntry> files, Boolean dryRun) {}

  private final NseBhavcopyImporter importer;

  NseBhavcopyDevController(NseBhavcopyImporter importer) {
    this.importer = importer;
  }

  @PostMapping("/import")
  ResponseEntity<?> run(@RequestBody ImportRequest request) {
    if (request.files() == null || request.files().isEmpty()) {
      return ResponseEntity.badRequest().body(Map.of("error", "at least one file is required"));
    }
    List<Source> sources =
        request.files().stream()
            .map(f -> new Source(Path.of(f.path()), f.tradingDate(), f.sha256()))
            .toList();
    boolean dryRun = request.dryRun() == null || request.dryRun();
    try {
      List<FileResult> results =
          dryRun
              ? importer.planFiles(sources, request.isins())
              : importer.importFiles(sources, request.isins());
      return ResponseEntity.ok(Map.of("dryRun", dryRun, "files", results));
    } catch (NseBhavcopyException e) {
      return ResponseEntity.unprocessableEntity()
          .body(Map.of("dryRun", dryRun, "error", e.getMessage()));
    }
  }
}
