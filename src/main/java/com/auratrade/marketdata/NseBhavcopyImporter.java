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
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Imports verified NSE raw daily bars from local bhavcopy ZIPs into {@code candle} under source
 * {@link NseBhavcopyParser#SOURCE}, and records one provenance row per file in {@code
 * nse_bhavcopy_import}. Nothing here calls a provider or the network.
 *
 * <p>Before any read: the trading date must lie in the 2014–2019 development window and be a
 * trading day in the verified calendar (an uncovered year throws). Then, per file and in one
 * transaction: the SHA256 must match, the parser must accept the file, each allowlisted ISIN must
 * map to exactly one NSE EQ instrument, and the bars are inserted or matched exactly, with the
 * provenance row written last. A second file for the same trading date is refused; the same file
 * again is a replay that writes nothing. Existing rows are never overwritten, and rows under other
 * sources are never read or changed.
 */
@Component
public class NseBhavcopyImporter {

  /** Development window for raw NSE history. Dates outside it are refused. */
  public static final LocalDate WINDOW_START = LocalDate.of(2014, 1, 1);

  public static final LocalDate WINDOW_END = LocalDate.of(2019, 12, 31);

  /** A local file, its trading date and its expected SHA256 (hex, any case). */
  public record Source(Path path, LocalDate tradingDate, String sha256) {}

