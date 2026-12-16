package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.HistoricalIdentityLoader.Expectation;
import com.auratrade.marketdata.HistoricalIdentityLoader.Report;
import com.auratrade.marketdata.NseBhavcopyParser.NseBhavcopyException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * The historical identity loader (Jira execution order 10955, step 1) against real PostgreSQL. Uses
 * synthetic ISINs, a synthetic archive folder and a synthetic quarantine file; the pinned
 * production hash and counts are only checked by hash here. Each test runs in a rolled-back
 * transaction.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class HistoricalIdentityLoaderIT extends PostgresIntegrationTest {

  /** Three ISINs: one already live, two with no instrument row. */
  private static final Expectation SMALL = new Expectation(3, 2, 1, 2);

  @Autowired HistoricalIdentityLoader loader;
  @Autowired JdbcClient jdbc;

  @TempDir Path dir;

  private String liveIsin;
  private String missingA;
  private String missingB;

  private void newIsins() {
    liveIsin = validIsin("IN0HISTLIV1");
    missingA = validIsin("IN0HISTAA11");
    missingB = validIsin("IN0HISTBB22");
    insertLive(liveIsin);
  }

  @Test
  void dryRunReportsWithoutWriting() throws IOException {
    newIsins();
    Path file = quarantine(liveIsin, missingA, missingB);
    Report report = loader.provision(file, sha(file), SMALL, false);
    assertThat(report.dryRun()).isTrue();
    assertThat(report.newHistorical()).isEqualTo(2);
    assertThat(report.liveRows()).isEqualTo(1);
    assertThat(historicalRows()).isZero();
  }

  @Test
  void writeProvisionsOnlyTheMissingIsinsAndKeepsTheLiveRowUnchanged() throws IOException {
    newIsins();
    long liveId = idOf(liveIsin);
    Path file = quarantine(liveIsin, missingA, missingB);
    Report report = loader.provision(file, sha(file), SMALL, true);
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
    loader.provision(file, sha(file), SMALL, true);
    Report again = loader.provision(file, sha(file), SMALL, true);
    assertThat(again.newHistorical()).isZero();
    assertThat(again.alreadyHistorical()).isEqualTo(2);
    assertThat(again.historicalAfter()).isEqualTo(2);
  }

  @Test
  void aQuarantineFileThatDoesNotMatchItsPinnedHashIsRefused() throws IOException {
    newIsins();
    Path file = quarantine(liveIsin, missingA, missingB);
    assertThatThrownBy(() -> loader.provision(file, "0".repeat(64), SMALL, true))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("pinned SHA-256");
    assertThat(historicalRows()).isZero();
  }

  @Test
  void aMasterThatChangedSinceTheDesignRefusesTheRun() throws IOException {
    newIsins();
    Path file = quarantine(liveIsin, missingA, missingB);
    Expectation wrongLive = new Expectation(3, 2, 0, 3);
    assertThatThrownBy(() -> loader.provision(file, sha(file), wrongLive, true))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("master has changed");
    assertThat(historicalRows()).isZero();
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
  void theArchiveFolderMustHoldTheExpectedFileCount() throws IOException {
    archive("cm01APR2014bhav.csv.zip", "a");
    assertThatThrownBy(() -> loader.verifyArchives(dir, 2))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("expected 2");
  }

  @Test
  void anArchiveNameOutsideTheBhavcopyPatternIsRefused() throws IOException {
    archive("cm01APR2014bhav.csv.zip", "a");
    archive("aaa.txt", "b");
    assertThatThrownBy(() -> loader.verifyArchives(dir, 2))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("not a bhavcopy name");
  }

  @Test
  void anArchiveDatedOutsideTheWindowIsRefused() throws IOException {
    archive("cm02JAN2020bhav.csv.zip", "a");
    assertThatThrownBy(() -> loader.verifyArchives(dir, 1))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("outside the 2014-2019 window");
  }

  @Test
  void anUnregisteredArchiveIsRefused() throws IOException {
    archive("cm03MAR2014bhav.csv.zip", "a");
    assertThatThrownBy(() -> loader.verifyArchives(dir, 1))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("not registered");
  }

  @Test
  void anArchiveWhoseHashDiffersFromItsRegistrationIsRefused() throws IOException {
    archive("cm04MAR2014bhav.csv.zip", "a");
    register(LocalDate.of(2014, 3, 4), "0".repeat(64));
    assertThatThrownBy(() -> loader.verifyArchives(dir, 1))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("differs from its registered hash");
  }

  @Test
  void registeredArchivesPassAndTheirDatesAreReported() throws IOException {
    Path a = archive("cm05MAR2014bhav.csv.zip", "a");
    Path b = archive("cm06MAR2015bhav.csv.zip", "b");
    register(LocalDate.of(2014, 3, 5), sha(a));
    register(LocalDate.of(2015, 3, 6), sha(b));
    HistoricalIdentityLoader.ArchiveCheck check = loader.verifyArchives(dir, 2);
    assertThat(check.files()).isEqualTo(2);
    assertThat(check.first()).isEqualTo(LocalDate.of(2014, 3, 5));
    assertThat(check.last()).isEqualTo(LocalDate.of(2015, 3, 6));
  }

  // --- helpers -------------------------------------------------------------------------------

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

  private Path archive(String name, String content) throws IOException {
    Path file = dir.resolve(name);
    Files.writeString(file, content, StandardCharsets.US_ASCII);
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

  private void insertLive(String isin) {
    jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', 'SYNTH', 'EQ', 'EQ', 'SYNTHETIC', :isin, 0.05, 1,
                    '2014-01-01', '2026-12-15')
            """)
        .param("isin", isin)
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

  private long count(String fromAndWhere) {
    return jdbc.sql("select count(*) from " + fromAndWhere).query(Long.class).single();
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
