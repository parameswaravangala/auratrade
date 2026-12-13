package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.NseBhavcopyCampaign.RunReport;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
 * archives only. Covers seeding, missing files, resume after a restart, failure with bounded retry,
 * batch bounds and the same-date lock.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class NseBhavcopyCampaignIT extends PostgresIntegrationTest {

  private static final String[] ISINS = {"INE000T00031", "INE000T00032", "INE000T00033"};
  private static final String[] SYMBOLS = {"CMPA", "CMPB", "CMPC"};
  private static final Set<String> ALLOWED = Set.of(ISINS);
  private static final DateTimeFormatter BHAV_DATE =
      DateTimeFormatter.ofPattern("dd-MMM-uuuu", Locale.ENGLISH);

  @Autowired JdbcClient jdbc;
  @Autowired PlatformTransactionManager transactions;
  @Autowired NseBhavcopyCampaign campaign;
  @Autowired TradingCalendar calendar;

  @TempDir Path dir;

  private ExecutorService worker;

  @BeforeEach
  void setUp() {
    jdbc.sql(
            """
            truncate nse_bhavcopy_campaign_day, nse_bhavcopy_import_selection, nse_bhavcopy_archive,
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

  private String status(LocalDate day) {
    return jdbc.sql("select status from nse_bhavcopy_campaign_day where trading_date = :d")
        .param("d", day)
        .query(String.class)
        .single();
  }

  private long count(String sql) {
    return jdbc.sql(sql).query(Long.class).single();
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

    // Restart: the imported date is not selected again; the missing ones are picked up once
    // present.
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

    for (int run = 1; run <= NseBhavcopyCampaign.MAX_ATTEMPTS; run++) {
      RunReport report = campaign.run(dir, ALLOWED, 1);
      assertThat(report.failed()).isEqualTo(1);
      assertThat(status(broken)).isEqualTo("FAILED");
    }
    assertThat(
            jdbc.sql(
                    "select failed_attempts from nse_bhavcopy_campaign_day where trading_date = :d")
                .param("d", broken)
                .query(Integer.class)
                .single())
        .isEqualTo(NseBhavcopyCampaign.MAX_ATTEMPTS);
    assertThat(
            jdbc.sql("select last_error from nse_bhavcopy_campaign_day where trading_date = :d")
                .param("d", broken)
                .query(String.class)
                .single())
        .isNotBlank();
    assertThat(
            count(
                "select count(*) from nse_bhavcopy_archive where trading_date = '" + broken + "'"))
        .isZero();

    // After the limit the broken date is no longer selected, so it cannot loop forever.
    RunReport afterLimit = campaign.run(dir, ALLOWED, 1);
    assertThat(afterLimit.selected()).isEqualTo(1);
    assertThat(status(broken)).isEqualTo("FAILED");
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
    List<LocalDate> days =
        calendar.tradingDaysBetween(LocalDate.of(2017, 10, 16), LocalDate.of(2017, 10, 16));
    LocalDate day = days.get(0);
    campaign.seed(day, day);
    writeArchive(day);

    TransactionTemplate holder = new TransactionTemplate(transactions);
    RunReport report =
        holder.execute(status -> {
          Boolean held =
              jdbc.sql("select pg_try_advisory_xact_lock(hashtextextended(:key, 0))")
                  .param("key", "nse-bhavcopy-campaign:" + day)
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
}
