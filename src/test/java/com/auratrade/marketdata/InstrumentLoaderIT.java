package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The provider-neutral loader against a real Postgres, fed by an in-memory feed of made-up
 * instruments (never real exchange data).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class InstrumentLoaderIT extends PostgresIntegrationTest {

  private static final InstrumentLoader.Rules RULES = new InstrumentLoader.Rules("NSE", 2, 0.10, 3);

  @Autowired InstrumentRepository repository;
  @Autowired JdbcClient jdbc;
  @Autowired PlatformTransactionManager transactions;

  @BeforeEach
  void clean() {
    jdbc.sql("delete from index_constituent").update();
    jdbc.sql(
            "truncate paper_review, paper_equity, paper_signal_snapshot, paper_trade, paper_position, paper_order, paper_account_settings, paper_account_event, paper_account,"
                + " candle_quality, historical_identity_extraction, historical_identity_observation, nse_bhavcopy_absence, nse_bhavcopy_import_selection, nse_bhavcopy_archive, candle, backfill_item, backfill_request, autonomy_switch_event, paper_account_autonomy, watchlist_item, watchlist, instrument_alias,"
                + " instrument_provider_key, instrument"
                + " restart identity cascade")
        .update();
  }

  /** A valid made-up ISIN for a number, so each test share has its own identity. */
  static String isin(int n) {
    String first11 = "INE%06dA01".formatted(n).substring(0, 11);
    return first11 + Isin.checkDigit(first11);
  }

  static Instrument share(int n, String symbol, String name) {
    return new Instrument(
        "NSE",
        Instrument.SEGMENT_EQ,
        symbol,
        "EQ",
        name,
        isin(n),
        (long) n,
        new BigDecimal("0.05"),
        1,
        "TEST|" + isin(n));
  }

  static Instrument index(String symbol) {
    return new Instrument(
        "NSE",
        Instrument.SEGMENT_INDEX,
        symbol,
        "INDEX",
        symbol,
        null,
        null,
        BigDecimal.ZERO,
        0,
        "TEST|" + symbol);
  }

  /** A loader that reads {@code rows} at noon UTC on {@code date} (17:30 IST, the same date). */
  private InstrumentLoader loader(String date, List<Instrument> rows) {
    InstrumentFeed feed =
        new InstrumentFeed() {
          @Override
          public String provider() {
            return "TEST";
          }

          @Override
          public List<Instrument> fetch() {
            return rows;
          }
        };
    return new InstrumentLoader(
        feed,
        repository,
        new TransactionTemplate(transactions),
        Clock.fixed(Instant.parse(date + "T12:00:00Z"), ZoneOffset.UTC),
        RULES);
  }

  private String symbolOf(String isin) {
    return jdbc.sql("select trading_symbol from instrument where isin = :isin")
        .param("isin", isin)
        .query(String.class)
        .single();
  }

  private LocalDate seen(String column, String isin) {
    return jdbc.sql("select " + column + " from instrument where isin = :isin")
        .param("isin", isin)
        .query(LocalDate.class)
        .single();
  }

  private long count(String table) {
    return jdbc.sql("select count(*) from " + table).query(Long.class).single();
  }

  @Test
  void nifty500SnapshotPreservesLoadedAtInstantInTimestamptz() {
    Instant loadedAt = Instant.parse("2026-12-01T10:15:30Z");
    var constituent =
        new Nifty500ConstituentFeed.Constituent(
            "ALPHA", "Alpha Limited", isin(1), "Financial Services");
    URI source = URI.create(Nifty500ConstituentFeed.DEFAULT_URL);

    new TransactionTemplate(transactions)
        .executeWithoutResult(status ->
            repository.replaceNifty500Constituents(
                List.of(constituent), LocalDate.parse("2026-12-01"), loadedAt, source));

    OffsetDateTime persisted =
        jdbc.sql("select loaded_at from index_constituent where index_code = 'NIFTY500'")
            .query(OffsetDateTime.class)
            .single();
    assertThat(persisted.toInstant()).isEqualTo(loadedAt);
    assertThat(persisted.getOffset()).isEqualTo(ZoneOffset.UTC);
    assertThat(repository.nifty500CompanyAsOf(isin(1), loadedAt.minusSeconds(1))).isEmpty();
    assertThat(repository.nifty500CompanyAsOf(isin(1), loadedAt))
        .hasValue(
            new InstrumentRepository.Nifty500CompanyObservation(
                isin(1),
                "ALPHA",
                "Alpha Limited",
                "Financial Services",
                loadedAt,
                source.toString()));

    var replacement =
        new Nifty500ConstituentFeed.Constituent("BETA", "Beta Limited", isin(2), null);
    Instant replacementTime = loadedAt.plusSeconds(60);
    new TransactionTemplate(transactions)
        .executeWithoutResult(status ->
            repository.replaceNifty500Constituents(
                List.of(replacement), LocalDate.parse("2026-12-01"), replacementTime, source));
    assertThat(repository.nifty500CompanyAsOf(isin(1), replacementTime)).isEmpty();
    assertThat(repository.nifty500CompanyAsOf(isin(1), loadedAt)).isPresent();
  }

  @Test
  void displayedSharesFollowASplitAndIncludeIndicesButNothingElse() {
    loader(
            "2026-11-26",
            List.of(share(1, "ALPHA", "A"), share(2, "BETA", "B"), index("NIFTY"), index("OTHER")))
        .load();
    jdbc.sql("update instrument_provider_key set provider = 'UPSTOX'").update();
    // NSE's list still has ALPHA's ISIN from before its split; BETA is not a member
    var before =
        new Nifty500ConstituentFeed.Constituent("ALPHA", "A", isin(9), "Financial Services");
    new TransactionTemplate(transactions)
        .executeWithoutResult(status ->
            repository.replaceNifty500Constituents(
                List.of(before),
                LocalDate.parse("2026-11-26"),
                Instant.parse("2026-11-26T12:00:00Z"),
                URI.create(Nifty500ConstituentFeed.DEFAULT_URL)));

    assertThat(repository.nifty500UpstoxSubscriptions()).isEmpty();
    assertThat(repository.displayedUpstoxSubscriptions())
        .containsOnlyKeys("TEST|" + isin(1), "TEST|NIFTY");

    // NSE moves a displayed share to trade-to-trade: its price must keep coming
    jdbc.sql("update instrument set series = 'BE' where trading_symbol = 'ALPHA'").update();
    assertThat(repository.displayedUpstoxSubscriptions())
        .containsOnlyKeys("TEST|" + isin(1), "TEST|NIFTY");
  }

  @Test
  void firstLoadInsertsSecuritiesIndicesAndProviderKeys() {
    var result =
        loader("2026-11-26", List.of(share(1, "ALPHA", "Alpha"), index("TEST INDEX 50"))).load();

    assertThat(result.provider()).isEqualTo("TEST");
    assertThat(result.added()).isEqualTo(2);
    assertThat(count("instrument")).isEqualTo(2);
    assertThat(count("instrument_provider_key")).isEqualTo(2);
  }

  @Test
  void aSymbolChangeUpdatesTheSameInstrumentAndIsReported() {
    loader("2026-11-25", List.of(share(1, "OLDNAME", "Co"), share(2, "BETA", "Beta"))).load();

    var result =
        loader("2026-11-26", List.of(share(1, "NEWNAME", "Co"), share(2, "BETA", "Beta"))).load();

    assertThat(result.renamed()).containsExactly("OLDNAME -> NEWNAME (" + isin(1) + ")");
    assertThat(result.added()).isZero();
    assertThat(symbolOf(isin(1))).isEqualTo("NEWNAME");
    assertThat(seen("first_seen_on", isin(1))).isEqualTo(LocalDate.parse("2026-11-25"));
    assertThat(count("instrument")).isEqualTo(2);
  }

  @Test
  void instrumentsMissingFromTheFileStayAsInactive() {
    loader(
            "2026-11-25",
            List.of(share(1, "ALPHA", "A"), share(2, "BETA", "B"), share(3, "GAMMA", "G")))
        .load();

    var result =
        loader(
                "2026-11-26",
                List.of(share(1, "ALPHA", "A"), share(2, "BETA", "B"), share(4, "DELTA", "D")))
            .load();

    assertThat(result.notInFile()).isEqualTo(1);
    assertThat(seen("last_seen_on", isin(3))).isEqualTo(LocalDate.parse("2026-11-25"));
    assertThat(seen("last_seen_on", isin(1))).isEqualTo(LocalDate.parse("2026-11-26"));
  }

  @Test
  void aShareAndItsWarrantMayShareASymbolInDifferentSeries() {
    Instrument warrant =
        new Instrument(
            "NSE",
            Instrument.SEGMENT_EQ,
            "ALPHA",
            "W1",
            "Alpha warrants",
            isin(9),
            9L,
            new BigDecimal("0.05"),
            1,
            "TEST|" + isin(9));

    var result = loader("2026-11-26", List.of(share(1, "ALPHA", "Alpha"), warrant)).load();

    assertThat(result.added()).isEqualTo(2);
  }

  @Test
  void refusesAFileThatShrankTooMuchAndStoresNothing() {
    List<Instrument> big = new ArrayList<>();
    for (int i = 1; i <= 20; i++) {
      big.add(share(i, "SYM" + i, "Co " + i));
    }
    loader("2026-11-25", big).load();

    assertThatThrownBy(() ->
            loader("2026-11-26", List.of(share(1, "CHANGED", "x"), share(2, "SYM2", "x"))).load())
        .isInstanceOf(InstrumentFileException.class)
        .hasMessageContaining("refusing a drop");
    assertThat(symbolOf(isin(1))).isEqualTo("SYM1");
  }

  private static Instrument badIsin(int n) {
    return new Instrument(
        "NSE", "EQ", "BAD" + n, "EQ", "Bad", "INE000A01005", 1L, BigDecimal.ONE, 1, "TEST|bad" + n);
  }

  @Test
  void aRowWithABadIsinIsRejectedAndReportedWhileTheRestLoads() {
    var result =
        loader("2026-11-26", List.of(share(1, "A", "A"), share(2, "B", "B"), badIsin(1))).load();

    assertThat(result.rows()).isEqualTo(2);
    assertThat(result.rejected()).singleElement().asString().contains("BAD1", "invalid ISIN");
    assertThat(count("instrument")).isEqualTo(2);
  }

  @Test
  void tooManyRejectedRowsFailTheWholeLoad() {
    List<Instrument> rows = new ArrayList<>(List.of(share(1, "A", "A"), share(2, "B", "B")));
    for (int i = 1; i <= RULES.maxRejected() + 1; i++) {
      rows.add(badIsin(i));
    }

    assertThatThrownBy(() -> loader("2026-11-26", rows).load())
        .isInstanceOf(InstrumentFileException.class)
        .hasMessageContaining("rows rejected");
    assertThat(count("instrument")).isZero();
  }

  @Test
  void refusesDuplicatesTooFewRowsAndOtherExchanges() {
    Instrument otherExchange =
        new Instrument(
            "BSE", "EQ", "B", "EQ", "B", isin(2), 2L, BigDecimal.ONE, 1, "TEST|" + isin(2));

    assertThatThrownBy(
            () -> loader("2026-11-26", List.of(share(1, "A", "A"), share(1, "B", "B"))).load())
        .hasMessageContaining("appears twice");
    assertThatThrownBy(() -> loader("2026-11-26", List.of(share(1, "A", "A"))).load())
        .hasMessageContaining("at least 2");
    assertThatThrownBy(
            () -> loader("2026-11-26", List.of(share(1, "A", "A"), otherExchange)).load())
        .hasMessageContaining("expected NSE");
    assertThat(count("instrument")).isZero();
  }

  @Test
  void reloadingOnTheSameDayChangesNothingButTheData() {
    loader("2026-11-26", List.of(share(1, "ALPHA", "A"), share(2, "BETA", "B"))).load();

    var again = loader("2026-11-26", List.of(share(1, "ALPHA", "A"), share(2, "BETA", "B"))).load();

    assertThat(again.added()).isZero();
    assertThat(again.updated()).isEqualTo(2);
    assertThat(count("instrument_provider_key")).isEqualTo(2);
  }

  @Test
  void aHistoricalIdentityIsPromotedInPlaceWhenTheLiveMasterListsIt() {
    // OM-27: the archive knew this ISIN as historical only; the live master now lists it.
    jdbc.sql(
            """
            insert into instrument (exchange, isin, identity_scope)
            values ('NSE', :isin, 'HISTORICAL_ONLY')
            """)
        .param("isin", isin(77))
        .update();
    long idBefore =
        jdbc.sql("select id from instrument where isin = :isin")
            .param("isin", isin(77))
            .query(Long.class)
            .single();

    loader(
            "2026-12-13",
            List.of(share(77, "PROMO", "Promoted Limited"), share(78, "OTHER", "Other")))
        .load();

    assertThat(
            jdbc.sql("select identity_scope from instrument where isin = :isin")
                .param("isin", isin(77))
                .query(String.class)
                .single())
        .isEqualTo("LIVE_MASTER");
    assertThat(
            jdbc.sql("select id from instrument where isin = :isin")
                .param("isin", isin(77))
                .query(Long.class)
                .single())
        .isEqualTo(idBefore);
    assertThat(
            jdbc.sql(
                    "select count(*) from instrument_provider_key where provider = 'TEST' and instrument_id = :id")
                .param("id", idBefore)
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  private long historicalRow(int n, String symbol) {
    jdbc.sql(
            """
            insert into instrument (exchange, isin, trading_symbol, identity_scope)
            values ('NSE', :isin, :symbol, 'HISTORICAL_ONLY')
            """)
        .param("isin", isin(n))
        .param("symbol", symbol)
        .update();
    return jdbc.sql("select id from instrument where isin = :isin")
        .param("isin", isin(n))
        .query(Long.class)
        .single();
  }

  private void dayBarFor(long instrumentId) {
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, ts, open, high, low, close, volume,
                                source, ingested_at)
            values (:id, 'DAY', '2014-02-03T00:00:00+05:30', 10, 12, 9, 11, 1000, 'TEST', now())
            """)
        .param("id", instrumentId)
        .update();
  }

  @Test
  void promotionKeepsTheSameIdAndItsCandlesAndEvidence() {
    long id = historicalRow(77, "OLDHIST");
    dayBarFor(id);
    jdbc.sql(
            """
            insert into nse_bhavcopy_archive (trading_date, file_name, file_sha256, file_bytes,
                                              data_rows, first_ingested_at)
            values ('2014-02-03', 'promo.csv.zip',
                    '0000000000000000000000000000000000000000000000000000000000000077', 1, 1, now())
            """)
        .update();
    long archive =
        jdbc.sql("select id from nse_bhavcopy_archive where file_name = 'promo.csv.zip'")
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into historical_identity_observation (archive_id, instrument_id, isin, series,
                                                         symbol, row_count)
            values (:archive, :id, :isin, 'EQ', 'OLDHIST', 1)
            """)
        .param("archive", archive)
        .param("id", id)
        .param("isin", isin(77))
        .update();

    loader(
            "2026-12-13",
            List.of(share(77, "PROMO", "Promoted Limited"), share(78, "OTHER", "Other")))
        .load();

    assertThat(
            jdbc.sql("select id from instrument where isin = :isin")
                .param("isin", isin(77))
                .query(Long.class)
                .single())
        .isEqualTo(id);
    assertThat(
            jdbc.sql("select count(*) from candle where instrument_id = :id")
                .param("id", id)
                .query(Long.class)
                .single())
        .isEqualTo(1L);
    assertThat(
            jdbc.sql(
                    "select count(*) from historical_identity_observation where instrument_id = :id")
                .param("id", id)
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  @Test
  void aPromotionThatFailsRollsBackTheWholeLoad() {
    long id = historicalRow(78, "OLDHIST2");
    dayBarFor(id);
    jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', 'CLASH', 'EQ', 'EQ', 'Live holder', :isin, 0.05, 1,
                    '2026-12-01', '2026-12-01')
            """)
        .param("isin", isin(79))
        .update();

    // A promoted identity must have a symbol (live-scope CHECK). The promotion fails, and the whole
    // load, including the other file row, is rolled back.
    assertThatThrownBy(() ->
            loader(
                    "2026-12-13",
                    List.of(
                        share(78, null, "Promoted without symbol"), share(80, "OTHER", "Other")))
                .load())
        .isInstanceOf(RuntimeException.class);

    assertThat(
            jdbc.sql("select identity_scope from instrument where id = :id")
                .param("id", id)
                .query(String.class)
                .single())
        .isEqualTo("HISTORICAL_ONLY");
    assertThat(
            jdbc.sql("select trading_symbol from instrument where id = :id")
                .param("id", id)
                .query(String.class)
                .single())
        .isEqualTo("OLDHIST2");
    assertThat(
            jdbc.sql("select count(*) from candle where instrument_id = :id")
                .param("id", id)
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }
}
