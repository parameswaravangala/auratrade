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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Imports verified NSE raw daily bars from local bhavcopy ZIPs into {@code candle} under source
 * {@link NseBhavcopyParser#SOURCE}. Nothing here calls a provider or the network.
 *
 * <p>Per file, in one transaction: the SHA256 must match the expected value, the parser must accept
 * the file, every allowlisted ISIN must map to exactly one NSE EQ instrument, and each bar is
 * either inserted or already present with identical values. Any different existing value rolls the
 * file back. Existing rows are never overwritten, and rows under other sources are never read or
 * changed.
 */
@Component
public class NseBhavcopyImporter {

  /** A local file, its trading date and its expected SHA256 (hex, any case). */
  public record Source(Path path, LocalDate tradingDate, String sha256) {}

  /** Per-file counts: data rows in the file, bars inserted, bars already present and identical. */
  public record FileResult(
      String fileName, LocalDate tradingDate, int dataRows, int inserted, int alreadyPresent) {}

  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final Clock clock;

  public NseBhavcopyImporter(
      JdbcClient jdbc, PlatformTransactionManager transactions, Clock clock) {
    this.jdbc = jdbc;
    this.transactions = new TransactionTemplate(transactions);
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
    Map<String, Long> instruments = resolveInstruments(isins);
    List<FileResult> results = new ArrayList<>();
    for (Source source : files) {
      results.add(importOne(source, isins, instruments));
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

  private FileResult importOne(Source source, Set<String> isins, Map<String, Long> instruments) {
    byte[] bytes;
    try {
      bytes = Files.readAllBytes(source.path());
    } catch (IOException e) {
      throw new NseBhavcopyException("file cannot be read: " + source.path().getFileName());
    }
    String actual = sha256Hex(bytes);
    if (!actual.equalsIgnoreCase(source.sha256())) {
      throw new NseBhavcopyException("SHA256 does not match the expected value for the file");
    }
    NseBhavcopyParser.Parsed parsed = NseBhavcopyParser.parse(bytes, source.tradingDate(), isins);
    Instant now = clock.instant();
    return transactions.execute(status -> {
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
      return new FileResult(
          source.path().getFileName().toString(),
          source.tradingDate(),
          parsed.dataRows(),
          inserted,
          present);
    });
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
