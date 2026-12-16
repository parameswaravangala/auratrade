package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.NseBhavcopyCampaign.Registration;
import com.auratrade.marketdata.NseBhavcopyCampaign.RunReport;
import com.auratrade.marketdata.NseBhavcopyCampaign.Verification;
import com.auratrade.marketdata.NseBhavcopyImporter.Source;
import com.auratrade.marketdata.NseBhavcopyParser.NseBhavcopyException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Date-wise campaign over a local folder, in an isolated test database (OM-27 item 2). Synthetic
 * archives only. Covers seeding, missing files, resume, bounded failure retries, per-scope status
 * (allowlist expansion and alternation), the capped expansion failure with explicit retry, batch
 * bounds, the same-date lock, registered hashes (enforced on import, late matching and conflicting
 * registration, concurrent registration) and the stale-failure guard.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class NseBhavcopyCampaignIT extends PostgresIntegrationTest {

  private static final String[] ISINS = {"INE000T00031", "INE000T00032", "INE000T00033"};
  private static final String[] SYMBOLS = {"CMPA", "CMPB", "CMPC"};
  private static final Set<String> ALLOWED = Set.of(ISINS);
  private static final Set<String> FIRST = Set.of(ISINS[0]);
  private static final DateTimeFormatter BHAV_DATE =
      DateTimeFormatter.ofPattern("dd-MMM-uuuu", Locale.ENGLISH);

  @Autowired JdbcClient jdbc;
  @Autowired PlatformTransactionManager transactions;
  @Autowired NseBhavcopyCampaign campaign;
  @Autowired NseBhavcopyImporter importer;
  @Autowired TradingCalendar calendar;

  @TempDir Path dir;

  private ExecutorService worker;

  @BeforeEach
  void setUp() {
    jdbc.sql(
            """
            truncate nse_bhavcopy_campaign_day, nse_bhavcopy_campaign_scope,
                     nse_bhavcopy_campaign_session, nse_bhavcopy_expected_hash,
                     historical_identity_extraction, historical_identity_observation, nse_bhavcopy_absence, nse_bhavcopy_import_selection, nse_bhavcopy_archive,
                     candle_quality, candle, instrument_provider_key, instrument restart identity cascade
            """)
        .update();
    for (int i = 0; i < ISINS.length; i++) {
      jdbc.sql(
              """
              insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                      name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
              values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', 'SYNTHETIC', :isin, 0.05, 1,
                      '2014-01-01', '2026-12-13')
              """)
          .param("symbol", SYMBOLS[i])
          .param("isin", ISINS[i])
          .update();
    }
    worker = Executors.newSingleThreadExecutor();
  }

  @AfterEach
  void tearDown() {
    worker.shutdownNow();
  }

  private void writeArchive(LocalDate day) throws IOException {
    String date = BHAV_DATE.format(day).toUpperCase(Locale.ROOT);
    List<String> lines = new ArrayList<>();
    lines.add(NseBhavcopyParser.HEADER);
    for (int i = 0; i < ISINS.length; i++) {
      int open = 100 + i;
      lines.add(
          String.join(
              ",",
              SYMBOLS[i],
              "EQ",
              open + ".00",
              (open + 5) + ".00",
              (open - 1) + ".00",
              (open + 2) + ".50",
              (open + 2) + ".50",
              (open + 2) + ".50",
              "1000",
              "5000",
              date,
              "10",
              ISINS[i],
              ""));
    }
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream out = new ZipOutputStream(bytes)) {
      out.putNextEntry(new ZipEntry("synthetic.csv"));
      out.write((String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
      out.closeEntry();
    }
    Files.write(dir.resolve(NseBhavcopyCampaign.fileName(day)), bytes.toByteArray());
  }

  /** Status of a session under the given allowlist's scope. */
  private String statusFor(LocalDate day, Set<String> isins) {
    return jdbc.sql(
            "select status from nse_bhavcopy_campaign_day where trading_date = :d and scope_sha256 = :s")
        .param("d", day)
        .param("s", NseBhavcopyCampaign.scopeHash(isins))
        .query(String.class)
        .single();
  }

  private String status(LocalDate day) {
    return statusFor(day, ALLOWED);
  }

  private long count(String sql) {
    return jdbc.sql(sql).query(Long.class).single();
  }

  private String actualHash(LocalDate day) throws IOException {
    return NseBhavcopyImporter.sha256Hex(
            Files.readAllBytes(dir.resolve(NseBhavcopyCampaign.fileName(day))))
        .toLowerCase(Locale.ROOT);
  }

  private static String otherHash(String real) {
    char first = real.charAt(0);
    return real.replace(first, first == 'a' ? 'b' : 'a');
  }

  @Test
  void seedingIsIdempotentAndRefusesOutOfWindowRanges() {
    List<LocalDate> sessions =
        calendar.tradingDaysBetween(LocalDate.of(2014, 3, 20), LocalDate.of(2014, 3, 24));
    assertThat(sessions).contains(LocalDate.of(2014, 3, 22));

    assertThat(campaign.seed(LocalDate.of(2014, 3, 20), LocalDate.of(2014, 3, 24)))
        .isEqualTo(sessions.size());
    assertThat(campaign.seed(LocalDate.of(2014, 3, 20), LocalDate.of(2014, 3, 24))).isZero();
    assertThatThrownBy(() -> campaign.seed(LocalDate.of(2013, 12, 30), LocalDate.of(2014, 1, 2)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void missingFilesAreRecordedAndResumeAfterTheFileArrives() throws IOException {
    List<LocalDate> days =
        calendar.tradingDaysBetween(LocalDate.of(2014, 3, 20), LocalDate.of(2014, 3, 24));
    campaign.seed(LocalDate.of(2014, 3, 20), LocalDate.of(2014, 3, 24));
    LocalDate first = days.get(0);
    writeArchive(first);

    RunReport firstRun = campaign.run(dir, ALLOWED, 50);
    assertThat(firstRun.imported()).isEqualTo(1);
    assertThat(firstRun.missing()).isEqualTo(days.size() - 1);
    assertThat(firstRun.failed()).isZero();
    assertThat(status(first)).isEqualTo("IMPORTED");
    assertThat(status(days.get(1))).isEqualTo("MISSING");

    for (LocalDate day : days.subList(1, days.size())) {
      writeArchive(day);
    }
    RunReport resumed = campaign.run(dir, ALLOWED, 50);
    assertThat(resumed.selected()).isEqualTo(days.size() - 1);
    assertThat(resumed.imported()).isEqualTo(days.size() - 1);
    assertThat(count("select count(*) from nse_bhavcopy_archive")).isEqualTo(days.size());
    assertThat(count("select count(*) from candle where source = 'NSE_BHAVCOPY_RAW'"))
        .isEqualTo(3L * days.size());
  }

  @Test
  void aFailingFileLeavesNoBarsRetriesBoundedAndStopsAfterTheLimit() throws IOException {
    List<LocalDate> days =
        calendar.tradingDaysBetween(LocalDate.of(2015, 2, 25), LocalDate.of(2015, 3, 2));
    campaign.seed(LocalDate.of(2015, 2, 25), LocalDate.of(2015, 3, 2));
    LocalDate broken = days.get(0);
    Files.write(dir.resolve(NseBhavcopyCampaign.fileName(broken)), "not a zip".getBytes());

    // A batch that covers every date: the broken date is retried in each run.
    for (int run = 1; run <= NseBhavcopyCampaign.MAX_ATTEMPTS; run++) {
      RunReport report = campaign.run(dir, ALLOWED, 50);
      assertThat(report.failed()).isEqualTo(1);
      assertThat(status(broken)).isEqualTo("FAILED");
    }
    assertThat(failedAttempts(broken, ALLOWED)).isEqualTo(NseBhavcopyCampaign.MAX_ATTEMPTS);
    assertThat(lastError(broken, ALLOWED)).isNotBlank();
    assertThat(
            count(
                "select count(*) from nse_bhavcopy_archive where trading_date = '" + broken + "'"))
        .isZero();

    // After the limit the broken date is no longer selected, so it cannot loop forever.
    RunReport afterLimit = campaign.run(dir, ALLOWED, 50);
    assertThat(afterLimit.failed()).isZero();
    assertThat(status(broken)).isEqualTo("FAILED");
  }

  private int failedAttempts(LocalDate day, Set<String> isins) {
    return jdbc.sql(
            "select failed_attempts from nse_bhavcopy_campaign_day where trading_date = :d and scope_sha256 = :s")
        .param("d", day)
        .param("s", NseBhavcopyCampaign.scopeHash(isins))
        .query(Integer.class)
        .single();
  }

  private String lastError(LocalDate day, Set<String> isins) {
    return jdbc.sql(
            "select last_error from nse_bhavcopy_campaign_day where trading_date = :d and scope_sha256 = :s")
        .param("d", day)
        .param("s", NseBhavcopyCampaign.scopeHash(isins))
        .query(String.class)
        .single();
  }

  @Test
  void batchesAreBoundedAndTheCallerMustAskForAValidSize() throws IOException {
    List<LocalDate> days =
        calendar.tradingDaysBetween(LocalDate.of(2016, 10, 27), LocalDate.of(2016, 10, 31));
    campaign.seed(LocalDate.of(2016, 10, 27), LocalDate.of(2016, 10, 31));
    for (LocalDate day : days) {
      writeArchive(day);
    }

    RunReport one = campaign.run(dir, ALLOWED, 1);
    assertThat(one.selected()).isEqualTo(1);
    assertThat(one.imported()).isEqualTo(1);
    assertThat(status(days.get(0))).isEqualTo("IMPORTED");
    assertThat(status(days.get(1))).isEqualTo("PENDING");

    assertThatThrownBy(() -> campaign.run(dir, ALLOWED, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> campaign.run(dir, ALLOWED, NseBhavcopyCampaign.MAX_BATCH + 1))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aSecondRunOfTheSameDateIsRefusedWhileTheFirstHoldsTheLock() throws Exception {
    LocalDate day =
        calendar.tradingDaysBetween(LocalDate.of(2017, 10, 16), LocalDate.of(2017, 10, 16)).get(0);
    campaign.seed(day, day);
    writeArchive(day);

    TransactionTemplate holder = new TransactionTemplate(transactions);
    RunReport report =
        holder.execute(status -> {
          Boolean held =
              jdbc.sql("select pg_try_advisory_xact_lock(hashtextextended(:key, 0))")
                  .param("key", NseBhavcopyImporter.dateLockKey(day))
                  .query(Boolean.class)
                  .single();
          assertThat(held).isTrue();
          try {
            return worker.submit(() -> campaign.run(dir, ALLOWED, 1)).get(30, TimeUnit.SECONDS);
          } catch (Exception e) {
            throw new IllegalStateException(e);
          }
        });

    assertThat(report.busy()).isEqualTo(1);
    assertThat(report.imported()).isZero();
    assertThat(status(day)).isEqualTo("PENDING");
    assertThat(count("select count(*) from nse_bhavcopy_archive")).isZero();
  }

  @Test
  void anExpandedAllowlistMakesImportedDatesDueAgainAndAddsOnlyTheNewSelections()
      throws IOException {
    LocalDate from = LocalDate.of(2014, 3, 20);
    LocalDate to = LocalDate.of(2014, 3, 21);
    List<LocalDate> days = calendar.tradingDaysBetween(from, to);
    campaign.seed(from, to);
    for (LocalDate day : days) {
      writeArchive(day);
    }

    RunReport narrow = campaign.run(dir, FIRST, 50);
    assertThat(narrow.imported()).isEqualTo(days.size());
    assertThat(count("select count(*) from nse_bhavcopy_import_selection")).isEqualTo(days.size());

    RunReport expanded = campaign.run(dir, ALLOWED, 50);
    assertThat(expanded.selected()).isEqualTo(days.size());
    assertThat(expanded.imported()).isEqualTo(days.size());
    assertThat(expanded.skipped()).isZero();
    assertThat(count("select count(*) from nse_bhavcopy_archive")).isEqualTo(days.size());
    assertThat(count("select count(*) from nse_bhavcopy_import_selection"))
        .isEqualTo(3L * days.size());

    assertThat(campaign.run(dir, ALLOWED, 50).selected()).isZero();
  }

  @Test
  void alternatingAllowlistsNeverReprocessAScopeThatIsAlreadyComplete() throws IOException {
    LocalDate from = LocalDate.of(2014, 3, 20);
    LocalDate to = LocalDate.of(2014, 3, 21);
    List<LocalDate> days = calendar.tradingDaysBetween(from, to);
    campaign.seed(from, to);
    for (LocalDate day : days) {
      writeArchive(day);
    }

    assertThat(campaign.run(dir, FIRST, 50).imported()).isEqualTo(days.size());
    assertThat(campaign.run(dir, ALLOWED, 50).imported()).isEqualTo(days.size());
    // Going back to the smaller set, and again to the larger one: nothing is due.
    assertThat(campaign.run(dir, FIRST, 50).selected()).isZero();
    assertThat(campaign.run(dir, ALLOWED, 50).selected()).isZero();
    assertThat(count("select count(*) from nse_bhavcopy_import_selection"))
        .isEqualTo(3L * days.size());
    assertThat(count("select count(*) from nse_bhavcopy_archive")).isEqualTo(days.size());
  }

  @Test
  void aFailedExpansionIsCappedKeepsTheBaseScopeAndIsRetriedOnlyOnRequest() throws IOException {
    LocalDate day =
        calendar.tradingDaysBetween(LocalDate.of(2014, 3, 24), LocalDate.of(2014, 3, 24)).get(0);
    campaign.seed(day, day);
    writeArchive(day);
    campaign.run(dir, FIRST, 5);
    assertThat(statusFor(day, FIRST)).isEqualTo("IMPORTED");

    Files.write(
        dir.resolve(NseBhavcopyCampaign.fileName(day)), "changed".getBytes(StandardCharsets.UTF_8));
    for (int run = 1; run <= NseBhavcopyCampaign.MAX_ATTEMPTS; run++) {
      assertThat(campaign.run(dir, ALLOWED, 5).failed()).isEqualTo(1);
    }
    assertThat(campaign.run(dir, ALLOWED, 5).selected()).isZero();
    assertThat(campaign.summary().exhausted()).isEqualTo(1);
    assertThat(statusFor(day, FIRST)).isEqualTo("IMPORTED");

    assertThat(campaign.retryFailed(ALLOWED).reset()).isEqualTo(1);
    assertThat(campaign.run(dir, ALLOWED, 5).failed()).isEqualTo(1);
    assertThat(failedAttempts(day, ALLOWED)).isEqualTo(1);
    assertThat(statusFor(day, FIRST)).isEqualTo("IMPORTED");
  }

  @Test
  void aStaleFailureIsNotWrittenOverANewerOutcome() throws IOException {
    LocalDate day =
        calendar.tradingDaysBetween(LocalDate.of(2014, 3, 25), LocalDate.of(2014, 3, 25)).get(0);
    campaign.seed(day, day);
    campaign.run(dir, ALLOWED, 5); // no file: MISSING, which moves the row's generation
    String scope = NseBhavcopyCampaign.scopeHash(ALLOWED);
    long current =
        jdbc.sql(
                "select touch_seq from nse_bhavcopy_campaign_day where trading_date = :d and scope_sha256 = :s")
            .param("d", day)
            .param("s", scope)
            .query(Long.class)
            .single();

    assertThat(campaign.recordFailureIfCurrent(day, scope, current - 1, "stale")).isFalse();
    assertThat(failedAttempts(day, ALLOWED)).isZero();
    assertThat(campaign.recordFailureIfCurrent(day, scope, current, "current")).isTrue();
    assertThat(failedAttempts(day, ALLOWED)).isEqualTo(1);
  }

  @Test
  void anAllowlistWithAnUnknownIsinIsRefusedBeforeAnySessionIsTouched() throws IOException {
    LocalDate day =
        calendar.tradingDaysBetween(LocalDate.of(2014, 3, 26), LocalDate.of(2014, 3, 26)).get(0);
    campaign.seed(day, day);
    writeArchive(day);

    assertThatThrownBy(() -> campaign.run(dir, Set.of("INE000T00099"), 5))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(count("select count(*) from nse_bhavcopy_campaign_day")).isZero();
    assertThat(count("select count(*) from nse_bhavcopy_archive")).isZero();
  }

  @Test
  void missingDatesAreRevisitedRoundRobinSoALongMissingPrefixCannotStarveLaterDates()
      throws IOException {
    LocalDate from = LocalDate.of(2014, 3, 20);
    LocalDate to = LocalDate.of(2014, 3, 31);
    List<LocalDate> days = calendar.tradingDaysBetween(from, to);
    assertThat(days.size()).isGreaterThanOrEqualTo(6);
    campaign.seed(from, to);

    campaign.run(dir, ALLOWED, 2);
    campaign.run(dir, ALLOWED, 2);
    campaign.run(dir, ALLOWED, 2);
    assertThat(count("select count(*) from nse_bhavcopy_campaign_day where touch_seq > 0"))
        .isEqualTo(6L);
    assertThat(count("select count(*) from nse_bhavcopy_campaign_day where touch_seq = 0"))
        .isEqualTo(days.size() - 6L);
  }

  @Test
  void aRegisteredHashIsEnforcedOnTheCampaignPathAndAMismatchImportsNothing() throws IOException {
    LocalDate day =
        calendar.tradingDaysBetween(LocalDate.of(2014, 3, 20), LocalDate.of(2014, 3, 20)).get(0);
    campaign.seed(day, day);
    writeArchive(day);
    String real = actualHash(day);
    String wrong = otherHash(real);

    Registration first = campaign.registerExpectedHash(day, wrong, "founder-note");
    assertThat(first.newlyRegistered()).isTrue();
    assertThat(first.verification()).isEqualTo(Verification.REGISTERED_NOT_IMPORTED);
    assertThat(campaign.registerExpectedHash(day, wrong, "founder-note").newlyRegistered())
        .isFalse();
    assertThatThrownBy(() -> campaign.registerExpectedHash(day, real, "other-note"))
        .isInstanceOf(IllegalArgumentException.class);

    RunReport report = campaign.run(dir, ALLOWED, 5);
    assertThat(report.failed()).isEqualTo(1);
    assertThat(status(day)).isEqualTo("FAILED");
    assertThat(count("select count(*) from nse_bhavcopy_archive")).isZero();
    assertThat(count("select count(*) from candle where source = 'NSE_BHAVCOPY_RAW'")).isZero();
  }

  @Test
  void theDirectImporterAlsoRefusesAFileThatDiffersFromTheRegisteredHash() throws IOException {
    LocalDate day =
        calendar.tradingDaysBetween(LocalDate.of(2014, 3, 27), LocalDate.of(2014, 3, 27)).get(0);
    writeArchive(day);
    String real = actualHash(day);
    campaign.registerExpectedHash(day, otherHash(real), "founder-note");

    Source source = new Source(dir.resolve(NseBhavcopyCampaign.fileName(day)), day, null);
    assertThatThrownBy(() -> importer.importFiles(List.of(source), ALLOWED))
        .isInstanceOf(NseBhavcopyException.class);
    assertThat(count("select count(*) from nse_bhavcopy_archive")).isZero();
  }

  @Test
  void aMatchingHashRegisteredBeforeImportIsStoredAndVerified() throws IOException {
    LocalDate day =
        calendar.tradingDaysBetween(LocalDate.of(2014, 3, 28), LocalDate.of(2014, 3, 28)).get(0);
    campaign.seed(day, day);
    writeArchive(day);
    String real = actualHash(day);
    campaign.registerExpectedHash(day, real, "founder-note");

    campaign.run(dir, ALLOWED, 5);
    assertThat(status(day)).isEqualTo("IMPORTED");
    assertThat(
            jdbc.sql("select file_sha256 from nse_bhavcopy_campaign_day where trading_date = :d")
                .param("d", day)
                .query(String.class)
                .single())
        .isEqualTo(real);
    assertThat(campaign.verificationOf(day)).isEqualTo(Verification.VERIFIED);
  }

  @Test
  void aFileWithoutARegisteredHashIsImportedAndMarkedUnverified() throws IOException {
    LocalDate day =
        calendar.tradingDaysBetween(LocalDate.of(2014, 3, 21), LocalDate.of(2014, 3, 21)).get(0);
    campaign.seed(day, day);
    writeArchive(day);

    campaign.run(dir, ALLOWED, 5);
    assertThat(status(day)).isEqualTo("IMPORTED");
    assertThat(campaign.verificationOf(day)).isEqualTo(Verification.UNVERIFIED);
  }

  @Test
  void aLateMatchingRegistrationVerifiesAnImportedFile() throws IOException {
    LocalDate day =
        calendar.tradingDaysBetween(LocalDate.of(2014, 3, 31), LocalDate.of(2014, 3, 31)).get(0);
    campaign.seed(day, day);
    writeArchive(day);
    campaign.run(dir, ALLOWED, 5);
    assertThat(campaign.verificationOf(day)).isEqualTo(Verification.UNVERIFIED);

    Registration late = campaign.registerExpectedHash(day, actualHash(day), "late-note");
    assertThat(late.newlyRegistered()).isTrue();
    assertThat(late.verification()).isEqualTo(Verification.VERIFIED);
    assertThat(status(day)).isEqualTo("IMPORTED");
  }

  @Test
  void aLateConflictingRegistrationIsFlaggedAsMismatchAndNothingIsOverwritten() throws IOException {
    LocalDate day =
        calendar.tradingDaysBetween(LocalDate.of(2014, 3, 19), LocalDate.of(2014, 3, 19)).get(0);
    campaign.seed(day, day);
    writeArchive(day);
    campaign.run(dir, ALLOWED, 5);
    String real = actualHash(day);

    Registration late = campaign.registerExpectedHash(day, otherHash(real), "late-note");
    assertThat(late.verification()).isEqualTo(Verification.MISMATCH);
    assertThat(campaign.verificationOf(day)).isEqualTo(Verification.MISMATCH);
    // The stored bars are not removed silently; the mismatch is what is reported.
    assertThat(count("select count(*) from nse_bhavcopy_archive")).isEqualTo(1);
    assertThatThrownBy(() -> campaign.registerExpectedHash(day, real, "other-note"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void concurrentRegistrationOfTheSameHashRegistersExactlyOnce() throws Exception {
    LocalDate day =
        calendar.tradingDaysBetween(LocalDate.of(2014, 3, 18), LocalDate.of(2014, 3, 18)).get(0);
    campaign.seed(day, day);
    String sha = "a".repeat(64);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      CountDownLatch start = new CountDownLatch(1);
      Callable<Registration> task =
          () -> {
            start.await();
            return campaign.registerExpectedHash(day, sha, "concurrent-note");
          };
      Future<Registration> a = pool.submit(task);
      Future<Registration> b = pool.submit(task);
      start.countDown();
      List<Registration> results =
          List.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS));
      assertThat(results.stream().filter(Registration::newlyRegistered).count()).isEqualTo(1);
      assertThat(count("select count(*) from nse_bhavcopy_expected_hash")).isEqualTo(1);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void theStatusSummaryCountsEachStatusAfterSeedingAndARun() throws IOException {
    List<LocalDate> days =
        calendar.tradingDaysBetween(LocalDate.of(2018, 1, 1), LocalDate.of(2018, 1, 5));
    campaign.seed(LocalDate.of(2018, 1, 1), LocalDate.of(2018, 1, 5));
    writeArchive(days.get(0));

    campaign.run(dir, ALLOWED, 1);
    var summary = campaign.summary();

    assertThat(summary.imported()).isEqualTo(1);
    assertThat(summary.pending()).isEqualTo(days.size() - 1);
    assertThat(summary.failed()).isZero();
    assertThat(summary.exhausted()).isZero();
  }

  /**
   * An archive with EQ rows only for the given ISINs; an unrelated row keeps dataRows above zero.
   */
  private void writeArchiveWithOnly(LocalDate day, Set<String> present) throws IOException {
    String date = BHAV_DATE.format(day).toUpperCase(Locale.ROOT);
    List<String> lines = new ArrayList<>();
    lines.add(NseBhavcopyParser.HEADER);
    for (int i = 0; i < ISINS.length; i++) {
      if (!present.contains(ISINS[i])) {
        continue;
      }
      int open = 100 + i;
      lines.add(
          String.join(
              ",",
              SYMBOLS[i],
              "EQ",
              open + ".00",
              (open + 5) + ".00",
              (open - 1) + ".00",
              (open + 2) + ".50",
              (open + 2) + ".50",
              (open + 2) + ".50",
              "1000",
              "5000",
              date,
              "10",
              ISINS[i],
              ""));
    }
    lines.add(
        String.join(
            ",",
            "UNRELATED",
            "EQ",
            "10.00",
            "11.00",
            "9.00",
            "10.50",
            "10.50",
            "10.50",
            "1000",
            "5000",
            date,
            "10",
            "INE000T00099",
            ""));
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream out = new ZipOutputStream(bytes)) {
      out.putNextEntry(new ZipEntry("synthetic.csv"));
      out.write((String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
      out.closeEntry();
    }
    Files.write(dir.resolve(NseBhavcopyCampaign.fileName(day)), bytes.toByteArray());
  }

  @Test
  void mixedAndAllAbsentScopesImportAndReportAbsencesSeparately() throws IOException {
    List<LocalDate> days =
        calendar.tradingDaysBetween(LocalDate.of(2018, 1, 1), LocalDate.of(2018, 1, 5));
    campaign.seed(LocalDate.of(2018, 1, 1), LocalDate.of(2018, 1, 5));
    LocalDate mixed = days.get(0);
    LocalDate allAbsent = days.get(1);
    // Mixed: the first two allowlisted ISINs trade; the third has no EQ row that day.
    writeArchiveWithOnly(mixed, Set.of(ISINS[0], ISINS[1]));
    // All-absent: the file has data rows, but none for any allowlisted ISIN.
    writeArchiveWithOnly(allAbsent, Set.of());

    campaign.run(dir, ALLOWED, 50);

    // Processing succeeded for both scope-days; absence does not change that status.
    assertThat(status(mixed)).isEqualTo("IMPORTED");
    assertThat(status(allAbsent)).isEqualTo("IMPORTED");
    assertThat(count("select count(*) from candle where source = 'NSE_BHAVCOPY_RAW'"))
        .isEqualTo(2L);

    // Absences are reported separately: one for the mixed day, three for the all-absent day.
    var summary = campaign.summary();
    assertThat(summary.noEqObservations()).isEqualTo(4);
    assertThat(summary.imported()).isEqualTo(2);
    assertThat(summary.failed()).isZero();

    // Retrieval for the scope: each absence joined to its archive date and the scope's day rows.
    List<String> absent =
        jdbc.sql(
                """
                select to_char(d.trading_date, 'YYYY-MM-DD') || '|' || x.isin
                from nse_bhavcopy_absence x
                join nse_bhavcopy_archive a on a.id = x.archive_id
                join nse_bhavcopy_campaign_day d
                  on d.trading_date = a.trading_date and d.scope_sha256 = :scope
                where x.isin in (:isins)
                order by 1
                """)
            .param("scope", NseBhavcopyCampaign.scopeHash(ALLOWED))
            .param("isins", List.of(ISINS))
            .query(String.class)
            .list();
    assertThat(absent)
        .containsExactlyInAnyOrder(
            mixed + "|" + ISINS[2],
            allAbsent + "|" + ISINS[0],
            allAbsent + "|" + ISINS[1],
            allAbsent + "|" + ISINS[2]);
  }
}
