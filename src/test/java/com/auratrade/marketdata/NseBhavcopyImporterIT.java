package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.NseBhavcopyImporter.FileResult;
import com.auratrade.marketdata.NseBhavcopyImporter.Source;
import com.auratrade.marketdata.NseBhavcopyParser.NseBhavcopyException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class NseBhavcopyImporterIT extends PostgresIntegrationTest {

  /** 2014-03-22 is a SPECIAL live session in the verified calendar (Saturday). */
  private static final LocalDate SPECIAL_DAY = LocalDate.of(2014, 3, 22);

  private static final String ISIN_A = "INE000T00011";
  private static final String ISIN_B = "INE000T00012";
  private static final String ISIN_C = "INE000T00013";
  private static final String ISIN_D = "INE000T00014";
  private static final String DATE_TEXT = "22-MAR-2014";
  private static final String HEADER = NseBhavcopyParser.HEADER;
  private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

  @Autowired JdbcClient jdbc;
  @Autowired PlatformTransactionManager transactions;
  @Autowired TradingCalendar calendar;
  @Autowired CandleRepository candles;

  @TempDir Path dir;

  private final Clock clock = Clock.fixed(Instant.parse("2026-12-13T00:00:00Z"), ZoneOffset.UTC);

  @BeforeEach
  void setUp() {
    jdbc.sql(
            """
            truncate historical_identity_extraction, historical_identity_observation, nse_bhavcopy_absence, nse_bhavcopy_import_selection, nse_bhavcopy_archive, candle_quality, candle,
                     instrument_provider_key, instrument restart identity cascade
            """)
        .update();
    insertInstrument(ISIN_A, "SYNTHA");
    insertInstrument(ISIN_B, "SYNTHB");
    insertInstrument(ISIN_C, "SYNTHC");
    insertInstrument(ISIN_D, "SYNTHD");
  }

  private void insertInstrument(String isin, String symbol) {
    jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', 'SYNTHETIC', :isin, 0.05, 1,
                    '2014-01-01', '2026-12-13')
            """)
        .param("symbol", symbol)
        .param("isin", isin)
        .update();
  }

  private static String line(
      String symbol,
      String open,
      String high,
      String low,
      String close,
      String volume,
      String isin) {
    return String.join(
        ",", symbol, "EQ", open, high, low, close, close, close, volume, "1000", DATE_TEXT, "10",
        isin, "");
  }

  private static byte[] zip(String... rows) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream out = new ZipOutputStream(bytes)) {
      out.putNextEntry(new ZipEntry("synthetic.csv"));
      out.write((HEADER + "\n" + String.join("\n", rows) + "\n").getBytes(StandardCharsets.UTF_8));
      out.closeEntry();
    }
    return bytes.toByteArray();
  }

  private Path write(String name, byte[] bytes) throws IOException {
    Path path = dir.resolve(name);
    Files.write(path, bytes);
    return path;
  }

  private Source source(String name, byte[] bytes, LocalDate date) throws IOException {
    return new Source(write(name, bytes), date, NseBhavcopyImporter.sha256Hex(bytes));
  }

  private NseBhavcopyImporter importer() {
    return new NseBhavcopyImporter(jdbc, transactions, calendar, clock);
  }

  private long nseRows() {
    return jdbc.sql("select count(*) from candle where source = 'NSE_BHAVCOPY_RAW'")
        .query(Long.class)
        .single();
  }

  private long selections() {
    return jdbc.sql("select count(*) from nse_bhavcopy_import_selection")
        .query(Long.class)
        .single();
  }

  private long manifests() {
    return jdbc.sql("select count(*) from nse_bhavcopy_archive").query(Long.class).single();
  }

  private void insertNseBar(String isin, String close) {
    long id =
        jdbc.sql("select id from instrument where isin = :isin")
            .param("isin", isin)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                                volume, ingested_at)
            values (:id, 'DAY', 'NSE_BHAVCOPY_RAW', :ts, 99, 110, 98, :close, 1, now())
            """)
        .param("id", id)
        .param("ts", Timestamp.from(SPECIAL_DAY.atStartOfDay(IST).toInstant()))
        .param("close", new BigDecimal(close))
        .update();
  }

  private byte[] twoRowFile() throws IOException {
    return zip(
        line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A),
        line("SYNTHB", "50", "52", "49", "51", "7000", ISIN_B));
  }

  @Test
  void importRecordsManifestAndReplayIsANoOp() throws IOException {
    Source source = source("day.zip", twoRowFile(), SPECIAL_DAY);
    List<FileResult> first = importer().importFiles(List.of(source), Set.of(ISIN_A, ISIN_B));
    assertThat(first.get(0).outcome()).isEqualTo("IMPORTED");
    assertThat(first.get(0).inserted()).isEqualTo(2);
    assertThat(nseRows()).isEqualTo(2);
    assertThat(manifests()).isEqualTo(1);

    List<FileResult> replay = importer().importFiles(List.of(source), Set.of(ISIN_A, ISIN_B));
    assertThat(replay.get(0).outcome()).isEqualTo("REPLAYED");
    assertThat(nseRows()).isEqualTo(2);
    assertThat(manifests()).isEqualTo(1);
  }

  @Test
  void refusesDifferentFileForSameTradingDate_andWritesNothing() throws IOException {
    importer()
        .importFiles(List.of(source("a.zip", twoRowFile(), SPECIAL_DAY)), Set.of(ISIN_A, ISIN_B));

    byte[] other =
        zip(
            line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A),
            line("SYNTHB", "50", "52", "49", "51", "7001", ISIN_B));
    assertThatThrownBy(() ->
            importer()
                .importFiles(List.of(source("b.zip", other, SPECIAL_DAY)), Set.of(ISIN_A, ISIN_B)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("different file");
    assertThat(nseRows()).isEqualTo(2);
    assertThat(manifests()).isEqualTo(1);
  }

  @Test
  void refusesWhenHashDoesNotMatch() throws IOException {
    Path path = write("day.zip", twoRowFile());
    List<Source> sources = List.of(new Source(path, SPECIAL_DAY, "0".repeat(64)));
    assertThatThrownBy(() -> importer().importFiles(sources, Set.of(ISIN_A, ISIN_B)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("SHA256");
    assertThat(nseRows()).isZero();
    assertThat(manifests()).isZero();
  }

  @Test
  void conflictingExistingBarRollsBackWholeFile_andWritesNoManifest() throws IOException {
    insertNseBar(ISIN_A, "100");
    Source source = source("day.zip", twoRowFile(), SPECIAL_DAY);
    assertThatThrownBy(() -> importer().importFiles(List.of(source), Set.of(ISIN_A, ISIN_B)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("differs");
    assertThat(nseRows()).isEqualTo(1);
    assertThat(manifests()).isZero();
    BigDecimal close =
        jdbc.sql("select close from candle where source = 'NSE_BHAVCOPY_RAW'")
            .query(BigDecimal.class)
            .single();
    assertThat(close).isEqualByComparingTo("100");
  }

  @Test
  void dryRunValidatesAndReportsButWritesNothing() throws IOException {
    Source source = source("day.zip", twoRowFile(), SPECIAL_DAY);
    List<FileResult> plan = importer().planFiles(List.of(source), Set.of(ISIN_A, ISIN_B));
    assertThat(plan.get(0).outcome()).isEqualTo("PLAN_IMPORT");
    assertThat(plan.get(0).inserted()).isEqualTo(2);
    assertThat(nseRows()).isZero();
    assertThat(manifests()).isZero();
  }

  @Test
  void refusesClosedDayBeforeReadingAnything() throws IOException {
    LocalDate sunday = LocalDate.of(2014, 3, 23);
    Path missing = dir.resolve("never-read.zip");
    List<Source> sources = List.of(new Source(missing, sunday, "0".repeat(64)));
    assertThatThrownBy(() -> importer().importFiles(sources, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("not a trading day");
  }

  @Test
  void refusesDateOutsideDevelopmentWindow() throws IOException {
    LocalDate outside = LocalDate.of(2020, 1, 6);
    List<Source> sources = List.of(new Source(dir.resolve("x.zip"), outside, "0".repeat(64)));
    assertThatThrownBy(() -> importer().importFiles(sources, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("development window");
  }

  @Test
  void leavesUpstoxRowsUntouched() throws IOException {
    long id =
        jdbc.sql("select id from instrument where isin = :isin")
            .param("isin", ISIN_A)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                                volume, ingested_at)
            values (:id, 'DAY', 'UPSTOX', :ts, 10, 12, 9, 11, 5, now())
            """)
        .param("id", id)
        .param("ts", Timestamp.from(SPECIAL_DAY.atStartOfDay(IST).toInstant()))
        .update();

    Source source =
        source(
            "day.zip", zip(line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A)), SPECIAL_DAY);
    importer().importFiles(List.of(source), Set.of(ISIN_A));

    BigDecimal upstoxClose =
        jdbc.sql("select close from candle where source = 'UPSTOX'")
            .query(BigDecimal.class)
            .single();
    assertThat(upstoxClose).isEqualByComparingTo("11");
    assertThat(nseRows()).isEqualTo(1);
  }

  @Test
  void sameArchiveCanLinkMoreInstrumentsLaterWithoutChangingTheFirstLinks() throws IOException {
    byte[] file =
        zip(
            line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A),
            line("SYNTHB", "50", "52", "49", "51", "7000", ISIN_B),
            line("SYNTHC", "20", "22", "19", "21", "900", ISIN_C),
            line("SYNTHD", "30", "33", "29", "32", "1200", ISIN_D));
    Source source = source("day.zip", file, SPECIAL_DAY);

    List<FileResult> first = importer().importFiles(List.of(source), Set.of(ISIN_A, ISIN_B));
    assertThat(first.get(0).outcome()).isEqualTo("IMPORTED");
    assertThat(selections()).isEqualTo(2);

    List<FileResult> extended =
        importer().importFiles(List.of(source), Set.of(ISIN_A, ISIN_B, ISIN_C, ISIN_D));
    assertThat(extended.get(0).outcome()).isEqualTo("EXTENDED");
    assertThat(extended.get(0).inserted()).isEqualTo(2);
    assertThat(extended.get(0).alreadyPresent()).isEqualTo(2);
    assertThat(selections()).isEqualTo(4);
    assertThat(manifests()).isEqualTo(1);
    assertThat(nseRows()).isEqualTo(4);
  }

  @Test
  void replayRefusesWhenALinkedBarHasChanged() throws IOException {
    Source source = source("day.zip", twoRowFile(), SPECIAL_DAY);
    importer().importFiles(List.of(source), Set.of(ISIN_A, ISIN_B));
    jdbc.sql(
            "update candle set close = 103 where source = 'NSE_BHAVCOPY_RAW' and instrument_id = (select id from instrument where isin = :isin)")
        .param("isin", ISIN_A)
        .update();

    assertThatThrownBy(() -> importer().importFiles(List.of(source), Set.of(ISIN_A, ISIN_B)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("missing or changed");
  }

  @Test
  void existingReadersStayOnTheirOwnSourceAndSeeNoRawNseRows() throws IOException {
    Source source =
        source(
            "day.zip", zip(line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A)), SPECIAL_DAY);
    importer().importFiles(List.of(source), Set.of(ISIN_A));

    long id =
        jdbc.sql("select id from instrument where isin = :isin")
            .param("isin", ISIN_A)
            .query(Long.class)
            .single();
    CandleRepository repository = candles;
    assertThat(repository.find(id, Interval.DAY, "UPSTOX", SPECIAL_DAY, SPECIAL_DAY)).isEmpty();
    assertThat(
            repository.find(id, Interval.DAY, NseBhavcopyParser.SOURCE, SPECIAL_DAY, SPECIAL_DAY))
        .hasSize(1);
  }

  private long absences() {
    return jdbc.sql("select count(*) from nse_bhavcopy_absence").query(Long.class).single();
  }

  @Test
  void mixedFileRecordsAbsentIsinsAndImportsThePresentOnes() throws IOException {
    // ISIN_B has no EQ row in this file: an observation of absence, not an error.
    Source source =
        source(
            "mixed.zip",
            zip(line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A)),
            SPECIAL_DAY);
    FileResult result = importer().importFiles(List.of(source), Set.of(ISIN_A, ISIN_B)).get(0);

    assertThat(result.outcome()).isEqualTo("IMPORTED");
    assertThat(result.inserted()).isEqualTo(1);
    assertThat(result.noEqObservations()).isEqualTo(1);
    assertThat(jdbc.sql("select isin from nse_bhavcopy_absence").query(String.class).list())
        .containsExactly(ISIN_B);
  }

  @Test
  void allAbsentFileSucceedsOnlyWithRecordedAbsences() throws IOException {
    // The file has data rows, but none for the allowlisted ISINs: every one is recorded absent.
    Source source =
        source(
            "other.zip",
            zip(line("SYNTHX", "100", "105", "99", "104", "5000", "INE000T00099")),
            SPECIAL_DAY);
    FileResult result = importer().importFiles(List.of(source), Set.of(ISIN_A, ISIN_B)).get(0);

    assertThat(result.dataRows()).isEqualTo(1);
    assertThat(result.inserted()).isZero();
    assertThat(result.noEqObservations()).isEqualTo(2);
    assertThat(absences()).isEqualTo(2);
  }

  @Test
  void replayDoesNotDuplicateAbsences() throws IOException {
    Source source =
        source(
            "replay.zip",
            zip(line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A)),
            SPECIAL_DAY);
    importer().importFiles(List.of(source), Set.of(ISIN_A, ISIN_B));
    FileResult replay = importer().importFiles(List.of(source), Set.of(ISIN_A, ISIN_B)).get(0);

    assertThat(replay.outcome()).isEqualTo("REPLAYED");
    assertThat(replay.noEqObservations()).isEqualTo(1);
    assertThat(absences()).isEqualTo(1);
  }

  @Test
  void dryRunRecordsNoAbsences() throws IOException {
    Source source =
        source(
            "dry.zip", zip(line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A)), SPECIAL_DAY);
    FileResult plan = importer().planFiles(List.of(source), Set.of(ISIN_A, ISIN_B)).get(0);

    assertThat(plan.outcome()).startsWith("PLAN_");
    assertThat(plan.noEqObservations()).isEqualTo(1);
    assertThat(absences()).isZero();
  }

  private static final String ISIN_BE = "INE000T00015";
  private static final String ISIN_HIST = "INE000T00016";
  private static final String ISIN_GS = "INE000T00017";

  private void insertWithSeries(String isin, String symbol, String series) {
    jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', :series, :symbol, :series, :series, 'SYNTHETIC', :isin, 0.05, 1,
                    '2014-01-01', '2026-12-13')
            """)
        .param("series", series)
        .param("symbol", symbol)
        .param("isin", isin)
        .update();
  }

  @Test
  void aCurrentBeIdentityIsImportedFromItsArchiveEqRows() throws IOException {
    // OM-27 G1: the master lists this ISIN as BE today; it traded as EQ in the archive.
    insertWithSeries(ISIN_BE, "SYNTHBE", "BE");
    Source source =
        source(
            "be.zip",
            zip(line("SYNTHBE", "100", "105", "99", "104", "5000", ISIN_BE)),
            SPECIAL_DAY);

    FileResult result = importer().importFiles(List.of(source), Set.of(ISIN_BE)).get(0);

    assertThat(result.outcome()).isEqualTo("IMPORTED");
    assertThat(result.inserted()).isEqualTo(1);
  }

  @Test
  void aHistoricalOnlyIdentityIsImportedFromItsArchiveEqRows() throws IOException {
    jdbc.sql(
            """
            insert into instrument (exchange, isin, identity_scope)
            values ('NSE', :isin, 'HISTORICAL_ONLY')
            """)
        .param("isin", ISIN_HIST)
        .update();
    Source source =
        source(
            "hist.zip",
            zip(line("SYNTHH", "100", "105", "99", "104", "5000", ISIN_HIST)),
            SPECIAL_DAY);

    FileResult result = importer().importFiles(List.of(source), Set.of(ISIN_HIST)).get(0);

    assertThat(result.outcome()).isEqualTo("IMPORTED");
    assertThat(result.inserted()).isEqualTo(1);
  }

  @Test
  void aNonEquityIdentityIsRefusedBeforeReadingTheFile() throws IOException {
    // A government-security series is not an equity identity and must not be allowlisted.
    insertWithSeries(ISIN_GS, "SYNTHGS", "GS");
    Source source =
        source(
            "gs.zip",
            zip(line("SYNTHGS", "100", "105", "99", "104", "5000", ISIN_GS)),
            SPECIAL_DAY);

    assertThatThrownBy(() -> importer().importFiles(List.of(source), Set.of(ISIN_GS)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("equity or historical");
  }

  private long observations() {
    return jdbc.sql("select count(*) from historical_identity_observation")
        .query(Long.class)
        .single();
  }

  @Test
  void evidenceKeepsEverySeriesAndClassifiesAbsences() throws IOException {
    // ISIN_A: EQ row. ISIN_B: only a BE row, so NO_EQ_OBSERVATION with a non-EQ observation.
    // ISIN_C: no row at all, so NO_EQ_OBSERVATION and NO_ROW.
    byte[] bytes =
        zip(
            line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A),
            String.join(
                ",", "SYNTHB", "BE", "50", "52", "49", "51", "51", "51", "7000", "1000", DATE_TEXT,
                "10", ISIN_B, ""));
    Source source = source("evidence.zip", bytes, SPECIAL_DAY);

    importer().importFiles(List.of(source), Set.of(ISIN_A, ISIN_B, ISIN_C));

    assertThat(
            jdbc.sql("select isin || ':' || series from historical_identity_observation order by 1")
                .query(String.class)
                .list())
        .containsExactly(ISIN_A + ":EQ", ISIN_B + ":BE");
    assertThat(
            jdbc.sql(
                    "select isin || ':' || classification from nse_absence_classification order by 1")
                .query(String.class)
                .list())
        .containsExactly(ISIN_B + ":NON_EQ_OBSERVED", ISIN_C + ":NO_ROW");
  }

  @Test
  void replayAddsNoObservations() throws IOException {
    byte[] bytes =
        zip(
            line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A),
            String.join(
                ",", "SYNTHB", "BE", "50", "52", "49", "51", "51", "51", "7000", "1000", DATE_TEXT,
                "10", ISIN_B, ""));
    Source source = source("replay-evidence.zip", bytes, SPECIAL_DAY);
    importer().importFiles(List.of(source), Set.of(ISIN_A, ISIN_B));
    long before = observations();

    List<FileResult> replay = importer().importFiles(List.of(source), Set.of(ISIN_A, ISIN_B));

    assertThat(replay.get(0).outcome()).isEqualTo("REPLAYED");
    assertThat(observations()).isEqualTo(before);
  }

  private static String beRow(String isin) {
    return String.join(
        ",", "SYNTHB", "BE", "50", "52", "49", "51", "51", "51", "7000", "1000", DATE_TEXT, "10",
        isin, "");
  }

  private long count(String sql) {
    return jdbc.sql(sql).query(Long.class).single();
  }

  /**
   * An archive row for {@code bytes} with stored evidence written directly, as a prior import
   * would.
   */
  private long archiveRow(byte[] bytes) {
    jdbc.sql(
            """
            insert into nse_bhavcopy_archive (trading_date, file_name, file_sha256, file_bytes,
                                              data_rows, first_ingested_at)
            values (:day, 'stored.csv.zip', :sha, :bytes, 1, now())
            """)
        .param("day", SPECIAL_DAY)
        .param("sha", NseBhavcopyImporter.sha256Hex(bytes))
        .param("bytes", bytes.length)
        .update();
    return jdbc.sql("select id from nse_bhavcopy_archive where file_name = 'stored.csv.zip'")
        .query(Long.class)
        .single();
  }

  @Test
  void aDryRunWritesNoEvidenceAndNoMarker() throws IOException {
    Source source =
        source(
            "dry.zip", zip(line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A)), SPECIAL_DAY);

    importer().planFiles(List.of(source), Set.of(ISIN_A, ISIN_B));

    assertThat(count("select count(*) from historical_identity_observation")).isZero();
    assertThat(count("select count(*) from historical_identity_extraction")).isZero();
    assertThat(count("select count(*) from nse_bhavcopy_archive")).isZero();
  }

  @Test
  void anEqAndABeRowOnTheSameDateAreBothObservedAndOnlyTheEqIsImported() throws IOException {
    Source source =
        source(
            "eq-and-be.zip",
            zip(line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A), beRow(ISIN_A)),
            SPECIAL_DAY);

    importer().importFiles(List.of(source), Set.of(ISIN_A));

    assertThat(
            jdbc.sql(
                    "select series from historical_identity_observation where isin = :isin order by series")
                .param("isin", ISIN_A)
                .query(String.class)
                .list())
        .containsExactly("BE", "EQ");
    assertThat(count("select count(*) from candle where bar_interval = 'DAY'")).isEqualTo(1L);
  }

  @Test
  void aReplayWithAnExtraStoredObservationIsRefused() throws IOException {
    byte[] bytes = zip(line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A));
    Source source = source("extra.zip", bytes, SPECIAL_DAY);
    importer().importFiles(List.of(source), Set.of(ISIN_A));
    jdbc.sql(
            """
            insert into historical_identity_observation (archive_id, instrument_id, isin, series,
                                                         symbol, row_count)
            select o.archive_id, o.instrument_id, o.isin, 'EQ', 'SYNEXTRA', 1
              from historical_identity_observation o
            """)
        .update();

    assertThatThrownBy(() -> importer().importFiles(List.of(source), Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("differs from the file");
  }

  @Test
  void aStoredObservationWithAWrongRowCountIsRefused() throws IOException {
    byte[] bytes = zip(line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A));
    Source source = source("count.zip", bytes, SPECIAL_DAY);
    long archive = archiveRow(bytes);
    long instrument =
        jdbc.sql("select id from instrument where isin = :isin")
            .param("isin", ISIN_A)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into historical_identity_observation (archive_id, instrument_id, isin, series,
                                                         symbol, row_count)
            values (:archive, :id, :isin, 'EQ', 'SYNTHA', 2)
            """)
        .param("archive", archive)
        .param("id", instrument)
        .param("isin", ISIN_A)
        .update();

    assertThatThrownBy(() -> importer().importFiles(List.of(source), Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("differs from the file");
  }

  @Test
  void classificationNamesAnUnextractedAbsenceUnknownAndAContradictionMismatch()
      throws IOException {
    byte[] bytes = zip(line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A));
    long archive = archiveRow(bytes);
    jdbc.sql(
            """
            insert into nse_bhavcopy_absence (archive_id, isin, reason, recorded_at)
            values (:archive, :isin, 'NO_EQ_OBSERVATION', now())
            """)
        .param("archive", archive)
        .param("isin", ISIN_B)
        .update();
    jdbc.sql(
            """
            insert into nse_bhavcopy_absence (archive_id, isin, reason, recorded_at)
            values (:archive, :isin, 'NO_EQ_OBSERVATION', now())
            """)
        .param("archive", archive)
        .param("isin", ISIN_A)
        .update();
    long instrument =
        jdbc.sql("select id from instrument where isin = :isin")
            .param("isin", ISIN_A)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into historical_identity_observation (archive_id, instrument_id, isin, series,
                                                         symbol, row_count)
            values (:archive, :id, :isin, 'EQ', 'SYNTHA', 1)
            """)
        .param("archive", archive)
        .param("id", instrument)
        .param("isin", ISIN_A)
        .update();

    assertThat(
            jdbc.sql(
                    "select isin || ':' || classification from nse_absence_classification order by 1")
                .query(String.class)
                .list())
        .containsExactly(ISIN_A + ":MISMATCH_EQ_EVIDENCE", ISIN_B + ":UNKNOWN");
  }
}
