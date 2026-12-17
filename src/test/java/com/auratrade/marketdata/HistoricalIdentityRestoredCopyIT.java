package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.HistoricalIdentityLoader.Report;
import com.auratrade.marketdata.NseBhavcopyImporter.FileResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * OM-27 restored-copy rehearsal (review HOLD 2): the migration run on a copy of the V78 database,
 * not on an empty baseline. The copy holds the existing NSE import (1,478 archives, 411,358
 * absences, 1,378,500 selections, 1,378,500 raw candles) and the other candles. The test takes
 * digests of those rows at V78, migrates forward with Flyway, provisions and imports, and then
 * checks that every pre-existing row is unchanged and that the new rows are exactly the scoped set.
 *
 * <p>Rows are told apart by their timestamps: anything written before this run started has a
 * timestamp earlier than {@code runStart}. Scope is checked by key (the quarantined ISINs), not by
 * total count alone.
 *
 * <p>Off unless {@code OM27_RESTORED_REHEARSAL=true}. Never run against master or the dev database:
 * {@link Om27RehearsalGuard} refuses unless the datasource is the restored scratch copy, the
 * connected role is the dedicated rehearsal role, and the V78 baseline holds. Flyway runs inside
 * the test, after the V78 snapshot, so the snapshot is of the real V78 state.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "spring.datasource.url=" + Om27RehearsalGuard.RESTORED_URL,
      "spring.datasource.username=${OM27_DB_USER}",
      "spring.datasource.password=${OM27_DB_PASSWORD}",
      "spring.flyway.enabled=false",
      "auratrade.jobs.enabled=false",
      "auratrade.marketdata.upstox.stream.enabled=false",
      "auratrade.marketdata.historical-identity.enabled=true",
    })
@EnabledIfEnvironmentVariable(named = "OM27_RESTORED_REHEARSAL", matches = "true")
class HistoricalIdentityRestoredCopyIT {

  static final String RESTORED_DATABASE = "auratrade_om27_v78";

  private static final List<Om27RehearsalGuard.Check> RESTORED_BASELINE =
      List.of(
          new Om27RehearsalGuard.Check(
              "select count(*)::text from instrument", "10153", "baseline instruments"),
          new Om27RehearsalGuard.Check(
              "select count(*)::text from instrument_provider_key",
              "10153",
              "baseline provider keys"),
          new Om27RehearsalGuard.Check(
              "select count(*)::text from nse_bhavcopy_archive", "1478", "baseline archives"),
          new Om27RehearsalGuard.Check(
              "select count(*)::text from nse_bhavcopy_expected_hash",
              "0",
              "baseline registrations (the master state: none)"),
          new Om27RehearsalGuard.Check(
              "select count(*)::text from nse_bhavcopy_absence", "411358", "baseline absences"),
          new Om27RehearsalGuard.Check(
              "select count(*)::text from nse_bhavcopy_import_selection",
              "1378500",
              "baseline selections"),
          new Om27RehearsalGuard.Check(
              "select count(*)::text from candle where source = 'NSE_BHAVCOPY_RAW'",
              "1378500",
              "baseline raw candles"),
          new Om27RehearsalGuard.Check(
              "select max(version::int)::text from flyway_schema_history where success",
              "78",
              "Flyway version"));

  static {
    if ("true".equals(System.getenv("OM27_RESTORED_REHEARSAL"))) {
      try {
        Om27RehearsalGuard.check(
            Om27RehearsalGuard.RESTORED_URL, RESTORED_DATABASE, RESTORED_BASELINE);
      } catch (java.sql.SQLException | RuntimeException e) {
        throw new ExceptionInInitializerError("restored-copy rehearsal refused: " + e.getMessage());
      }
    }
  }

  /** The instrument columns that exist at V78. Scope and later columns are excluded on purpose. */
  private static final String INSTRUMENT_V78 =
      "(id, exchange, trading_symbol, series, segment, instrument_type, name, exchange_token,"
          + " tick_size, lot_size, first_seen_on, last_seen_on, isin)";

  @Autowired JdbcClient jdbc;
  @Autowired HistoricalIdentityLoader loader;
  @Autowired NseBhavcopyImporter importer;
  @Autowired NseBhavcopyCampaign campaign;

