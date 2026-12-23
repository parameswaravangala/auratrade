package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Candles per instrument, interval and source (ADR 0016). Plain JDBC. */
public class CandleRepository {

  /** An instrument and this provider's key for it. */
  public record Target(long instrumentId, String tradingSymbol, String providerKey) {}

  private final JdbcClient jdbc;
  private final NamedParameterJdbcTemplate batch;

  CandleRepository(JdbcClient jdbc, NamedParameterJdbcTemplate batch) {
    this.jdbc = jdbc;
    this.batch = batch;
  }

  /**
   * The active company share with this symbol and its key at {@code provider}. Empty if there is
   * none; more than one is an error (it would be ambiguous).
   */
  Optional<Target> shareTarget(String exchange, String tradingSymbol, String provider) {
    List<Target> found =
        jdbc.sql(
                """
                select i.id, i.trading_symbol, k.provider_key
                from instrument_live i
                join instrument_provider_key k
                  on k.instrument_id = i.id and k.provider = :provider
                where i.exchange = :exchange
                  and i.trading_symbol = :symbol
                  and i.isin is not null
                  and i.series in ('EQ', 'BE', 'SM', 'ST', 'BZ')
                  and i.last_seen_on =
                      (select max(last_seen_on) from instrument_live where exchange = :exchange)
                """)
            .param("provider", provider)
            .param("exchange", exchange)
            .param("symbol", tradingSymbol)
            .query((rs, n) -> new Target(rs.getLong(1), rs.getString(2), rs.getString(3)))
            .list();
    if (found.size() > 1) {
      throw new IllegalStateException(found.size() + " active shares match " + tradingSymbol);
    }
    return found.stream().findFirst();
  }

  /**
   * Active company shares in the given series that have a key at {@code provider}, ordered by
   * symbol. {@code limit} 0 means all.
   */
  List<Target> shareTargets(String exchange, String provider, List<String> series, int limit) {
    return jdbc.sql(
            """
            select i.id, i.trading_symbol, k.provider_key
            from instrument_live i
            join instrument_provider_key k
              on k.instrument_id = i.id and k.provider = :provider
            where i.exchange = :exchange
              and i.isin is not null
              and i.series in (:series)
              and i.last_seen_on =
                  (select max(last_seen_on) from instrument_live where exchange = :exchange)
            order by i.trading_symbol
            limit :limit
            """)
        .param("provider", provider)
        .param("exchange", exchange)
        .param("series", series)
        .param("limit", limit <= 0 ? Integer.MAX_VALUE : limit)
        .query((rs, n) -> new Target(rs.getLong(1), rs.getString(2), rs.getString(3)))
        .list();
  }

  /**
   * Shares a person holds or watches that trade outside {@code series} now, for example one NSE
   * moved from EQ to BE. They need prices for valuation and stops, though no strategy picks them.
   */
  List<Target> followedTargets(String exchange, String provider, List<String> series) {
    return jdbc.sql(
            """
            select i.id, i.trading_symbol, k.provider_key
            from instrument_live i
            join instrument_provider_key k
              on k.instrument_id = i.id and k.provider = :provider
            where i.exchange = :exchange
              and i.isin is not null
              and i.series in ('EQ', 'BE', 'SM', 'ST', 'BZ')
              and i.series not in (:series)
              and i.last_seen_on =
                  (select max(last_seen_on) from instrument_live where exchange = :exchange)
              and (exists (select 1 from paper_position p where p.instrument_id = i.id)
                or exists (select 1 from watchlist_item w where w.instrument_id = i.id))
            order by i.trading_symbol
            """)
        .param("provider", provider)
        .param("exchange", exchange)
        .param("series", series)
        .query((rs, n) -> new Target(rs.getLong(1), rs.getString(2), rs.getString(3)))
        .list();
  }

  /** The newest stored trading date, however old. */
  Optional<LocalDate> newestDate(long instrumentId, Interval interval, String source) {
    return jdbc.sql(
            """
            select ts from candle
            where instrument_id = :id and bar_interval = :interval and source = :source
            order by ts desc limit 1
            """)
        .param("id", instrumentId)
        .param("interval", interval.name())
        .param("source", source)
        .query((rs, n) -> rs.getTimestamp(1).toInstant().atZone(MarketZones.IST).toLocalDate())
        .optional();
  }

  /** An index (segment INDEX, for example NIFTY) and its key at {@code provider}. */
  Optional<Target> indexTarget(String exchange, String tradingSymbol, String provider) {
    return jdbc
        .sql(
            """
            select i.id, i.trading_symbol, k.provider_key
            from instrument_live i
            join instrument_provider_key k on k.instrument_id = i.id and k.provider = :provider
            where i.exchange = :exchange and i.segment = 'INDEX' and i.trading_symbol = :symbol
            """)
        .param("provider", provider)
        .param("exchange", exchange)
        .param("symbol", tradingSymbol)
        .query((rs, n) -> new Target(rs.getLong(1), rs.getString(2), rs.getString(3)))
        .list()
        .stream()
        .findFirst();
  }

