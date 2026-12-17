package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.HistoricalIdentityLoader.ArchiveCheck;
import com.auratrade.marketdata.HistoricalIdentityLoader.Expectation;
import com.auratrade.marketdata.HistoricalIdentityLoader.Pins;
import com.auratrade.marketdata.HistoricalIdentityLoader.Report;
import com.auratrade.marketdata.NseBhavcopyParser.NseBhavcopyException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

/**
 * The historical identity loader (Jira execution order 10955, step 1) against real PostgreSQL. The
 * tests inject synthetic pins (archive manifest, quarantine hash, counts, reused-row digest) over a
 * synthetic archive folder and quarantine file, so every refusal can be reached. The production
 * pins are checked separately, without a database. Each test runs in a rolled-back transaction.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class HistoricalIdentityLoaderIT extends PostgresIntegrationTest {

  /** Three ISINs: one already live (series BE), two with no instrument row. */
  private static final Expectation SMALL = new Expectation(3, 2, 1, 2);

  @Autowired JdbcClient jdbc;
  @Autowired PlatformTransactionManager transactions;
  @Autowired NseBhavcopyImporter importer;

  @TempDir Path dir;

  private String liveIsin;
  private String missingA;
  private String missingB;

  private void isins() {
    liveIsin = validIsin("IN0HISTLIV1");
    missingA = validIsin("IN0HISTAA11");
    missingB = validIsin("IN0HISTBB22");
  }

  /** The three ISINs, with the live one in series BE as the production reused rows are. */
  private void newIsins() {
    isins();
    insertLive(liveIsin, "BE");
  }

  @Test
  void dryRunReportsWithoutWriting() throws IOException {
    newIsins();
    Path file = quarantine(liveIsin, missingA, missingB);
    Path folder = archiveFolder();
    HistoricalIdentityLoader loader = loader(manifestOf(folder), sha(file), SMALL);
    Report report = loader.provision(folder, file, false);
    assertThat(report.dryRun()).isTrue();
    assertThat(report.newHistorical()).isEqualTo(2);
    assertThat(report.liveRows()).isEqualTo(1);
    assertThat(report.archives().files()).isEqualTo(2);
    assertThat(historicalRows()).isZero();
  }

  @Test
  void writeProvisionsOnlyTheMissingIsinsAndKeepsTheLiveRowUnchanged() throws IOException {
    newIsins();
    long liveId = idOf(liveIsin);
    Path file = quarantine(liveIsin, missingA, missingB);
    Path folder = archiveFolder();
    Report report = loader(manifestOf(folder), sha(file), SMALL).provision(folder, file, true);
    assertThat(report.historicalAfter()).isEqualTo(2);
    assertThat(idOf(liveIsin)).isEqualTo(liveId);
    assertThat(scopeOf(liveIsin)).isEqualTo("LIVE_MASTER");
    assertThat(scopeOf(missingA)).isEqualTo("HISTORICAL_ONLY");
    assertThat(scopeOf(missingB)).isEqualTo("HISTORICAL_ONLY");
    // Unknown master metadata stays NULL; no symbol, provider key or master date is invented.
    assertThat(
            jdbc.sql(
                    """
                    select count(*) from instrument
                    where isin in (:a, :b) and (trading_symbol is not null or series is not null
                      or segment is not null or instrument_type is not null or tick_size is not null
                      or lot_size is not null or first_seen_on is not null or last_seen_on is not null)
                    """)
                .param("a", missingA)
                .param("b", missingB)
                .query(Long.class)
                .single())
        .isZero();
    assertThat(
            jdbc.sql(
                    "select count(*) from instrument_provider_key where instrument_id in"
                        + " (select id from instrument where isin in (:a, :b))")
                .param("a", missingA)
                .param("b", missingB)
                .query(Long.class)
                .single())
        .isZero();
  }

  @Test
  void aSecondRunInsertsNothing() throws IOException {
    newIsins();
    Path file = quarantine(liveIsin, missingA, missingB);
    Path folder = archiveFolder();
    HistoricalIdentityLoader loader = loader(manifestOf(folder), sha(file), SMALL);
    loader.provision(folder, file, true);
    Report again = loader.provision(folder, file, true);
    assertThat(again.newHistorical()).isZero();
    assertThat(again.alreadyHistorical()).isEqualTo(2);
    assertThat(again.historicalAfter()).isEqualTo(2);
  }

  @Test
  void aWriteVerifiesTheArchivesFirstAndWritesNothingWhenTheyFail() throws IOException {
    newIsins();
    Path file = quarantine(liveIsin, missingA, missingB);
    Path folder = archiveFolder();
    Map<String, String> manifest = manifestOf(folder);
    // Change one archive after the manifest was taken: the write entry point must refuse without
    // writing any row. (Registrations are immutable, so the file is what changes here.)
    Files.writeString(
        folder.resolve("cm02APR2014bhav.csv.zip"), "changed", StandardCharsets.US_ASCII);
    assertThatThrownBy(() -> loader(manifest, sha(file), SMALL).provision(folder, file, true))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("differs from the manifest");
    assertThat(historicalRows()).isZero();
  }

  @Test
  void aQuarantineFileThatDoesNotMatchItsPinnedHashIsRefused() throws IOException {
    newIsins();
    Path file = quarantine(liveIsin, missingA, missingB);
    Path folder = archiveFolder();
    HistoricalIdentityLoader loader = loader(manifestOf(folder), "0".repeat(64), SMALL);
    assertThatThrownBy(() -> loader.provision(folder, file, true))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("pinned SHA-256");
    assertThat(historicalRows()).isZero();
  }

  @Test
  void aMasterThatChangedSinceTheDesignRefusesTheRun() throws IOException {
    newIsins();
    Path file = quarantine(liveIsin, missingA, missingB);
    Path folder = archiveFolder();
    Expectation wrongLive = new Expectation(3, 2, 0, 3);
    assertThatThrownBy(
            () -> loader(manifestOf(folder), sha(file), wrongLive).provision(folder, file, true))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("master has changed");
    assertThat(historicalRows()).isZero();
  }

  @Test
  void reusedRowsThatDoNotMatchThePinnedMappingAreRefused() throws IOException {
    newIsins();
    Path file = quarantine(liveIsin, missingA, missingB);
    Path folder = archiveFolder();
    Pins wrongDigest = new Pins(manifestOf(folder), sha(file), SMALL, "0".repeat(64));
    assertThatThrownBy(() ->
            new HistoricalIdentityLoader(jdbc, transactions, wrongDigest)
                .provision(folder, file, true))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("pinned (ISIN, id, series) mapping");
    assertThat(historicalRows()).isZero();
  }

  @Test
  void aReusedRowOutsideSeriesBeOrBzIsRefused() throws IOException {
    isins();
    insertLive(liveIsin, "EQ");
    Path file = quarantine(liveIsin, missingA, missingB);
    Path folder = archiveFolder();
    assertThatThrownBy(
            () -> loader(manifestOf(folder), sha(file), SMALL).provision(folder, file, false))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("not in series BE or BZ");
  }

  @Test
  void importRefusesWhenAHistoricalIdentityIsNotProvisioned() throws IOException {
    newIsins();
    Path file = quarantine(liveIsin, missingA, missingB);
    Path folder = archiveFolder();
    HistoricalIdentityLoader hist = loader(manifestOf(folder), sha(file), SMALL);
    assertThatThrownBy(() -> hist.importArchives(folder, file, importer))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("not all provisioned");
    assertThat(rawCandleRows()).isZero();
  }

  @Test
  void importRefusesBeforeWritingWhenTheReusedMappingHasDrifted() throws IOException {
    newIsins();
    Path file = quarantine(liveIsin, missingA, missingB);
    Path folder = archiveFolder();
    HistoricalIdentityLoader hist = loader(manifestOf(folder), sha(file), SMALL);
    hist.provision(folder, file, true);
    jdbc.sql(
            "update instrument set series = 'BZ' where exchange = 'NSE' and isin = :isin"
                + " and identity_scope = 'LIVE_MASTER'")
        .param("isin", liveIsin)
        .update();
    assertThatThrownBy(() -> hist.importArchives(folder, file, importer))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("pinned (ISIN, id, series) mapping");
    assertThat(rawCandleRows()).isZero();
  }

  private long rawCandleRows() {
    return jdbc.sql("select count(*) from candle where source = 'NSE_BHAVCOPY_RAW'")
        .query(Long.class)
        .single();
  }

  @Test
  void aQuarantineFileWithAnInvalidOrRepeatedLineIsRefused() throws IOException {
    newIsins();
    String badCheck = liveIsin.substring(0, 11) + ((liveIsin.charAt(11) - '0' + 1) % 10);
    Expectation two = new Expectation(2, 1, 0, 2);
    assertRefusedList(List.of(badCheck, missingA), two, "invalid ISIN");
    assertRefusedList(List.of(missingA, missingA), two, "repeats an ISIN");
    assertRefusedList(List.of(missingA), two, "holds 1 ISINs");
  }

  @Test
  void aQuarantineLineWithAnotherReasonIsRefused() throws IOException {
    newIsins();
    Path file = dir.resolve("reason.txt");
    Files.writeString(
        file,
        "isin\treason\n"
            + missingA
            + "\tSOMETHING_ELSE\n"
            + missingB
            + "\tNO_NSE_EQ_INSTRUMENT_ROW\n",
        StandardCharsets.US_ASCII);
    assertThatThrownBy(() ->
            HistoricalIdentityLoader.readQuarantine(file, sha(file), new Expectation(2, 1, 0, 2)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("is not valid");
  }

  @Test
  void theArchiveManifestMustHoldTheExpectedFileCount() throws IOException {
    Path folder = archiveFolder();
    Map<String, String> manifest = manifestOf(folder);
    // Two files in the manifest, but the pinned count says three.
    assertThatThrownBy(() ->
            loader(manifest, "0".repeat(64), new Expectation(3, 3, 0, 3)).verifyArchives(folder))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("expected 3");
  }

  @Test
  void anExtraFileInTheArchiveFolderIsRefused() throws IOException {
    Path folder = archiveFolder();
    Map<String, String> manifest = manifestOf(folder);
    Files.writeString(
        folder.resolve("cm09APR2014bhav.csv.zip"), "extra", StandardCharsets.US_ASCII);
    assertThatThrownBy(() -> loader(manifest, "0".repeat(64), SMALL).verifyArchives(folder))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("does not hold the manifest's files");
  }

  @Test
  void anArchiveWhoseBytesChangedSinceTheManifestIsRefused() throws IOException {
    Path folder = archiveFolder();
    Map<String, String> manifest = manifestOf(folder);
    Files.writeString(
        folder.resolve("cm01APR2014bhav.csv.zip"), "changed", StandardCharsets.US_ASCII);
    assertThatThrownBy(() -> loader(manifest, "0".repeat(64), SMALL).verifyArchives(folder))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("differs from the manifest");
  }

  @Test
  void anArchiveNameOutsideTheBhavcopyPatternIsRefused() throws IOException {
    Path folder = dir.resolve("names");
    Files.createDirectories(folder);
    Path odd = folder.resolve("aaa.txt");
    Path good = folder.resolve("cm01APR2014bhav.csv.zip");
    Files.writeString(odd, "x", StandardCharsets.US_ASCII);
    Files.writeString(good, "y", StandardCharsets.US_ASCII);
    Map<String, String> manifest = new LinkedHashMap<>();
    manifest.put("aaa.txt", sha(odd));
    manifest.put("cm01APR2014bhav.csv.zip", sha(good));
    assertThatThrownBy(() ->
            loader(manifest, "0".repeat(64), new Expectation(3, 2, 0, 3)).verifyArchives(folder))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("not a bhavcopy name");
  }

  @Test
  void anArchiveDatedOutsideTheWindowIsRefused() {
    assertThatThrownBy(() -> HistoricalIdentityLoader.archiveDate("cm02JAN2020bhav.csv.zip"))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("outside the 2014-2019 window");
  }

  @Test
  void anImpossibleCalendarDateIsRefusedByStrictParsing() {
    assertThatThrownBy(() -> HistoricalIdentityLoader.archiveDate("cm31FEB2014bhav.csv.zip"))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("no valid date");
  }

  @Test
  void anUnregisteredArchiveIsRefused() throws IOException {
    Path folder = dir.resolve("single");
    Files.createDirectories(folder);
    Path file = folder.resolve("cm03MAR2014bhav.csv.zip");
    Files.writeString(file, "a", StandardCharsets.US_ASCII);
    Map<String, String> manifest = Map.of("cm03MAR2014bhav.csv.zip", sha(file));
    assertThatThrownBy(() ->
            loader(manifest, "0".repeat(64), new Expectation(3, 1, 0, 3)).verifyArchives(folder))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("not registered exactly once");
  }

  @Test
  void anArchiveWhoseHashDiffersFromItsRegistrationIsRefused() throws IOException {
    Path folder = dir.resolve("registered-differently");
    Files.createDirectories(folder);
    Path file = folder.resolve("cm04MAR2014bhav.csv.zip");
    Files.writeString(file, "a", StandardCharsets.US_ASCII);
    Map<String, String> manifest = Map.of("cm04MAR2014bhav.csv.zip", sha(file));
    register(LocalDate.of(2014, 3, 4), "0".repeat(64));
    assertThatThrownBy(() ->
            loader(manifest, "0".repeat(64), new Expectation(3, 1, 0, 3)).verifyArchives(folder))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("differs from its registered hash");
  }

  @Test
  void registeredArchivesPassAndTheirDatesAreReported() throws IOException {
    Path folder = archiveFolder();
    ArchiveCheck check =
        loader(manifestOf(folder), "0".repeat(64), new Expectation(3, 2, 0, 3))
            .verifyArchives(folder);
    assertThat(check.files()).isEqualTo(2);
    assertThat(check.first()).isEqualTo(LocalDate.of(2014, 4, 1));
    assertThat(check.last()).isEqualTo(LocalDate.of(2014, 4, 2));
  }

  @Test
  void theProductionManifestIsThePinnedFileWithTheExpectedCount() {
    Map<String, String> manifest = Pins.PRODUCTION.archives();
    assertThat(manifest).hasSize(1478);
    assertThat(Pins.PRODUCTION.expect()).isEqualTo(new Expectation(942, 1478, 106, 836));
    assertThat(manifest.keySet().iterator().next()).isEqualTo("cm01APR2014bhav.csv.zip");
  }

  // --- helpers -------------------------------------------------------------------------------

  private HistoricalIdentityLoader loader(
      Map<String, String> archives, String quarantineSha, Expectation expect) {
    return new HistoricalIdentityLoader(
        jdbc, transactions, new Pins(archives, quarantineSha, expect, reuseDigest()));
  }

  /** The digest the loader computes over this test's reused rows (ISIN, id, series). */
  private String reuseDigest() {
    List<String> lines = new ArrayList<>();
    for (String isin : java.util.Arrays.asList(liveIsin, missingA, missingB)) {
      if (isin == null) {
        continue;
      }
      lines.addAll(
          jdbc.sql(
                  """
                  select isin || '|' || id || '|' || series from instrument
                   where exchange = 'NSE' and isin = :isin and identity_scope = 'LIVE_MASTER'
                  """)
              .param("isin", isin)
              .query(String.class)
              .list());
    }
    lines.sort(null);
    StringBuilder text = new StringBuilder();
    for (String line : lines) {
      text.append(line).append('\n');
    }
    return NseBhavcopyImporter.sha256Hex(text.toString().getBytes(StandardCharsets.UTF_8));
  }

  /** A folder with two registered archives, dated 1 and 2 April 2014. */
  private Path archiveFolder() throws IOException {
    Path folder = dir.resolve("archives");
    Files.createDirectories(folder);
    Path a = folder.resolve("cm01APR2014bhav.csv.zip");
    Path b = folder.resolve("cm02APR2014bhav.csv.zip");
    Files.writeString(a, "a", StandardCharsets.US_ASCII);
    Files.writeString(b, "b", StandardCharsets.US_ASCII);
    register(LocalDate.of(2014, 4, 1), sha(a));
    register(LocalDate.of(2014, 4, 2), sha(b));
    return folder;
  }

  private Map<String, String> manifestOf(Path folder) throws IOException {
    Map<String, String> manifest = new LinkedHashMap<>();
    try (var listing = Files.list(folder)) {
      for (Path file : listing.sorted().toList()) {
        manifest.put(file.getFileName().toString(), sha(file));
      }
    }
    return manifest;
  }

  private void assertRefusedList(List<String> isins, Expectation expect, String message)
      throws IOException {
    Path file = dir.resolve("bad-" + isins.hashCode() + ".txt");
    StringBuilder text = new StringBuilder("isin\treason\n");
    for (String isin : isins) {
      text.append(isin).append("\tNO_NSE_EQ_INSTRUMENT_ROW\n");
    }
    Files.writeString(file, text.toString(), StandardCharsets.US_ASCII);
    assertThatThrownBy(() -> HistoricalIdentityLoader.readQuarantine(file, sha(file), expect))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining(message);
  }

  /** Writes a quarantine file in the production format and returns its path. */
  private Path quarantine(String... isins) throws IOException {
    StringBuilder text = new StringBuilder("isin\treason\n");
    for (String isin : isins) {
      text.append(isin).append("\tNO_NSE_EQ_INSTRUMENT_ROW\n");
    }
    Path file = dir.resolve("quarantine.txt");
    Files.writeString(file, text.toString(), StandardCharsets.US_ASCII);
    return file;
  }

  private void register(LocalDate date, String sha) {
    jdbc.sql(
            """
            insert into nse_bhavcopy_expected_hash (trading_date, file_sha256, source_ref, registered_at)
            values (:d, :sha, 'test', now())
            """)
        .param("d", date)
        .param("sha", sha)
        .update();
  }

  /** A live NSE row in the given series; the production reused rows are in BE or BZ. */
  private void insertLive(String isin, String series) {
    jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', 'SYNTH', :series, 'EQ', 'SYNTHETIC', :isin, 0.05, 1,
                    '2014-01-01', '2026-12-15')
            """)
        .param("isin", isin)
        .param("series", series)
        .update();
  }

  private String scopeOf(String isin) {
    return jdbc.sql("select identity_scope from instrument where exchange = 'NSE' and isin = :isin")
        .param("isin", isin)
        .query(String.class)
        .single();
  }

  private long idOf(String isin) {
    return jdbc.sql("select id from instrument where exchange = 'NSE' and isin = :isin")
        .param("isin", isin)
        .query(Long.class)
        .single();
  }

  /** Historical rows among this test's ISINs only, so shared fixtures never count. */
  private long historicalRows() {
    return jdbc.sql(
            "select count(*) from instrument where identity_scope = 'HISTORICAL_ONLY' and isin in (:a, :b)")
        .param("a", missingA)
        .param("b", missingB)
        .query(Long.class)
        .single();
  }

  private static String sha(Path file) throws IOException {
    return NseBhavcopyImporter.sha256Hex(Files.readAllBytes(file));
  }

  /** A syntactically valid ISIN: two letters, nine letters or digits from the seed, check digit. */
  private static String validIsin(String seed) {
    String first11 = seed.substring(0, 11);
    return first11 + Isin.checkDigit(first11);
  }
}