  @Test
  void theRestoredCopyMigratesImportsAndLeavesExistingRowsUnchanged() throws Exception {
    Path root = Path.of(Om27RehearsalGuard.requireEnv("OM27_ARCHIVE_ROOT"));
    Path isinFile = Path.of(Om27RehearsalGuard.requireEnv("OM27_ISIN_FILE"));
    Path evidence = Path.of(Om27RehearsalGuard.requireEnv("OM27_EVIDENCE_DIR"));
    Files.createDirectories(evidence);
    StringBuilder summary = new StringBuilder("OM-27 restored-copy rehearsal, scratch copy only\n");

    Set<String> quarantine =
        HistoricalIdentityLoader.readQuarantine(
            isinFile, HistoricalIdentityLoader.QUARANTINE_SHA256, HistoricalIdentityLoader.PINNED);

    // 1. Snapshot at V78, before any migration or write. Each digest covers the V78 columns only.
    String runStart = jdbc.sql("select clock_timestamp()::text").query(String.class).single();
    long maxInstrumentId = jdbc.sql("select max(id) from instrument").query(Long.class).single();
    Snapshot before = snapshot(maxInstrumentId, runStart);
    summary.append("V78 snapshot ").append(before).append('\n');

    // 2. Migrate V78 to the current version, with the repository's migration files.
    var migrated =
        Flyway.configure()
            .dataSource(
                Om27RehearsalGuard.RESTORED_URL,
                Om27RehearsalGuard.requireEnv("OM27_DB_USER"),
                Om27RehearsalGuard.requireEnv("OM27_DB_PASSWORD"))
            .locations("classpath:db/migration")
            .load()
            .migrate();
    assertThat(migrated.migrationsExecuted).isEqualTo(6);
    assertThat(
            jdbc.sql("select max(version::int) from flyway_schema_history where success")
                .query(Integer.class)
                .single())
        .isEqualTo(84);
    summary
        .append("migrated V78 to V84, migrations executed ")
        .append(migrated.migrationsExecuted)
        .append('\n');

    // 3. After migration, the pre-existing rows are byte-for-byte the same in the V78 columns.
    Snapshot afterMigration = snapshot(maxInstrumentId, runStart);
    assertThat(afterMigration).isEqualTo(before);
    summary.append("after migration: unchanged\n");

    // 3b. Register the 1,478 pinned archive hashes, as runbook Step 1b does on master. The master
    //     has no registrations, and the importer refuses any archive without exactly one. The
    //     registration table is append-only and outside the V78 digests, so the pre-existing rows
    //     are still compared unchanged after the import.
    int registered = 0;
    for (Map.Entry<String, String> entry :
        HistoricalIdentityLoader.loadProductionManifest().entrySet()) {
      LocalDate date = HistoricalIdentityLoader.archiveDate(entry.getKey());
      if (campaign
          .registerExpectedHash(date, entry.getValue(), "nse-archive-manifest")
          .newlyRegistered()) {
        registered++;
      }
    }
    assertThat(registered).isEqualTo(1478);
    assertThat(count("select count(*) from nse_bhavcopy_expected_hash")).isEqualTo(1478);
    summary.append("registered 1478 pinned archive hashes (nse-archive-manifest)\n");

    // 4. Provision the historical identities (dry run, then write).
    Report dry = loader.provision(root, isinFile, false);
    assertThat(dry.isins()).isEqualTo(942);
    assertThat(dry.liveRows()).isEqualTo(106);
    assertThat(dry.newHistorical()).isEqualTo(836);
    Report write = loader.provision(root, isinFile, true);
    assertThat(write.historicalAfter()).isEqualTo(836);
    assertThat(write.liveRows()).isEqualTo(106);
    summary.append("provision new=836 historicalAfter=836\n");

    // 5. The import, through the manifest-bound path. Every file already has an archive from the
    //    earlier import, so each is EXTENDED with the new instruments, never IMPORTED.
    List<FileResult> first = loader.importArchives(root, isinFile, importer);
    assertThat(first).hasSize(1478);
    assertThat(first).allMatch(r -> r.outcome().equals("EXTENDED"));
    assertThat(sum(first, FileResult::alreadyPresent)).isZero();
    long inserted = sum(first, FileResult::inserted);
    long noEq = sum(first, FileResult::noEqObservations);
    assertThat(inserted).isEqualTo(778936);
    assertThat(noEq).isEqualTo(613340);
    Map<String, Long> outcomes = countOutcomes(first);
    summary
        .append("import files=1478 outcomes=")
        .append(outcomes)
        .append(" inserted=")
        .append(inserted)
        .append(" absences=")
        .append(noEq)
        .append('\n');

    // 6. Scoped deltas: the new rows are exactly the quarantined set; the old rows are unchanged.
    Scope scope = scope(quarantine, runStart);
    assertThat(scope.newSelections()).isEqualTo(778936);
    assertThat(scope.newSelectionsInScope()).isEqualTo(778936);
    assertThat(scope.newAbsences()).isEqualTo(613340);
    assertThat(scope.newAbsencesInScope()).isEqualTo(613340);
    assertThat(scope.newRawCandles()).isEqualTo(778936);
    assertThat(scope.newRawCandlesInScope()).isEqualTo(778936);
    assertThat(scope.newExtractions()).isEqualTo(1392276);
    Snapshot afterImport = snapshot(maxInstrumentId, runStart);
    assertThat(afterImport).isEqualTo(before);
    summary
        .append("scoped deltas: selections=778936 absences=613340 raw=778936 extractions=1392276;")
        .append(" every new row in scope; pre-existing rows unchanged\n");

    // 6b. Exact reconciliation of the new rows against an independent reading of the archives:
    //     keys (ISIN and trading day), OHLCV, absences per day, and the observation totals per
    //     series. The observation table did not exist at V78, so every row in it is from this run.
    HistoricalIdentityRehearsalIT.Independent expected =
        HistoricalIdentityRehearsalIT.Independent.from(root, isinFile);
    assertThat(expected.eqPairs()).isEqualTo(778936);
    assertThat(expected.absences()).isEqualTo(613340);
    String since = "'" + runStart + "'::timestamptz";
    assertThat(
            sortedDigest(
                "select s.isin || '|' || a.trading_date::text from nse_bhavcopy_import_selection s"
                    + " join nse_bhavcopy_archive a on a.id = s.archive_id"
                    + " where s.bar_interval = 'DAY' and s.selected_at >= "
                    + since))
        .isEqualTo(expected.eqKeyDigest());
    assertThat(
            sortedDigest(
                "select b.isin || '|' || a.trading_date::text from nse_bhavcopy_absence b"
                    + " join nse_bhavcopy_archive a on a.id = b.archive_id"
                    + " where b.recorded_at >= "
                    + since))
        .isEqualTo(expected.absenceKeyDigest());
    assertThat(newOhlcvDigest(since)).isEqualTo(expected.ohlcvDigest());
    assertThat(newAbsenceCountsByDate(since)).isEqualTo(expected.absencesByDate());
    assertThat(observationCounts()).isEqualTo(expected.seriesRows());
    // Extraction markers: every (archive date, ISIN) of this run, exactly, and the row count.
    assertThat(
            sortedDigest(
                "select e.isin || '|' || a.trading_date::text from historical_identity_extraction e"
                    + " join nse_bhavcopy_archive a on a.id = e.archive_id"
                    + " where e.extracted_at >= "
                    + since))
        .isEqualTo(expected.extractionKeyDigest());
    assertThat(
            count(
                "select count(*) from historical_identity_extraction where extracted_at >= "
                    + since))
        .isEqualTo(expected.extractionKeys());
    // Observations: every (archive date, ISIN, series, symbol, row count) key, exactly.
    assertThat(
            sortedDigest(
                "select o.isin || '|' || a.trading_date::text || '|' || o.series || '|' || o.symbol"
                    + " || '|' || o.row_count::text from historical_identity_observation o"
                    + " join nse_bhavcopy_archive a on a.id = o.archive_id"))
        .isEqualTo(expected.observationKeyDigest());
    assertThat(count("select count(*) from historical_identity_observation"))
        .isEqualTo(expected.observationKeys());
    assertThat(observationCounts().values().stream().mapToLong(Long::longValue).sum())
        .isEqualTo(882074);
    String newRowsAfterImport = newRowsDigest(runStart);
    assertLiveReaderAndExposure(maxInstrumentId, before);
    summary
        .append("independent keys, OHLCV, absences by day, observation totals: match\n")
        .append("live reader unchanged; historical exposure 0\n");

    // 7. Replay: the same import again inserts nothing and changes nothing.
    List<FileResult> replay = loader.importArchives(root, isinFile, importer);
    assertThat(replay).hasSize(1478);
    assertThat(replay).allMatch(r -> r.outcome().equals("REPLAYED"));
    assertThat(sum(replay, FileResult::inserted)).isZero();
    Scope afterReplay = scope(quarantine, runStart);
    assertThat(afterReplay).isEqualTo(scope);
    assertThat(snapshot(maxInstrumentId, runStart)).isEqualTo(before);
    assertThat(newRowsDigest(runStart)).isEqualTo(newRowsAfterImport);
    assertLiveReaderAndExposure(maxInstrumentId, before);
    summary.append("replay files=1478 REPLAYED inserted=0; new rows digest unchanged\n");

    Report again = loader.provision(root, isinFile, true);
    assertThat(again.newHistorical()).isZero();
    assertThat(again.alreadyHistorical()).isEqualTo(836);
    summary.append("provision replay new=0 already=836\n");

    Files.writeString(evidence.resolve("summary-restored.txt"), summary.toString());
    writeFileEvidence(evidence.resolve("per-file-restored.csv"), first);
    // The same key sets, as scripts/om27/scoped-deltas.sql prints them on the operational copy.
    Files.writeString(evidence.resolve("expected-keys.txt"), expectedKeysFile(expected));
  }

