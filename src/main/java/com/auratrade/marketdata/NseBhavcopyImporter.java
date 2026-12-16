package com.auratrade.marketdata;

import com.auratrade.marketdata.NseBhavcopyParser.NseBhavcopyException;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Imports verified NSE raw daily bars from local bhavcopy ZIPs into {@code candle} under source
 * {@link NseBhavcopyParser#SOURCE}, and records provenance in {@code nse_bhavcopy_archive} (one
 * exact file per trading date) and {@code nse_bhavcopy_import_selection} (one row per instrument
 * that archive linked). Nothing here calls a provider or the network.
 *
 * <p>Before any read: the trading date must lie in the 2014–2019 development window and be a
 * trading day in the verified calendar (an uncovered year throws). Then, in one transaction per
 * file: the SHA256 must match, the parser must accept the file, and each allowlisted ISIN must map
 * to exactly one NSE EQ instrument. A different file for a date that already has an archive is
 * refused. For the same file, instruments already linked must still hold the exact stored bar
 * (anything missing or changed fails closed), and new instruments are linked as INSERTED or, when
 * an identical bar already exists, PRESENT. Existing rows are never overwritten, and rows under
 * other sources are never read or changed.
 */
@Component
public class NseBhavcopyImporter {

  /** Development window for raw NSE history. Dates outside it are refused. */
  public static final LocalDate WINDOW_START = LocalDate.of(2014, 1, 1);

  public static final LocalDate WINDOW_END = LocalDate.of(2019, 12, 31);

  /** A local file, its trading date and its expected SHA256 (hex, any case). */
  /**
   * One file to import. {@code sha256} is the caller's expectation, or null when none is known; the
   * importer always reads the file once and checks that read against the registered hash.
   */
  public record Source(Path path, LocalDate tradingDate, String sha256) {}

  /**
   * Per-file result. Outcomes: IMPORTED (new archive), EXTENDED (same archive, new instruments
   * linked), REPLAYED (nothing new; every linked bar verified), and PLAN_* equivalents for a dry
   * run, which writes nothing. Counts are for this run: {@code inserted} is candles this run
   * created, {@code alreadyPresent} is linked-and-verified plus identical bars this run linked.
   */
  public record FileResult(
      String fileName,
      LocalDate tradingDate,
      String sha256,
      int dataRows,
      int inserted,
      int alreadyPresent,
      String outcome,
      int noEqObservations) {}

  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final TradingCalendar calendar;
  private final Clock clock;

  public NseBhavcopyImporter(
      JdbcClient jdbc,
      PlatformTransactionManager transactions,
      TradingCalendar calendar,
      Clock clock) {
    this.jdbc = jdbc;
    this.transactions = new TransactionTemplate(transactions);
    this.calendar = calendar;
    this.clock = clock;
  }

