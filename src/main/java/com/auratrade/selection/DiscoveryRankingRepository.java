package com.auratrade.selection;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stored discovery rankings (ADR 0071, V23): one {@code discovery_run} per session and candle
 * source, and one {@code discovery_ranking} row per scored share. Factors are stored as JSON with
 * decimal strings, so they read back as the exact {@link BigDecimal}s the scorer produced.
 */
public class DiscoveryRankingRepository {

  /** One stored session. */
  public record StoredRun(
      LocalDate asOf,
      String source,
      int evaluated,
      int scored,
      Map<String, Integer> skipped,
      Instant computedAt) {}

  /** One share's stored row, with its instrument's ISIN. */
  public record Entry(LocalDate asOf, String isin, int scoreRank, DiscoveryScorer.Result result) {}

  private record FactorJson(String id, String score, String weight, String evidence) {}

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final TypeReference<List<FactorJson>> FACTORS = new TypeReference<>() {};
  private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};
  private static final TypeReference<Map<String, Integer>> COUNTS = new TypeReference<>() {};

  private static final String QUALIFIES = "r.score >= :min and jsonb_array_length(r.patterns) > 0";

  private final JdbcClient jdbc;
  private final NamedParameterJdbcTemplate batch;

  public DiscoveryRankingRepository(JdbcClient jdbc, NamedParameterJdbcTemplate batch) {
    this.jdbc = jdbc;
    this.batch = batch;
  }

  /** Replaces the stored session with this ranking. Call inside a transaction. */
  void replace(OpportunityDiscoveryService.Ranking ranking, Instant computedAt) {
    jdbc.sql("delete from discovery_run where as_of = :asOf and candle_source = :source")
        .param("asOf", ranking.asOf())
        .param("source", ranking.source())
        .update();
    jdbc.sql(
            """
            insert into discovery_run (as_of, candle_source, evaluated, scored, skipped,
                                       computed_at)
            values (:asOf, :source, :evaluated, :scored, cast(:skipped as jsonb), :at)
            """)
        .param("asOf", ranking.asOf())
        .param("source", ranking.source())
        .param("evaluated", ranking.evaluated())
        .param("scored", ranking.ranked().size())
        .param("skipped", JSON.writeValueAsString(ranking.skipped()))
        .param("at", Timestamp.from(computedAt))
        .update();
    List<DiscoveryScorer.Result> ranked = ranking.ranked();
    SqlParameterSource[] rows =
        IntStream.range(0, ranked.size())
            .mapToObj(i -> row(ranking, i + 1, ranked.get(i)))
            .toArray(SqlParameterSource[]::new);
    batch.batchUpdate(
        """
        insert into discovery_ranking (as_of, candle_source, instrument_id, symbol, name,
            score_rank, score, patterns, factors, unavailable_factors, return_20d, return_60d,
            relative_strength_60d, volume_ratio_20d, rsi_14, distance_from_52w_high)
        values (:asOf, :source, :instrumentId, :symbol, :name, :rank, :score,
            cast(:patterns as jsonb), cast(:factors as jsonb), cast(:unavailable as jsonb),
            :r20, :r60, :rs60, :vol, :rsi, :dist)
        """,
        rows);
  }

  private static SqlParameterSource row(
      OpportunityDiscoveryService.Ranking ranking, int rank, DiscoveryScorer.Result r) {
    List<FactorJson> factors =
        r.availableFactors().stream()
            .map(f ->
                new FactorJson(
                    f.id(), f.score().toPlainString(), f.weight().toPlainString(), f.evidence()))
            .toList();
    return new MapSqlParameterSource()
        .addValue("asOf", ranking.asOf())
        .addValue("source", ranking.source())
        .addValue("instrumentId", r.instrumentId())
        .addValue("symbol", r.symbol())
        .addValue("name", r.name())
        .addValue("rank", rank)
        .addValue("score", r.discoveryScore())
        .addValue("patterns", JSON.writeValueAsString(r.strategyPatterns()))
        .addValue("factors", JSON.writeValueAsString(factors))
        .addValue("unavailable", JSON.writeValueAsString(r.unavailableFactors()))
        .addValue("r20", r.return20d())
        .addValue("r60", r.return60d())
        .addValue("rs60", r.relativeStrength60d())
        .addValue("vol", r.volumeRatio20d())
        .addValue("rsi", r.rsi14())
        .addValue("dist", r.distanceFrom52wHigh());
  }

  public Optional<StoredRun> run(LocalDate asOf, String source) {
    return jdbc.sql(
            """
            select as_of, candle_source, evaluated, scored, skipped::text as skipped, computed_at
            from discovery_run where as_of = :asOf and candle_source = :source
            """)
        .param("asOf", asOf)
        .param("source", source)
        .query(DiscoveryRankingRepository::storedRun)
        .optional();
  }

  /** The latest stored session, on or before {@code onOrBefore} when given. */
  public Optional<LocalDate> latestSession(String source, Optional<LocalDate> onOrBefore) {
    return jdbc.sql(
            """
            select max(as_of) from discovery_run
            where candle_source = :source and as_of <= :before
            """)
        .param("source", source)
        .param("before", onOrBefore.orElse(LocalDate.of(9999, 12, 31)))
        .query(LocalDate.class)
        .optional();
  }

  /** Shares that qualify at {@code minScore} (ADR 0067), best first. */
  public List<DiscoveryScorer.Result> qualified(
      LocalDate asOf, String source, BigDecimal minScore, int limit) {
    return jdbc.sql(
            "select r.*, null as isin from discovery_ranking r"
                + " where r.as_of = :asOf and r.candle_source = :source and "
                + QUALIFIES
                + " order by r.score_rank limit :limit")
        .param("asOf", asOf)
        .param("source", source)
        .param("min", minScore)
        .param("limit", limit)
        .query((rs, n) -> entry(rs).result())
        .list();
  }

  public int countQualified(LocalDate asOf, String source, BigDecimal minScore) {
    return jdbc.sql(
            "select count(*) from discovery_ranking r"
                + " where r.as_of = :asOf and r.candle_source = :source and "
                + QUALIFIES)
        .param("asOf", asOf)
        .param("source", source)
        .param("min", minScore)
        .query(Integer.class)
        .single();
  }

  /** The latest stored session up to {@code onOrBefore} in which this share qualified. */
  public Optional<LocalDate> lastQualified(
      long instrumentId, String source, BigDecimal minScore, LocalDate onOrBefore) {
    return jdbc.sql(
            "select max(r.as_of) from discovery_ranking r"
                + " where r.instrument_id = :id and r.candle_source = :source"
                + " and r.as_of <= :before and "
                + QUALIFIES)
        .param("id", instrumentId)
        .param("source", source)
        .param("before", onOrBefore)
        .param("min", minScore)
        .query(LocalDate.class)
        .optional();
  }

  /** Rows for a symbol in one session; more than one when the symbol is not unique. */
  public List<Entry> bySymbol(LocalDate asOf, String source, String symbol) {
    return entries("r.symbol = :key", asOf, source, symbol);
  }

  public Optional<Entry> byInstrument(LocalDate asOf, String source, long instrumentId) {
    return entries("r.instrument_id = :key", asOf, source, instrumentId).stream().findFirst();
  }

  /** Position among the shares that qualify at {@code minScore}, if this one qualifies. */
  public Optional<Integer> discoveryRank(Entry e, String source, BigDecimal minScore) {
    if (e.result().discoveryScore().compareTo(minScore) < 0
        || e.result().strategyPatterns().isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(
        jdbc.sql(
                "select count(*) from discovery_ranking r"
                    + " where r.as_of = :asOf and r.candle_source = :source"
                    + " and r.score_rank <= :rank and "
                    + QUALIFIES)
            .param("asOf", e.asOf())
            .param("source", source)
            .param("rank", e.scoreRank())
            .param("min", minScore)
            .query(Integer.class)
            .single());
  }

  private List<Entry> entries(String where, LocalDate asOf, String source, Object key) {
    return jdbc.sql(
            "select r.*, i.isin from discovery_ranking r join instrument_live i on i.id ="
                + " r.instrument_id where r.as_of = :asOf and r.candle_source = :source and "
                + where
                + " order by r.score_rank")
        .param("asOf", asOf)
        .param("source", source)
        .param("key", key)
        .query((rs, n) -> entry(rs))
        .list();
  }

  private static StoredRun storedRun(ResultSet rs, int n) throws SQLException {
    return new StoredRun(
        rs.getObject("as_of", LocalDate.class),
        rs.getString("candle_source"),
        rs.getInt("evaluated"),
        rs.getInt("scored"),
        JSON.readValue(rs.getString("skipped"), COUNTS),
        rs.getTimestamp("computed_at").toInstant());
  }

  private static Entry entry(ResultSet rs) throws SQLException {
    List<DiscoveryScorer.Factor> factors =
        JSON.readValue(rs.getString("factors"), FACTORS).stream()
            .map(f ->
                new DiscoveryScorer.Factor(
                    f.id(), new BigDecimal(f.score()), new BigDecimal(f.weight()), f.evidence()))
            .toList();
    var result =
        new DiscoveryScorer.Result(
            rs.getLong("instrument_id"),
            rs.getString("symbol"),
            rs.getString("name"),
            rs.getBigDecimal("score"),
            JSON.readValue(rs.getString("patterns"), STRINGS),
            factors,
            JSON.readValue(rs.getString("unavailable_factors"), STRINGS),
            rs.getBigDecimal("return_20d"),
            rs.getBigDecimal("return_60d"),
            rs.getBigDecimal("relative_strength_60d"),
            rs.getBigDecimal("volume_ratio_20d"),
            rs.getBigDecimal("rsi_14"),
            rs.getBigDecimal("distance_from_52w_high"));
    return new Entry(
        rs.getObject("as_of", LocalDate.class),
        rs.getString("isin"),
        rs.getInt("score_rank"),
        result);
  }
}