  /**
   * Per-file result. {@code outcome} is IMPORTED, REPLAYED (same file already recorded; nothing
   * written), PLAN_IMPORT or PLAN_REPLAY (dry run; nothing written). Counts are the actual or
   * planned figures, or for a replay the figures from the original import.
   */
  public record FileResult(
      String fileName,
      LocalDate tradingDate,
      String sha256,
      int dataRows,
      int inserted,
      int alreadyPresent,
      String outcome) {}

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
    return run(files, isins, false);
  }

  /** Validates every file exactly as an import would and reports the plan; writes nothing. */
  public List<FileResult> planFiles(List<Source> files, Set<String> isins) {
    return run(files, isins, true);
  }

  private List<FileResult> run(List<Source> files, Set<String> isins, boolean dryRun) {
    if (isins == null || isins.isEmpty()) {
      throw new NseBhavcopyException("an explicit ISIN allowlist is required");
    }
    Map<String, Long> instruments = resolveInstruments(isins);
    List<FileResult> results = new ArrayList<>();
    for (Source source : files) {
      results.add(importOne(source, isins, instruments, dryRun));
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
                  where exchange = 'NSE' and series = 'EQ' and isin = :isin
                  """)
              .param("isin", isin)
              .query(Long.class)
              .list();
      if (found.size() != 1) {
        throw new NseBhavcopyException(
            "allowlisted ISIN must map to exactly one NSE EQ instrument, found " + found.size());
      }
      ids.put(isin, found.get(0));
    }
    return ids;
  }

  private FileResult importOne(
      Source source, Set<String> isins, Map<String, Long> instruments, boolean dryRun) {
    checkScope(source.tradingDate());
    byte[] bytes = read(source.path());
    String actual = sha256Hex(bytes);
    if (!actual.equalsIgnoreCase(source.sha256())) {
      throw new NseBhavcopyException("SHA256 does not match the expected value for the file");
    }
    NseBhavcopyParser.Parsed parsed = NseBhavcopyParser.parse(bytes, source.tradingDate(), isins);
    String name = source.path().getFileName().toString();
    String sha = actual.toLowerCase();
    if (dryRun) {
      return plan(name, source.tradingDate(), sha, bytes.length, parsed, instruments);
    }
    Instant now = clock.instant();
    return transactions.execute(
        status -> write(name, source.tradingDate(), sha, bytes.length, parsed, instruments, now));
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

  private FileResult write(
      String name,
      LocalDate date,
      String sha,
      long bytes,
      NseBhavcopyParser.Parsed parsed,
      Map<String, Long> instruments,
      Instant now) {
    Optional<Manifest> prior = manifest(date);
    if (prior.isPresent()) {
      return replay(name, date, sha, parsed, instruments, prior.get());
    }
    int inserted = 0;
    int present = 0;
    for (NseBhavcopyParser.Row row : parsed.rows()) {
      long instrumentId = instruments.get(row.isin());
      Optional<Stored> existing = stored(instrumentId, row.candle().ts());
      if (existing.isPresent()) {
        if (!existing.get().matches(row.candle())) {
          throw new NseBhavcopyException(
              "an existing NSE bar for this instrument and date differs; file refused");
        }
        present++;
      } else {
        insert(instrumentId, row.candle(), now);
        inserted++;
      }
    }
    jdbc.sql(
            """
            insert into nse_bhavcopy_import (trading_date, file_name, file_sha256, file_bytes,
                                             source, data_rows, selected_isins, inserted,
                                             already_present, ingested_at)
            values (:date, :name, :sha, :bytes, :source, :rows, :isins, :inserted, :present, :now)
            """)
        .param("date", date)
        .param("name", name)
        .param("sha", sha)
        .param("bytes", bytes)
        .param("source", NseBhavcopyParser.SOURCE)
        .param("rows", parsed.dataRows())
        .param("isins", String.join(",", selected(parsed)))
        .param("inserted", inserted)
        .param("present", present)
        .param("now", Timestamp.from(now))
        .update();
    return new FileResult(name, date, sha, parsed.dataRows(), inserted, present, "IMPORTED");
  }

  private FileResult plan(
      String name,
      LocalDate date,
      String sha,
      long bytes,
      NseBhavcopyParser.Parsed parsed,
      Map<String, Long> instruments) {
    Optional<Manifest> prior = manifest(date);
    if (prior.isPresent()) {
      Manifest m = prior.get();
      replay(name, date, sha, parsed, instruments, m);
      return new FileResult(
          name, date, sha, parsed.dataRows(), m.inserted(), m.alreadyPresent(), "PLAN_REPLAY");
    }
    int inserted = 0;
    int present = 0;
    for (NseBhavcopyParser.Row row : parsed.rows()) {
      Optional<Stored> existing = stored(instruments.get(row.isin()), row.candle().ts());
      if (existing.isPresent()) {
        if (!existing.get().matches(row.candle())) {
          throw new NseBhavcopyException(
              "an existing NSE bar for this instrument and date differs; file would be refused");
        }
        present++;
      } else {
        inserted++;
      }
    }
    return new FileResult(name, date, sha, parsed.dataRows(), inserted, present, "PLAN_IMPORT");
  }

  /** The same file for the same date is a no-op; a different file for the same date is refused. */
  private FileResult replay(
      String name,
      LocalDate date,
      String sha,
      NseBhavcopyParser.Parsed parsed,
      Map<String, Long> instruments,
      Manifest prior) {
    if (!prior.sha256().equals(sha)) {
      throw new NseBhavcopyException(
          "a different file was already imported for this trading date; file refused");
    }
    if (!prior.selectedIsins().equals(String.join(",", selected(parsed)))
        || !instruments.keySet().equals(new TreeSet<>(List.of(prior.selectedIsins().split(","))))) {
      throw new NseBhavcopyException(
          "selected ISINs differ from the recorded import; file refused");
    }
    return new FileResult(
        name, date, sha, parsed.dataRows(), prior.inserted(), prior.alreadyPresent(), "REPLAYED");
  }

  private static List<String> selected(NseBhavcopyParser.Parsed parsed) {
    return parsed.rows().stream().map(NseBhavcopyParser.Row::isin).sorted().toList();
  }

  private Optional<Manifest> manifest(LocalDate date) {
    return jdbc.sql(
            """
            select file_sha256, selected_isins, inserted, already_present
            from nse_bhavcopy_import where trading_date = :date
            """)
        .param("date", date)
        .query((rs, n) ->
            new Manifest(
                rs.getString("file_sha256"),
                rs.getString("selected_isins"),
                rs.getInt("inserted"),
                rs.getInt("already_present")))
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

  private record Manifest(String sha256, String selectedIsins, int inserted, int alreadyPresent) {}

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
