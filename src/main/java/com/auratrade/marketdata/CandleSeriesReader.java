package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Read side for analysis (screens, later backtests): the most recent candles of many instruments,
 * handed over one instrument at a time. Instruments are read in chunks, because the PostgreSQL
 * driver holds a whole result set in memory; chunking keeps memory bounded for thousands of shares.
 *
 * <p>Share prices are back-adjusted for ACTIVE split and bonus factors with an ex-date on or before
 * the as-of date (ADR 0068); {@link #raw()} reads stored prices unchanged. Indices are never
 * adjusted.
 */
public class CandleSeriesReader {

  /** A stored daily bar with its ingestion lineage, for reproducible regime reads. */
  public record RegimeBar(Candle candle, Instant ingestedAt) {}

  /** Stable identity and source-specific raw history for a NIFTY index. */
  public record IndexHistory(
      long instrumentId, String segment, String symbol, LocalDate firstDate, List<RegimeBar> bars) {
    public IndexHistory {
      bars = List.copyOf(bars);
    }
  }

  /** One instrument's candles, oldest first, ending on or before the as-of date. */
  public record Series(long instrumentId, String symbol, String name, List<Candle> candles) {

    public LocalDate lastDate() {
      return candles.isEmpty() ? null : candles.get(candles.size() - 1).tradingDate();
    }
  }

  private static final String EXCHANGE = "NSE";
  private static final int CHUNK = 200;

  /** Every series company shares trade in; EQ is the normal one, BE is trade-to-trade. */
  public static final List<String> SHARE_SERIES = List.of("EQ", "BE", "SM", "ST", "BZ");

  /**
   * ISIN prefix of fund units (ETFs and other scheme units). The Upstox file lists them in series
   * EQ with instrument type EQ, like company shares; in our instrument table every active EQ row
   * with this prefix is named as an AMC or ETF unit (checked 2026-11-27, business-user review P10).
   */
  static final String FUND_UNIT_ISIN_PREFIX = "INF";

  private final JdbcClient jdbc;

  /** Null means raw: no adjustment. */
  private final PriceAdjustmentRepository adjustments;

  CandleSeriesReader(JdbcClient jdbc, PriceAdjustmentRepository adjustments) {
    this.jdbc = jdbc;
    this.adjustments = adjustments;
  }

  /** The same reader without split and bonus adjustment, for example to detect splits. */
  public CandleSeriesReader raw() {
    return adjustments == null ? this : new CandleSeriesReader(jdbc, null);
  }

  public boolean adjusted() {
    return adjustments != null;
  }

  /** The newest candle date from this source, if any candles exist. */
  public Optional<LocalDate> latestDate(String source, Interval interval) {
    return jdbc.sql(
            "select max(ts) from candle where source = :source and bar_interval = :interval")
        .param("source", source)
        .param("interval", interval.name())
        .query(Timestamp.class)
        .optional()
        .map(t -> t.toInstant().atZone(MarketZones.IST).toLocalDate());
  }

  /** Changes whenever a candle of this session is added or stored again. */
  public String stamp(String source, Interval interval, LocalDate date) {
    return jdbc.sql(
            """
            select count(*) || ' ' || coalesce(max(ingested_at)::text, '') from candle
            where source = :source and bar_interval = :interval and ts >= :from and ts < :to
            """)
        .param("source", source)
        .param("interval", interval.name())
        .param("from", Timestamp.from(date.atStartOfDay(MarketZones.IST).toInstant()))
        .param("to", Timestamp.from(date.plusDays(1).atStartOfDay(MarketZones.IST).toInstant()))
        .query(String.class)
        .single();
  }

  /** Number of active company shares in the same universe used by {@link #forEachShare}. */
  public int countShares(List<String> series) {
    return jdbc.sql(
            """
            select count(*) from instrument_live i
            where i.exchange = :exchange and i.isin is not null and i.series in (:series)
              and i.isin not like :fundUnits
              and i.last_seen_on =
                  (select max(last_seen_on) from instrument_live where exchange = :exchange)
            """)
        .param("exchange", EXCHANGE)
        .param("series", series)
        .param("fundUnits", FUND_UNIT_ISIN_PREFIX + "%")
        .query(Integer.class)
        .single();
  }

  /**
   * Hands over the last {@code lookback} candles up to {@code asOf} for every active company share
   * in {@code series}, one instrument at a time. Fund units (ETFs) are not company shares and are
   * left out, though the provider lists them in series EQ.
   */
  public void forEachShare(
      String source,
      Interval interval,
      LocalDate asOf,
      int lookback,
      List<String> series,
      Consumer<Series> consumer) {
    List<Long> ids =
        jdbc.sql(
                """
                select i.id from instrument_live i
                where i.exchange = :exchange and i.isin is not null and i.series in (:series)
                  and i.isin not like :fundUnits
                  and i.last_seen_on =
                      (select max(last_seen_on) from instrument_live where exchange = :exchange)
                order by i.id
                """)
            .param("exchange", EXCHANGE)
            .param("series", series)
            .param("fundUnits", FUND_UNIT_ISIN_PREFIX + "%")
            .query(Long.class)
            .list();
    forEachInstrument(source, interval, asOf, lookback, ids, consumer);
  }

  /**
   * The id of the active company share with this trading symbol, from the same universe as {@link
   * #forEachShare}. Empty when there is none; fails when the symbol is not unique, rather than
   * guessing.
   */
  public Optional<Long> shareId(String symbol, List<String> series) {
    List<Long> ids =
        jdbc.sql(
                """
                select i.id from instrument_live i
                where i.exchange = :exchange and i.isin is not null and i.series in (:series)
                  and i.identity_scope = 'LIVE_MASTER'
                  and i.isin not like :fundUnits and i.trading_symbol = :symbol
                  and i.last_seen_on =
                      (select max(last_seen_on) from instrument_live where exchange = :exchange)
                """)
            .param("exchange", EXCHANGE)
            .param("series", series)
            .param("fundUnits", FUND_UNIT_ISIN_PREFIX + "%")
            .param("symbol", symbol)
            .query(Long.class)
            .list();
    if (ids.size() > 1) {
      throw new IllegalStateException(
          symbol + " matches " + ids.size() + " active shares; resolve it by ISIN");
    }
    return ids.stream().findFirst();
  }

  /** As {@link #forEachShare}, for the given instrument ids (any segment). */
  public void forEachInstrument(
      String source,
      Interval interval,
      LocalDate asOf,
      int lookback,
      List<Long> ids,
      Consumer<Series> consumer) {
    for (int from = 0; from < ids.size(); from += CHUNK) {
      List<Long> chunk = ids.subList(from, Math.min(from + CHUNK, ids.size()));
      Map<Long, List<PriceAdjustments.Factor>> factors =
          adjustments == null ? Map.of() : adjustments.activeFactors(chunk, source, asOf);
      Consumer<Series> sink =
          factors.isEmpty()
              ? consumer
              : series -> {
                List<PriceAdjustments.Factor> own = factors.get(series.instrumentId());
                consumer.accept(
                    own == null
                        ? series
                        : new Series(
                            series.instrumentId(),
                            series.symbol(),
                            series.name(),
                            PriceAdjustments.apply(series.candles(), own)));
              };
      SeriesCollector collector = new SeriesCollector(sink);
      jdbc.sql(
              """
              with recent as (
                select c.*, row_number() over (partition by c.instrument_id order by c.ts desc) rn
                from candle c
                where c.instrument_id in (:ids) and c.source = :source
                  and c.bar_interval = :interval and c.ts < :until
              )
              select i.id, i.trading_symbol, i.name, r.ts, r.open, r.high, r.low, r.close, r.volume
              from recent r join instrument_live i on i.id = r.instrument_id
              where r.rn <= :lookback
              order by i.id, r.ts
              """)
          .param("ids", chunk)
          .param("source", source)
          .param("interval", interval.name())
          .param("until", until(asOf))
          .param("lookback", lookback)
          .query(collector::accept);
      collector.finish();
    }
  }

  /** The last {@code lookback} candles of an index (for example NIFTY) up to {@code asOf}. */
  public Optional<Series> index(
      String source, Interval interval, String indexSymbol, LocalDate asOf, int lookback) {
    List<Series> found = new ArrayList<>();
    SeriesCollector collector = new SeriesCollector(found::add);
    jdbc.sql(
            """
            select i.id, i.trading_symbol, i.name, c.ts, c.open, c.high, c.low, c.close, c.volume
            from instrument_live i
            join lateral (
              select * from candle c
              where c.instrument_id = i.id and c.source = :source and c.bar_interval = :interval
                and c.ts < :until
              order by c.ts desc limit :lookback
            ) c on true
            where i.exchange = :exchange and i.segment = 'INDEX' and i.trading_symbol = :symbol
            order by c.ts
            """)
        .param("source", source)
        .param("interval", interval.name())
        .param("until", until(asOf))
        .param("lookback", lookback)
        .param("exchange", EXCHANGE)
        .param("symbol", indexSymbol)
        .query(collector::accept);
    collector.finish();
    return found.stream().findFirst();
  }

  /**
   * Reads raw index bars and their ingestion timestamps from one caller-managed database snapshot.
   * Indexes are intentionally never adjusted; the source remains an explicit key component.
   */
  public Optional<IndexHistory> regimeIndex(
      String source, String indexSymbol, LocalDate from, LocalDate to) {
    record Identity(long id, String segment, String symbol, LocalDate firstDate) {}
    List<Identity> identities =
        jdbc.sql(
                """
                select i.id, i.segment, i.trading_symbol,
                       (select min((c.ts at time zone 'Asia/Kolkata')::date)
                          from candle c where c.instrument_id=i.id and c.source=:source
                            and c.bar_interval='DAY')
                from instrument_live i
                where i.exchange='NSE' and i.segment='INDEX' and i.trading_symbol=:symbol
                """)
            .param("source", source)
            .param("symbol", indexSymbol)
            .query((rs, n) ->
                new Identity(
                    rs.getLong(1),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getObject(4, LocalDate.class)))
            .list();
    if (identities.isEmpty()) return Optional.empty();
    if (identities.size() != 1)
      throw new IllegalStateException("index identity is not unique: " + indexSymbol);
    Identity identity = identities.getFirst();
    List<RegimeBar> bars =
        jdbc.sql(
                """
                select ts, open, high, low, close, volume, ingested_at
                from candle
                where instrument_id=:id and source=:source and bar_interval='DAY'
                  and (ts at time zone 'Asia/Kolkata')::date between :from and :to
                order by ts
                """)
            .param("id", identity.id())
            .param("source", source)
            .param("from", from)
            .param("to", to)
            .query((rs, n) ->
                new RegimeBar(
                    new Candle(
                        rs.getTimestamp(1).toInstant(),
                        rs.getBigDecimal(2),
                        rs.getBigDecimal(3),
                        rs.getBigDecimal(4),
                        rs.getBigDecimal(5),
                        rs.getLong(6)),
                    rs.getTimestamp(7).toInstant()))
            .list();
    return Optional.of(
        new IndexHistory(
            identity.id(), identity.segment(), identity.symbol(), identity.firstDate(), bars));
  }

  private static Timestamp until(LocalDate asOf) {
    return Timestamp.from(asOf.plusDays(1).atStartOfDay(MarketZones.IST).toInstant());
  }

  /** Groups consecutive rows of one instrument into a Series; call finish() after the rows. */
  private static final class SeriesCollector {
    private final Consumer<Series> consumer;
    private long currentId = -1;
    private String symbol;
    private String name;
    private List<Candle> candles = new ArrayList<>();

    SeriesCollector(Consumer<Series> consumer) {
      this.consumer = consumer;
    }

    void accept(ResultSet rs) throws SQLException {
      long id = rs.getLong(1);
      if (id != currentId) {
        finish();
        currentId = id;
        symbol = rs.getString(2);
        name = rs.getString(3);
        candles = new ArrayList<>();
      }
      candles.add(
          new Candle(
              rs.getTimestamp(4).toInstant(),
              rs.getBigDecimal(5),
              rs.getBigDecimal(6),
              rs.getBigDecimal(7),
              rs.getBigDecimal(8),
              rs.getLong(9)));
    }

    void finish() {
      if (currentId >= 0 && !candles.isEmpty()) {
        consumer.accept(new Series(currentId, symbol, name, List.copyOf(candles)));
      }
      currentId = -1;
      candles = new ArrayList<>();
    }
  }
}