  /** The independent key sets, in the form scripts/om27/scoped-deltas.sql prints them. */
  private static String expectedKeysFile(HistoricalIdentityRehearsalIT.Independent e) {
    return "key_selections|"
        + e.eqPairs()
        + "|"
        + e.eqKeyDigest()
        + "\n"
        + "key_absences|"
        + e.absences()
        + "|"
        + e.absenceKeyDigest()
        + "\n"
        + "key_extractions|"
        + e.extractionKeys()
        + "|"
        + e.extractionKeyDigest()
        + "\n"
        + "key_observations|"
        + e.observationKeys()
        + "|"
        + e.observationKeyDigest()
        + "\n";
  }

  /**
   * What existed before this run, over the V78 columns. Every digest is of rows that a run cannot
   * change: instruments up to the pre-run maximum id, and absence, selection and raw candle rows
   * stamped before {@code runStart}. Rows this run adds are checked separately by {@link Scope}.
   */
  record Snapshot(
      long instrumentsUpToMax,
      String instruments,
      String providerKeys,
      String archives,
      String absences,
      long absenceCount,
      String selections,
      long selectionCount,
      String rawCandles,
      long rawCandleCount,
      long otherCandleCount,
      String otherCandleChecksum) {}

  private Snapshot snapshot(long maxInstrumentId, String runStart) {
    String before = "'" + runStart + "'::timestamptz";
    return new Snapshot(
        maxInstrumentId,
        digest(
            "select "
                + INSTRUMENT_V78
                + "::text as x from instrument where id <= "
                + maxInstrumentId),
        digest(
            "select (provider, provider_key, instrument_id, first_seen_on, last_seen_on)::text as x"
                + " from instrument_provider_key"),
        digest(
            "select (id, trading_date, file_name, file_sha256, file_bytes, data_rows)::text as x"
                + " from nse_bhavcopy_archive"),
        digest(
            "select (archive_id, isin, reason, recorded_at)::text as x from nse_bhavcopy_absence"
                + " where recorded_at < "
                + before),
        count("select count(*) from nse_bhavcopy_absence where recorded_at < " + before),
        digest(
            "select (archive_id, instrument_id, isin, bar_interval, source, ts, origin, selected_at)::text"
                + " as x from nse_bhavcopy_import_selection where selected_at < "
                + before),
        count("select count(*) from nse_bhavcopy_import_selection where selected_at < " + before),
        digest(
            "select (instrument_id, bar_interval, ts, open, high, low, close, volume, source,"
                + " ingested_at, history_confirmed_at)::text as x from candle"
                + " where source = 'NSE_BHAVCOPY_RAW' and ingested_at < "
                + before),
        count(
            "select count(*) from candle where source = 'NSE_BHAVCOPY_RAW' and ingested_at < "
                + before),
        count("select count(*) from candle where source <> 'NSE_BHAVCOPY_RAW'"),
        checksum(
            "select (instrument_id, bar_interval, ts, open, high, low, close, volume, source,"
                + " ingested_at, history_confirmed_at)::text as x from candle"
                + " where source <> 'NSE_BHAVCOPY_RAW'"));
  }

