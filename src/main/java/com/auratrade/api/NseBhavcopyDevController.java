package com.auratrade.api;

import com.auratrade.marketdata.NseBhavcopyImporter;
import com.auratrade.marketdata.NseBhavcopyImporter.FileResult;
import com.auratrade.marketdata.NseBhavcopyImporter.Source;
import com.auratrade.marketdata.NseBhavcopyParser.NseBhavcopyException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Local import of founder-downloaded NSE raw bhavcopy ZIPs (OM-27). Dev profile only, owner only.
 * Dry run by default: nothing is written unless the request sets {@code dryRun} to {@code false}.
 * Every file must lie under the configured import root ({@code
 * auratrade.marketdata.nse-bhavcopy.import-root}); without that setting the endpoint refuses every
 * request. Symbolic links and paths that escape the root are refused. Nothing is scheduled and
 * nothing is fetched from the network.
 */
@RestController
@Profile("dev")
@RequestMapping("/dev/marketdata/nse-bhavcopy")
class NseBhavcopyDevController {

  static final int MAX_FILES = 8;
  static final int MAX_ISINS = 50;

  record FileEntry(String path, LocalDate tradingDate, String sha256) {}

  record ImportRequest(Set<String> isins, List<FileEntry> files, Boolean dryRun) {}

  private final NseBhavcopyImporter importer;
  private final String importRoot;

  NseBhavcopyDevController(
      NseBhavcopyImporter importer,
      @Value("${auratrade.marketdata.nse-bhavcopy.import-root:}") String importRoot) {
    this.importer = importer;
    this.importRoot = importRoot;
  }

  @PostMapping("/import")
  ResponseEntity<?> run(@RequestBody ImportRequest request) {
    String problem = validate(request);
    if (problem != null) {
      return ResponseEntity.badRequest().body(Map.of("error", problem));
    }
    boolean dryRun = request.dryRun() == null || request.dryRun();
    try {
      List<Source> sources = new java.util.ArrayList<>();
      for (FileEntry f : request.files()) {
        sources.add(new Source(confine(f.path()), f.tradingDate(), f.sha256()));
      }
      List<FileResult> results =
          dryRun
              ? importer.planFiles(sources, request.isins())
              : importer.importFiles(sources, request.isins());
      return ResponseEntity.ok(Map.of("dryRun", dryRun, "files", results));
    } catch (NseBhavcopyException | PathRefusedException e) {
      return ResponseEntity.unprocessableEntity()
          .body(Map.of("dryRun", dryRun, "error", e.getMessage()));
    }
  }

  /** Null when the request is well formed and within bounds; otherwise a short reason. */
  String validate(ImportRequest request) {
    if (importRoot == null || importRoot.isBlank()) {
      return "NSE bhavcopy import root is not configured";
    }
    if (request.files() == null || request.files().isEmpty()) {
      return "at least one file is required";
    }
    if (request.files().size() > MAX_FILES) {
      return "at most " + MAX_FILES + " files per request";
    }
    if (request.isins() == null || request.isins().isEmpty()) {
      return "an explicit ISIN allowlist is required";
    }
    if (request.isins().size() > MAX_ISINS) {
      return "at most " + MAX_ISINS + " ISINs per request";
    }
    for (FileEntry f : request.files()) {
      if (f == null || f.path() == null || f.path().isBlank()) {
        return "every file needs a path";
      }
      if (f.tradingDate() == null) {
        return "every file needs a trading date";
      }
      if (f.sha256() == null || !f.sha256().matches("[0-9a-fA-F]{64}")) {
        return "every file needs a 64-character SHA256";
      }
    }
    return null;
  }

  /**
   * Resolves a requested path under the import root. The file must be a regular file (not a
   * directory, not a symbolic link), and its real path must start with the real root.
   */
  Path confine(String requested) {
    return confine(Path.of(importRoot), requested);
  }

  static Path confine(Path root, String requested) {
    try {
      Path realRoot = root.toRealPath();
      Path candidate = realRoot.resolve(requested).normalize();
      if (!candidate.startsWith(realRoot)) {
        throw new PathRefusedException("file path is outside the import root");
      }
      if (Files.isSymbolicLink(candidate)) {
        throw new PathRefusedException("symbolic links are not accepted");
      }
      if (!Files.isRegularFile(candidate)) {
        throw new PathRefusedException("file not found under the import root");
      }
      Path real = candidate.toRealPath();
      if (!real.startsWith(realRoot)) {
        throw new PathRefusedException("file resolves outside the import root");
      }
      return real;
    } catch (IOException | InvalidPathException e) {
      throw new PathRefusedException("file path cannot be resolved under the import root");
    }
  }

  /** Path refused by the confinement rules. The message names the rule, not the path. */
  static final class PathRefusedException extends RuntimeException {
    PathRefusedException(String message) {
      super(message);
    }
  }
}
