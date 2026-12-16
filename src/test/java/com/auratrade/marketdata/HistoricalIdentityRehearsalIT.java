package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.HistoricalIdentityLoader.ArchiveCheck;
import com.auratrade.marketdata.HistoricalIdentityLoader.Report;
import com.auratrade.marketdata.NseBhavcopyImporter.FileResult;
import com.auratrade.marketdata.NseBhavcopyImporter.Source;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * OM-27 rehearsal (Jira execution order 10955, step 3). Runs the real Java loader and importer
 * against a disposable scratch database, never the dev or master database. Off unless {@code
 * OM27_REHEARSAL=true}. The database is named by {@code SPRING_DATASOURCE_URL}; the archive folder
 * and the quarantine ISIN file come from {@code OM27_ARCHIVE_ROOT} and {@code OM27_ISIN_FILE}.
 *
 * <p>Writes a plain-text evidence file to {@code OM27_REPORT}: archive check, provisioning reports,
 * per-outcome import counts, and the second-run result. It does not print ISINs or symbols.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "OM27_REHEARSAL", matches = "true")
class HistoricalIdentityRehearsalIT {

  private static final DateTimeFormatter ARCHIVE_DATE =
      new DateTimeFormatterBuilder()
          .parseCaseInsensitive()
          .appendPattern("ddMMMyyyy")
          .toFormatter(Locale.ENGLISH);

  @Autowired HistoricalIdentityLoader loader;
  @Autowired NseBhavcopyImporter importer;

  @Test
  void rehearseLoaderAndImporterOnTheScratchDatabase() throws IOException {
    Path root = Path.of(System.getenv("OM27_ARCHIVE_ROOT"));
    Path isinFile = Path.of(System.getenv("OM27_ISIN_FILE"));
    Path report = Path.of(System.getenv("OM27_REPORT"));
    List<String> log = new ArrayList<>();

    ArchiveCheck archives = loader.verifyArchives(root, HistoricalIdentityLoader.PINNED.archives());
    log.add(
        "archives verified: "
            + archives.files()
            + " first "
            + archives.first()
            + " last "
            + archives.last());

    Report dry =
        loader.provision(
            isinFile,
            HistoricalIdentityLoader.QUARANTINE_SHA256,
            HistoricalIdentityLoader.PINNED,
            false);
    log.add("provision dry run: " + dry);
    Report write =
        loader.provision(
            isinFile,
            HistoricalIdentityLoader.QUARANTINE_SHA256,
            HistoricalIdentityLoader.PINNED,
            true);
    log.add("provision write: " + write);
    Report again =
        loader.provision(
            isinFile,
            HistoricalIdentityLoader.QUARANTINE_SHA256,
            HistoricalIdentityLoader.PINNED,
            true);
    log.add("provision second write: " + again);
    assertThat(again.newHistorical()).isZero();

    Set<String> isins = new TreeSet<>(quarantineIsins(isinFile));
    log.add("allowlist size: " + isins.size());

    List<Source> sources = new ArrayList<>();
    try (Stream<Path> files = Files.list(root)) {
      for (Path file : files.sorted().toList()) {
        String name = file.getFileName().toString();
        String date = name.substring(2, 11);
        LocalDate day = LocalDate.parse(date, ARCHIVE_DATE);
        sources.add(new Source(file, day, null));
      }
    }

    Map<String, Integer> outcomes = new LinkedHashMap<>();
    long inserted = 0;
    long alreadyPresent = 0;
    long noEq = 0;
    long dataRows = 0;
    long start = System.nanoTime();
    for (int from = 0; from < sources.size(); from += 100) {
      List<Source> batch = sources.subList(from, Math.min(from + 100, sources.size()));
      for (FileResult r : importer.importFiles(batch, isins)) {
        outcomes.merge(r.outcome(), 1, Integer::sum);
        inserted += r.inserted();
        alreadyPresent += r.alreadyPresent();
        noEq += r.noEqObservations();
        dataRows += r.dataRows();
      }
    }
    long seconds = (System.nanoTime() - start) / 1_000_000_000L;
    log.add("import outcomes: " + outcomes);
    log.add(
        "import totals: dataRows "
            + dataRows
            + " inserted "
            + inserted
            + " alreadyPresent "
            + alreadyPresent
            + " noEqObservations "
            + noEq
            + " seconds "
            + seconds);

    long insertedAgain = 0;
    Map<String, Integer> againOutcomes = new LinkedHashMap<>();
    for (int from = 0; from < sources.size(); from += 100) {
      List<Source> batch = sources.subList(from, Math.min(from + 100, sources.size()));
      for (FileResult r : importer.importFiles(batch, isins)) {
        againOutcomes.merge(r.outcome(), 1, Integer::sum);
        insertedAgain += r.inserted();
      }
    }
    log.add("second import outcomes: " + againOutcomes + " inserted " + insertedAgain);
    assertThat(insertedAgain).isZero();

    Files.writeString(report, String.join("\n", log) + "\n", StandardCharsets.UTF_8);
  }

  /** The ISINs of the quarantine file, read with the loader's own checks. */
  private static Set<String> quarantineIsins(Path isinFile) throws IOException {
    List<String> lines = Files.readAllLines(isinFile, StandardCharsets.US_ASCII);
    Set<String> isins = new TreeSet<>();
    for (String line : lines.subList(1, lines.size())) {
      if (!line.isBlank()) {
        isins.add(line.split("\t", -1)[0]);
      }
    }
    return isins;
  }
}