  /** The new rows of this run, and whether each is in the quarantined scope. */
  record Scope(
      long newSelections,
      long newSelectionsInScope,
      long newAbsences,
      long newAbsencesInScope,
      long newRawCandles,
      long newRawCandlesInScope,
      long newExtractions) {}

  private Scope scope(Set<String> quarantine, String runStart) {
    String since = "'" + runStart + "'::timestamptz";
    return new Scope(
        count("select count(*) from nse_bhavcopy_import_selection where selected_at >= " + since),
        jdbc.sql(
                "select count(*) from nse_bhavcopy_import_selection"
                    + " where selected_at >= "
                    + since
                    + " and isin in (:isins)")
            .param("isins", quarantine)
            .query(Long.class)
            .single(),
        count("select count(*) from nse_bhavcopy_absence where recorded_at >= " + since),
        jdbc.sql(
                "select count(*) from nse_bhavcopy_absence where recorded_at >= "
                    + since
                    + " and isin in (:isins)")
            .param("isins", quarantine)
            .query(Long.class)
            .single(),
        count(
            "select count(*) from candle where source = 'NSE_BHAVCOPY_RAW' and ingested_at >= "
                + since),
        jdbc.sql(
                "select count(*) from candle c join instrument i on i.id = c.instrument_id"
                    + " where c.source = 'NSE_BHAVCOPY_RAW' and c.ingested_at >= "
                    + since
                    + " and i.isin in (:isins)")
            .param("isins", quarantine)
            .query(Long.class)
            .single(),
        count(
            "select count(*) from historical_identity_extraction where extracted_at >= " + since));
  }