  /** True when at least one candle is stored for the instrument, interval and source. */
  boolean hasAny(long instrumentId, Interval interval, String source) {
    return jdbc.sql(
            """
            select exists (select 1 from candle
              where instrument_id = :id and bar_interval = :interval and source = :source)
            """)
        .param("id", instrumentId)
        .param("interval", interval.name())
        .param("source", source)
        .query(Boolean.class)
        .single();
  }

  /** Inserts candles or refreshes them; the key is instrument, interval, source and time. */
  void upsert(
      long instrumentId,
      Interval interval,
      String source,
      List<Candle> candles,
      Instant ingestedAt) {
    upsert(instrumentId, interval, source, candles, ingestedAt, false);
  }

  void upsert(
      long instrumentId,
      Interval interval,
      String source,
      List<Candle> candles,
      Instant ingestedAt,
      boolean historicalResponse) {
    batch.batchUpdate(
        INSERT
            + """
            on conflict (instrument_id, bar_interval, source, ts) do update set
              open = excluded.open, high = excluded.high, low = excluded.low,
              close = excluded.close, volume = excluded.volume,
              ingested_at = excluded.ingested_at,
              history_confirmed_at = excluded.history_confirmed_at
            where candle.history_confirmed_at is null or excluded.history_confirmed_at is not null
            """,
        params(instrumentId, interval, source, candles, ingestedAt, historicalResponse));
  }

  /**
   * Adds candles that are not stored yet and leaves every stored one exactly as it is.
   *
   * @return how many were added
   */
  int insertMissing(
      long instrumentId,
      Interval interval,
      String source,
      List<Candle> candles,
      Instant ingestedAt) {
    if (candles.isEmpty()) {
      return 0;
    }
    return java.util.Arrays.stream(
            batch.batchUpdate(
                INSERT + "on conflict (instrument_id, bar_interval, source, ts) do nothing",
                params(instrumentId, interval, source, candles, ingestedAt, true)))
        .sum();
  }

  /** The newest stored trading date before {@code day} (or oldest after it), within 30 days. */
  Optional<LocalDate> neighbour(
      long instrumentId, Interval interval, String source, LocalDate day, boolean before) {
    LocalDate from = before ? day.minusDays(30) : day.plusDays(1);
    LocalDate to = before ? day.minusDays(1) : day.plusDays(30);
    var dates = find(instrumentId, interval, source, from, to).stream().map(Candle::tradingDate);
    return before ? dates.max(LocalDate::compareTo) : dates.min(LocalDate::compareTo);
  }

  private static final String INSERT =
      """
      insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close, volume,
                          ingested_at,history_confirmed_at)
      values (:id, :interval, :source, :ts, :o, :h, :l, :c, :v, :ingested,:confirmed)
      """;

  private static SqlParameterSource[] params(
      long instrumentId,
      Interval interval,
      String source,
      List<Candle> candles,
      Instant ingestedAt,
      boolean historicalResponse) {
    return candles.stream()
        .map(c ->
            new MapSqlParameterSource()
                .addValue("id", instrumentId)
                .addValue("interval", interval.name())
                .addValue("source", source)
                .addValue("ts", Timestamp.from(c.ts()))
                .addValue("o", c.open())
                .addValue("h", c.high())
                .addValue("l", c.low())
                .addValue("c", c.close())
                .addValue("v", c.volume())
                .addValue("ingested", Timestamp.from(ingestedAt))
                .addValue(
                    "confirmed",
                    historicalResponse
                            && interval == Interval.DAY
                            && c.tradingDate()
                                .isBefore(ingestedAt.atZone(MarketZones.IST).toLocalDate())
                        ? ingestedAt.atOffset(java.time.ZoneOffset.UTC)
                        : null,
                    java.sql.Types.TIMESTAMP_WITH_TIMEZONE))
        .toArray(SqlParameterSource[]::new);
  }

  /** Stored candles from one source between two IST trading dates, inclusive, oldest first. */
  public List<Candle> find(
      long instrumentId, Interval interval, String source, LocalDate from, LocalDate to) {
    return jdbc.sql(
            """
            select ts, open, high, low, close, volume
            from candle
            where instrument_id = :id and bar_interval = :interval and source = :source
              and ts >= :from and ts < :until
            order by ts
            """)
        .param("id", instrumentId)
        .param("interval", interval.name())
        .param("source", source)
        .param("from", Timestamp.from(from.atStartOfDay(MarketZones.IST).toInstant()))
        .param("until", Timestamp.from(to.plusDays(1).atStartOfDay(MarketZones.IST).toInstant()))
        .query((rs, n) ->
            new Candle(
                rs.getTimestamp(1).toInstant(),
                rs.getBigDecimal(2),
                rs.getBigDecimal(3),
                rs.getBigDecimal(4),
                rs.getBigDecimal(5),
                rs.getLong(6)))
        .list();
  }
}