  public static String sha256Hex(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required by the JVM", e);
    }
  }

  public List<FileResult> importFiles(List<Source> files, Set<String> isins) {
    return run(files, isins, true);
  }

  /** Validates every file exactly as an import would and reports the plan; writes nothing. */
  public List<FileResult> planFiles(List<Source> files, Set<String> isins) {
    return run(files, isins, false);
  }

  private List<FileResult> run(List<Source> files, Set<String> isins, boolean write) {
    if (isins == null || isins.isEmpty()) {
      throw new NseBhavcopyException("an explicit ISIN allowlist is required");
    }
    Map<String, Long> instruments = resolveInstruments(isins);
    List<FileResult> results = new ArrayList<>();
    for (Source source : files) {
      results.add(importOne(source, isins, instruments, write));
    }
    return results;
  }

  private Map<String, Long> resolveInstruments(Set<String> isins) {
    Map<String, Long> ids = new TreeMap<>();
    for (String isin : isins) {
      List<Long> found =
          jdbc.sql(
                  """
                  select id from instrument
                  where exchange = 'NSE' and isin = :isin
                    and (series in ('EQ', 'BE', 'SM', 'ST', 'BZ') or identity_scope = 'HISTORICAL_ONLY')
                  """)
              .param("isin", isin)
              .query(Long.class)
              .list();
      if (found.size() != 1) {
        throw new NseBhavcopyException(
            "allowlisted ISIN must map to exactly one NSE equity or historical instrument, found "
                + found.size());
      }
      ids.put(isin, found.get(0));
    }
    return ids;
  }

  private FileResult importOne(
      Source source, Set<String> isins, Map<String, Long> instruments, boolean write) {
    checkScope(source.tradingDate());
    byte[] bytes = read(source.path());
    String actual = sha256Hex(bytes).toLowerCase();
    if (source.sha256() != null && !actual.equalsIgnoreCase(source.sha256())) {
      throw new NseBhavcopyException("SHA256 does not match the expected value for the file");
    }
    NseBhavcopyParser.Parsed parsed = NseBhavcopyParser.parse(bytes, source.tradingDate(), isins);
    String name = source.path().getFileName().toString();
    Plan plan =
        new Plan(name, source.tradingDate(), actual, bytes.length, parsed, instruments, isins);
    if (!write) {
      requireRegisteredHash(source.tradingDate(), actual);
      return apply(plan, false, clock.instant());
    }
    Instant now = clock.instant();
    return transactions.execute(status -> {
      // Same per-date lock the campaign and registration take (blocking here), so nothing else
      // writes or registers this date meanwhile. The registered hash is checked under that lock.
      jdbc.sql("select count(*) from (select pg_advisory_xact_lock(hashtextextended(:key, 0))) l")
          .param("key", dateLockKey(source.tradingDate()))
          .query(Long.class)
          .single();
      requireRegisteredHash(source.tradingDate(), actual);
      return apply(plan, true, now);
    });
  }

  /**
   * Refuses a file whose hash differs from the one registered for its date. Dates with nothing
   * registered are not refused here; the caller records them as UNVERIFIED.
   */
  private void requireRegisteredHash(LocalDate date, String actual) {
    List<String> registered =
        jdbc.sql("select file_sha256 from nse_bhavcopy_expected_hash where trading_date = :day")
            .param("day", date)
            .query(String.class)
            .list();
    if (!registered.isEmpty() && !registered.get(0).equalsIgnoreCase(actual)) {
      throw new NseBhavcopyException(
          "file does not match the registered expected hash for " + date);
    }
  }

  /**
   * Resolves an ISIN allowlist without reading any file. Throws {@link NseBhavcopyException} for a
   * configuration error, such as an ISIN that is not one NSE EQ instrument.
   */
  public void validateAllowlist(Set<String> isins) {
    if (isins == null || isins.isEmpty()) {
      throw new NseBhavcopyException("an explicit ISIN allowlist is required");
    }
    resolveInstruments(isins);
  }

  /** Advisory-lock key for one trading date, shared by the importer and the campaign. */
  static String dateLockKey(LocalDate date) {
    return "nse-bhavcopy-date:" + date;
  }

  /** Fail closed before any read: window first, then the verified calendar. */
  private void checkScope(LocalDate date) {
    if (date.isBefore(WINDOW_START) || date.isAfter(WINDOW_END)) {
      throw new NseBhavcopyException("trading date is outside the 2014-2019 development window");
    }
    if (!calendar.isTradingDay(date)) {
      throw new NseBhavcopyException("date is not a trading day in the verified calendar");
    }
  }

  private static byte[] read(Path path) {
    try {
      if (Files.size(path) > NseBhavcopyParser.MAX_BYTES) {
        throw new NseBhavcopyException("file exceeds the size limit");
      }
      return Files.readAllBytes(path);
    } catch (IOException e) {
      throw new NseBhavcopyException("file cannot be read: " + path.getFileName());
    }
  }

  private record Plan(
      String name,
      LocalDate date,
      String sha256,
      long bytes,
      NseBhavcopyParser.Parsed parsed,
      Map<String, Long> instruments,
      Set<String> isins) {}

  /** Shared by the write and dry-run paths; the dry run performs no insert. */
  private FileResult apply(Plan plan, boolean write, Instant now) {
    Optional<Archive> prior = archive(plan.date());
    if (prior.isPresent() && !prior.get().sha256().equals(plan.sha256())) {
      throw new NseBhavcopyException(
          "a different file was already imported for this trading date; file refused");
    }
    if (prior.isPresent()) {
      checkIsinsConsistent(prior.get().id(), plan.instruments());
    }
    long archiveId = prior.map(Archive::id).orElse(0L);
    if (prior.isEmpty() && write) {
      archiveId = insertArchive(plan, now);
    }

    reconcileEvidence(archiveId, plan, write, now);
    int inserted = 0;
    int present = 0;
    int replayed = 0;
    for (NseBhavcopyParser.Row row : plan.parsed().rows()) {
      long instrumentId = plan.instruments().get(row.isin());
      Candle candle = row.candle();
      Optional<Stored> stored = stored(instrumentId, candle.ts());
      boolean linked = prior.isPresent() && linked(archiveId, instrumentId);
      if (linked) {
        if (stored.isEmpty() || !stored.get().matches(candle)) {
          throw new NseBhavcopyException(
              "a bar linked by this archive is missing or changed; file refused");
        }
        replayed++;
        continue;
      }
      if (stored.isPresent()) {
        if (!stored.get().matches(candle)) {
          throw new NseBhavcopyException(
              "an existing NSE bar for this instrument and date differs; file refused");
        }
        if (write) {
          select(archiveId, instrumentId, row.isin(), candle, "PRESENT", now);
        }
        present++;
      } else {
        if (write) {
          insert(instrumentId, candle, now);
          select(archiveId, instrumentId, row.isin(), candle, "INSERTED", now);
        }
        inserted++;
      }
    }

    boolean newArchive = prior.isEmpty();
    boolean extended = !newArchive && (inserted + present) > 0;
    String outcome;
    if (newArchive) {
      outcome = write ? "IMPORTED" : "PLAN_IMPORT";
    } else if (extended) {
      outcome = write ? "EXTENDED" : "PLAN_EXTEND";
    } else {
      outcome = write ? "REPLAYED" : "PLAN_REPLAY";
    }
    // Absences are recorded in the same transaction as the bars, so a rolled-back import leaves
    // none.
    int noEqObservations = plan.parsed().noEqObservation().size();
    if (write) {
      for (String isin : plan.parsed().noEqObservation()) {
        jdbc.sql(
                """
                insert into nse_bhavcopy_absence (archive_id, isin, reason, recorded_at)
                values (:archive, :isin, 'NO_EQ_OBSERVATION', :now)
                on conflict (archive_id, isin) do nothing
                """)
            .param("archive", archiveId)
            .param("isin", isin)
            .param("now", Timestamp.from(now))
            .update();
      }
    }
    return new FileResult(
        plan.name(),
        plan.date(),
        plan.sha256(),
        plan.parsed().dataRows(),
        inserted,
        present + replayed,
        outcome,
        noEqObservations);
  }

  /** One observation as stored or as parsed, for exact comparison. */
  private record ObservationKey(
      String isin, String series, String symbol, int rowCount, long instrumentId) {}

  /**
   * Dated evidence for historical identities. Runs on a dry run too, and writes only when {@code
   * write}. Decided per allowlisted ISIN, before any marker is written:
   *
   * <ul>
   *   <li>An ISIN already extracted for this archive (it has a marker, or stored observations) must
   *       have exactly the parsed observations for it: same series, symbol, row count and
   *       instrument id. Any extra, missing or changed item refuses the file.
   *   <li>An ISIN not yet extracted for this archive has nothing stored. Its parsed observations
   *       are written now, so a later import can add ISINs to an archive without changing the first
   *       ones.
   *   <li>An absence this archive recorded must not have an EQ observation, whether or not a marker
   *       exists. The contradiction is refused here.
   * </ul>
   */
  private void reconcileEvidence(long archiveId, Plan plan, boolean write, Instant now) {
    Map<String, Set<ObservationKey>> parsed = new HashMap<>();
    for (NseBhavcopyParser.Observation o : plan.parsed().observations()) {
      Long instrumentId = plan.instruments().get(o.isin());
      if (instrumentId == null) {
        throw new NseBhavcopyException("observation for an ISIN outside the allowlist; refused");
      }
      parsed
          .computeIfAbsent(o.isin(), k -> new java.util.HashSet<>())
          .add(new ObservationKey(o.isin(), o.series(), o.symbol(), o.rowCount(), instrumentId));
    }
    Set<String> extracted = new java.util.HashSet<>();
    Set<String> absent = new java.util.HashSet<>();
    Map<String, Set<ObservationKey>> stored = new HashMap<>();
    if (archiveId != 0L) {
      extracted.addAll(
          jdbc.sql("select isin from historical_identity_extraction where archive_id = :archive")
              .param("archive", archiveId)
              .query(String.class)
              .list());
      absent.addAll(
          jdbc.sql("select isin from nse_bhavcopy_absence where archive_id = :archive")
              .param("archive", archiveId)
              .query(String.class)
              .list());
      jdbc.sql(
              """
              select isin, series, symbol, row_count, instrument_id
              from historical_identity_observation where archive_id = :archive
              """)
          .param("archive", archiveId)
          .query((rs, n) ->
              new ObservationKey(
                  rs.getString("isin"),
                  rs.getString("series"),
                  rs.getString("symbol"),
                  rs.getInt("row_count"),
                  rs.getLong("instrument_id")))
          .list()
          .forEach(k -> stored.computeIfAbsent(k.isin(), x -> new java.util.HashSet<>()).add(k));
    }
    Set<String> toWrite = new java.util.HashSet<>();
    for (String isin : plan.isins()) {
      Set<ObservationKey> mine = parsed.getOrDefault(isin, Set.of());
      Set<ObservationKey> have = stored.getOrDefault(isin, Set.of());
      if (extracted.contains(isin) || !have.isEmpty()) {
        if (!have.equals(mine)) {
          throw new NseBhavcopyException(
              "stored historical evidence for an ISIN of this archive differs from the file; refused");
        }
      } else {
        toWrite.add(isin);
      }
    }
    for (String isin : absent) {
      if (parsed.getOrDefault(isin, Set.of()).stream().anyMatch(k -> k.series().equals("EQ"))
          || stored.getOrDefault(isin, Set.of()).stream().anyMatch(k -> k.series().equals("EQ"))) {
        throw new NseBhavcopyException(
            "an absence this archive recorded has an EQ observation; refused");
      }
    }
    if (write) {
      writeEvidence(archiveId, parsed, toWrite, plan.isins(), now);
    }
  }

  /**
   * Writes observations for ISINs not yet extracted, then the markers for every allowlisted ISIN
   * not yet marked. Called only after reconciliation.
   */
  private void writeEvidence(
      long archiveId,
      Map<String, Set<ObservationKey>> parsed,
      Set<String> toWrite,
      Set<String> isins,
      Instant now) {
    for (String isin : toWrite) {
      for (ObservationKey o : parsed.getOrDefault(isin, Set.of())) {
        jdbc.sql(
                """
                insert into historical_identity_observation
                  (archive_id, instrument_id, isin, series, symbol, row_count)
                values (:archive, :instrument, :isin, :series, :symbol, :rows)
                """)
            .param("archive", archiveId)
            .param("instrument", o.instrumentId())
            .param("isin", o.isin())
            .param("series", o.series())
            .param("symbol", o.symbol())
            .param("rows", o.rowCount())
            .update();
      }
    }
    for (String isin : isins) {
      jdbc.sql(
              """
              insert into historical_identity_extraction (archive_id, isin, extracted_at)
              values (:archive, :isin, :now)
              on conflict (archive_id, isin) do nothing
              """)
          .param("archive", archiveId)
          .param("isin", isin)
          .param("now", Timestamp.from(now))
          .update();
    }
  }

  /**
   * Every selection this archive already holds for an allowlisted ISIN must point at the same id.
   */
  private void checkIsinsConsistent(long archiveId, Map<String, Long> instruments) {
    List<Map.Entry<String, Long>> linked =
        jdbc.sql(
                """
                select isin, instrument_id from nse_bhavcopy_import_selection
                where archive_id = :id
                """)
            .param("id", archiveId)
            .query((rs, n) -> Map.entry(rs.getString("isin"), rs.getLong("instrument_id")))
            .list();
    for (Map.Entry<String, Long> link : linked) {
      Long resolved = instruments.get(link.getKey());
      if (resolved != null && !resolved.equals(link.getValue())) {
        throw new NseBhavcopyException(
            "an ISIN now resolves to a different instrument than this archive recorded; refused");
      }
    }
  }

  private long insertArchive(Plan plan, Instant now) {
    return jdbc.sql(
            """
            insert into nse_bhavcopy_archive (trading_date, file_name, file_sha256, file_bytes,
                                              data_rows, first_ingested_at)
            values (:date, :name, :sha, :bytes, :rows, :now)
            returning id
            """)
        .param("date", plan.date())
        .param("name", plan.name())
        .param("sha", plan.sha256())
        .param("bytes", plan.bytes())
        .param("rows", plan.parsed().dataRows())
        .param("now", Timestamp.from(now))
        .query(Long.class)
        .single();
  }

  private void select(
      long archiveId, long instrumentId, String isin, Candle candle, String origin, Instant now) {
    jdbc.sql(
            """
            insert into nse_bhavcopy_import_selection (archive_id, instrument_id, isin, ts, origin,
                                                       selected_at)
            values (:archive, :instrument, :isin, :ts, :origin, :now)
            """)
        .param("archive", archiveId)
        .param("instrument", instrumentId)
        .param("isin", isin)
        .param("ts", Timestamp.from(candle.ts()))
        .param("origin", origin)
        .param("now", Timestamp.from(now))
        .update();
  }

  private boolean linked(long archiveId, long instrumentId) {
    return jdbc.sql(
                """
                select count(*) from nse_bhavcopy_import_selection
                where archive_id = :archive and instrument_id = :instrument
                """)
            .param("archive", archiveId)
            .param("instrument", instrumentId)
            .query(Long.class)
            .single()
        > 0;
  }

  private Optional<Archive> archive(LocalDate date) {
    return jdbc.sql(
            """
            select id, file_sha256 from nse_bhavcopy_archive where trading_date = :date
            """)
        .param("date", date)
        .query((rs, n) -> new Archive(rs.getLong("id"), rs.getString("file_sha256")))
        .optional();
  }

  private Optional<Stored> stored(long instrumentId, Instant ts) {
    return jdbc.sql(
            """
            select open, high, low, close, volume from candle
            where instrument_id = :id and bar_interval = 'DAY' and source = :source and ts = :ts
            """)
        .param("id", instrumentId)
        .param("source", NseBhavcopyParser.SOURCE)
        .param("ts", Timestamp.from(ts))
        .query((rs, n) ->
            new Stored(
                rs.getBigDecimal("open"),
                rs.getBigDecimal("high"),
                rs.getBigDecimal("low"),
                rs.getBigDecimal("close"),
                rs.getLong("volume")))
        .optional();
  }

  private void insert(long instrumentId, Candle candle, Instant now) {
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                                volume, ingested_at)
            values (:id, 'DAY', :source, :ts, :o, :h, :l, :c, :v, :ingested)
            """)
        .param("id", instrumentId)
        .param("source", NseBhavcopyParser.SOURCE)
        .param("ts", Timestamp.from(candle.ts()))
        .param("o", candle.open())
        .param("h", candle.high())
        .param("l", candle.low())
        .param("c", candle.close())
        .param("v", candle.volume())
        .param("ingested", Timestamp.from(now))
        .update();
  }

  private record Archive(long id, String sha256) {}

  private record Stored(
      BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close, long volume) {

    boolean matches(Candle c) {
      return open.compareTo(c.open()) == 0
          && high.compareTo(c.high()) == 0
          && low.compareTo(c.low()) == 0
          && close.compareTo(c.close()) == 0
          && volume == c.volume();
    }
  }
}