  /** Digest of one text column, sorted in Java so it matches the independent reading. */
  private String sortedDigest(String sql) {
    List<String> rows = new ArrayList<>(jdbc.sql(sql).query(String.class).list());
    Collections.sort(rows);
    return HistoricalIdentityRehearsalIT.Independent.digest(rows);
  }

  /** The EQ candles this run wrote, normalised and digested exactly as the oracle does. */
  private String newOhlcvDigest(String since) {
    List<String> rows =
        jdbc.sql(
                """
                select i.isin || '|' || to_char((c.ts at time zone 'Asia/Kolkata')::date, 'YYYY-MM-DD')
                       || '|' || c.open::text || '|' || c.high::text || '|' || c.low::text
                       || '|' || c.close::text || '|' || c.volume::text
                  from candle c join instrument i on i.id = c.instrument_id
                 where c.source = 'NSE_BHAVCOPY_RAW' and c.bar_interval = 'DAY'
                   and i.exchange = 'NSE' and c.ingested_at >=\
                """
                    + since)
            .query(String.class)
            .list();
    List<String> normalised = new ArrayList<>(rows.size());
    for (String row : rows) {
      normalised.add(HistoricalIdentityRehearsalIT.Independent.normaliseCandleLine(row));
    }
    Collections.sort(normalised);
    return HistoricalIdentityRehearsalIT.Independent.digest(normalised);
  }

  private Map<LocalDate, Long> newAbsenceCountsByDate(String since) {
    Map<LocalDate, Long> counts = new TreeMap<>();
    for (Map<String, Object> row :
        jdbc.sql(
                "select a.trading_date as d, count(*) as n from nse_bhavcopy_absence b"
                    + " join nse_bhavcopy_archive a on a.id = b.archive_id"
                    + " where b.recorded_at >= "
                    + since
                    + " group by a.trading_date")
            .query()
            .listOfRows()) {
      counts.put(((java.sql.Date) row.get("d")).toLocalDate(), ((Number) row.get("n")).longValue());
    }
    return counts;
  }

  private Map<String, Long> observationCounts() {
    Map<String, Long> counts = new TreeMap<>();
    for (Map<String, Object> row :
        jdbc.sql(
                "select series, sum(row_count) as n from historical_identity_observation group by series")
            .query()
            .listOfRows()) {
      counts.put(String.valueOf(row.get("series")), ((Number) row.get("n")).longValue());
    }
    return counts;
  }

  /**
   * Digest of every row this run writes: selections, absences, raw candles, extractions and the
   * observations. A replay that inserts or changes anything changes this digest.
   */
  private String newRowsDigest(String runStart) {
    String since = "'" + runStart + "'::timestamptz";
    return String.join(
        "|",
        digest(
            "select (archive_id, instrument_id, isin, bar_interval, source, ts, origin, selected_at)::text"
                + " as x from nse_bhavcopy_import_selection where selected_at >= "
                + since),
        digest(
            "select (archive_id, isin, reason, recorded_at)::text as x from nse_bhavcopy_absence"
                + " where recorded_at >= "
                + since),
        digest(
            "select (instrument_id, bar_interval, ts, open, high, low, close, volume, source,"
                + " ingested_at, history_confirmed_at)::text as x from candle"
                + " where source = 'NSE_BHAVCOPY_RAW' and ingested_at >= "
                + since),
        digest(
            "select (archive_id, isin, extracted_at)::text as x"
                + " from historical_identity_extraction where extracted_at >= "
                + since),
        digest(
            "select (archive_id, instrument_id, isin, series, symbol, row_count, exchange)::text as x"
                + " from historical_identity_observation"));
  }

  /**
   * The live reader sees exactly the V78 instrument rows it saw before the run, and nothing scoped
   * to historical identity is exposed to a paper, watchlist or live reader.
   */
  private void assertLiveReaderAndExposure(long maxInstrumentId, Snapshot before) {
    // The whole live view, not only the pre-run ids: a row this run adds with a higher id must
    // not reach the live reader either.
    assertThat(digest("select " + INSTRUMENT_V78 + "::text as x from instrument_live"))
        .isEqualTo(before.instruments());
    assertThat(
            count(
                "select (select count(*) from watchlist_item w join instrument i"
                    + " on i.id = w.instrument_id where i.identity_scope = 'HISTORICAL_ONLY')"
                    + " + (select count(*) from paper_position p join instrument i"
                    + " on i.id = p.instrument_id where i.identity_scope = 'HISTORICAL_ONLY')"
                    + " + (select count(*) from paper_order o join instrument i"
                    + " on i.id = o.instrument_id where i.identity_scope = 'HISTORICAL_ONLY')"))
        .isZero();
  }

  private String digest(String rows) {
    return jdbc.sql(
            "select encode(sha256(convert_to(coalesce(string_agg(x, E'\\n' order by x), ''),"
                + " 'UTF8')), 'hex') from ("
                + rows
                + ") s")
        .query(String.class)
        .single();
  }

  private String checksum(String rows) {
    return jdbc.sql("select coalesce(sum(hashtext(x)::bigint), 0)::text from (" + rows + ") s")
        .query(String.class)
        .single();
  }

  private long count(String sql) {
    return jdbc.sql(sql).query(Long.class).single();
  }

  private static long sum(
      List<FileResult> results, java.util.function.ToLongFunction<FileResult> f) {
    return results.stream().mapToLong(f).sum();
  }

  private static Map<String, Long> countOutcomes(List<FileResult> results) {
    Map<String, Long> out = new TreeMap<>();
    for (FileResult r : results) {
      out.merge(r.outcome(), 1L, Long::sum);
    }
    return out;
  }

  private static void writeFileEvidence(Path out, List<FileResult> results) throws IOException {
    StringBuilder csv =
        new StringBuilder("file,outcome,inserted,alreadyPresent,noEqObservations\n");
    for (FileResult r : results) {
      csv.append(r.fileName())
          .append(',')
          .append(r.outcome())
          .append(',')
          .append(r.inserted())
          .append(',')
          .append(r.alreadyPresent())
          .append(',')
          .append(r.noEqObservations())
          .append('\n');
    }
    Files.writeString(out, csv.toString());
  }
}
